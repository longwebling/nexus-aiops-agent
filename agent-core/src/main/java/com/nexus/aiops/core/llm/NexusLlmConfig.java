package com.nexus.aiops.core.llm;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * Dual-mode OpenAI-compatible LLM routing configuration (gateway & standalone profiles).
 * Exposes separate fastChatModel (fast-chat) and reasoningChatModel (reasoning-pro) beans
 * with automatic /v1 base-url normalization and X-Source-App / X-Thread-Id / X-Agent-Node tracing headers.
 */
@Configuration
@EnableConfigurationProperties(NexusLlmProperties.class)
public class NexusLlmConfig {

    public static final String HEADER_SOURCE_APP = "X-Source-App";
    public static final String HEADER_THREAD_ID = "X-Thread-Id";
    public static final String HEADER_AGENT_NODE = "X-Agent-Node";
    public static final String HEADER_TRACE_ID = "X-Trace-Id";
    public static final String HEADER_NO_CACHE = "X-Aegis-No-Cache";
    public static final String SOURCE_APP_VALUE = "nexus-aiops-agent";
    public static final int MAX_TRACE_ID_LENGTH = 64;

    public static String buildGatewayTraceId(String threadId, String agentNode) {
        String tid = threadId == null ? "" : threadId.trim();
        String node = agentNode == null ? "" : agentNode.trim();
        String combined = node.isEmpty() ? tid : (tid.isEmpty() ? node : tid + ":" + node);
        if (combined.length() <= MAX_TRACE_ID_LENGTH) {
            return combined;
        }
        return combined.substring(0, MAX_TRACE_ID_LENGTH);
    }

    public record NormalizedEndpoint(String baseUrl, String completionsPath) {
    }

    /**
     * Normalizes base URLs whether or not they end with /v1 (e.g. DashScope compatible-mode/v1
     * or aegis-llm-gateway http://localhost:8080/v1 vs https://api.deepseek.com).
     */
    public static NormalizedEndpoint normalizeEndpoint(String rawBaseUrl) {
        String trimmed = rawBaseUrl == null ? "http://localhost:8080/v1" : rawBaseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.endsWith("/v1")) {
            return new NormalizedEndpoint(trimmed, "/chat/completions");
        }
        return new NormalizedEndpoint(trimmed, "/v1/chat/completions");
    }

    public static ClientHttpRequestInterceptor tracingHeaderInterceptor() {
        return (request, body, execution) -> {
            request.getHeaders().set(HEADER_SOURCE_APP, SOURCE_APP_VALUE);
            // Incident diagnostics and LLM-as-a-Judge are time/evidence-sensitive; bypass gateway semantic cache
            request.getHeaders().set(HEADER_NO_CACHE, "true");
            IncidentTraceContext.TraceScope scope = IncidentTraceContext.current();
            if (scope != null) {
                if (scope.threadId() != null && !scope.threadId().isBlank()) {
                    request.getHeaders().set(HEADER_THREAD_ID, scope.threadId());
                }
                if (scope.agentNode() != null && !scope.agentNode().isBlank()) {
                    request.getHeaders().set(HEADER_AGENT_NODE, scope.agentNode());
                }
                String gatewayTraceId = buildGatewayTraceId(scope.threadId(), scope.agentNode());
                if (!gatewayTraceId.isBlank()) {
                    request.getHeaders().set(HEADER_TRACE_ID, gatewayTraceId);
                }
            }
            return execution.execute(request, body);
        };
    }

    @Bean("fastChatModel")
    public ChatModel fastChatModel(NexusLlmProperties props) {
        OpenAiApi api = buildOpenAiApi(props, props.getFastTimeoutSeconds());
        OpenAiChatOptions options = OpenAiChatOptions.builder()
                .model(props.getFastChatModel())
                .temperature(props.getFastTemperature())
                .build();
        return OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(options)
                .build();
    }

    @Bean("reasoningChatModel")
    public ChatModel reasoningChatModel(NexusLlmProperties props) {
        OpenAiApi api = buildOpenAiApi(props, props.getReasoningTimeoutSeconds());
        OpenAiChatOptions options = OpenAiChatOptions.builder()
                .model(props.getReasoningProModel())
                .temperature(props.getReasoningTemperature())
                .build();
        return OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(options)
                .build();
    }

    @Bean("fastChatClient")
    public ChatClient fastChatClient(@Qualifier("fastChatModel") ChatModel fastChatModel) {
        return ChatClient.builder(fastChatModel).build();
    }

    @Bean("reasoningChatClient")
    public ChatClient reasoningChatClient(@Qualifier("reasoningChatModel") ChatModel reasoningChatModel) {
        return ChatClient.builder(reasoningChatModel).build();
    }

    private OpenAiApi buildOpenAiApi(NexusLlmProperties props, int timeoutSeconds) {
        NormalizedEndpoint endpoint = normalizeEndpoint(props.getBaseUrl());
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(10));
        requestFactory.setReadTimeout(Duration.ofSeconds(Math.max(10, timeoutSeconds)));

        RestClient.Builder restClientBuilder = RestClient.builder()
                .requestFactory(requestFactory)
                .requestInterceptor(tracingHeaderInterceptor());

        return OpenAiApi.builder()
                .baseUrl(endpoint.baseUrl())
                .completionsPath(endpoint.completionsPath())
                .apiKey(props.getApiKey())
                .restClientBuilder(restClientBuilder)
                .build();
    }
}
