package com.nexus.aiops.core;

import com.nexus.aiops.core.llm.IncidentTraceContext;
import com.nexus.aiops.core.llm.NexusLlmConfig;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class NexusLlmConfigTest {

    @Test
    void normalizesBaseUrlsWithAndWithoutV1Suffix() {
        var dashscope = NexusLlmConfig.normalizeEndpoint("https://dashscope.aliyuncs.com/compatible-mode/v1/");
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1", dashscope.baseUrl());
        assertEquals("/chat/completions", dashscope.completionsPath());

        var gateway = NexusLlmConfig.normalizeEndpoint("http://localhost:8080/v1");
        assertEquals("http://localhost:8080/v1", gateway.baseUrl());
        assertEquals("/chat/completions", gateway.completionsPath());

        var deepseek = NexusLlmConfig.normalizeEndpoint("https://api.deepseek.com");
        assertEquals("https://api.deepseek.com", deepseek.baseUrl());
        assertEquals("/v1/chat/completions", deepseek.completionsPath());
    }

    @Test
    void injectsObservabilityHeadersFromIncidentTraceContext() {
        RestClient.Builder builder = RestClient.builder()
                .baseUrl("http://gateway.local:8080")
                .requestInterceptor(NexusLlmConfig.tracingHeaderInterceptor());
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("http://gateway.local:8080/v1/chat/completions"))
                .andExpect(header(NexusLlmConfig.HEADER_SOURCE_APP, NexusLlmConfig.SOURCE_APP_VALUE))
                .andExpect(header(NexusLlmConfig.HEADER_NO_CACHE, "true"))
                .andExpect(header(NexusLlmConfig.HEADER_THREAD_ID, "inc_20261217_abc12345"))
                .andExpect(header(NexusLlmConfig.HEADER_AGENT_NODE, "SqlAgentNode"))
                .andExpect(header(NexusLlmConfig.HEADER_TRACE_ID, "inc_20261217_abc12345:SqlAgentNode"))
                .andRespond(withSuccess("{\"ok\":true}", MediaType.APPLICATION_JSON));

        RestClient client = builder.build();
        String resp = IncidentTraceContext.withContext("inc_20261217_abc12345", "SqlAgentNode", () ->
                client.post().uri("/v1/chat/completions").body("{}").retrieve().body(String.class));

        assertEquals("{\"ok\":true}", resp);
        server.verify();
        assertNull(IncidentTraceContext.current(), "Trace context must be cleaned up after scope");

        String longTrace = NexusLlmConfig.buildGatewayTraceId(
                "inc_20261221_very_long_thread_identifier_12345678901234567890", "MetricsAgentNode");
        assertEquals(64, longTrace.length());
    }
}
