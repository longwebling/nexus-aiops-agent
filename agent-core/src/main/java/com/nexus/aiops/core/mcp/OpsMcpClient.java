package com.nexus.aiops.core.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.state.StateModels.OpsExecutionResult;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Isolated MCP client exclusively for mcp-ops-server (8095).
 * Never exposed via SpecialistToolProvider so diagnostic specialist agents
 * can never discover or invoke high-risk write tools.
 */
@Component
@EnableConfigurationProperties(NexusMcpProperties.class)
public class OpsMcpClient {

    private static final Logger log = LoggerFactory.getLogger(OpsMcpClient.class);
    public static final String OPS_SERVER_NAME = "mcp-ops-server";

    private final NexusMcpProperties properties;
    private final ObjectMapper objectMapper;
    private McpSyncClient client;

    @Autowired
    public OpsMcpClient(NexusMcpProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public OpsExecutionResult executeTool(String toolName, Map<String, Object> businessParams, String approvalToken) {
        Map<String, Object> cleanParams = new LinkedHashMap<>();
        if (businessParams != null) {
            businessParams.forEach((k, v) -> {
                if (k != null && !"_approvalToken".equals(k) && v != null) {
                    cleanParams.put(k, v);
                }
            });
        }

        Map<String, Object> rpcArgs = new LinkedHashMap<>(cleanParams);
        rpcArgs.put("_approvalToken", approvalToken);

        try {
            McpSchema.CallToolResult result = callWithReconnect(new McpSchema.CallToolRequest(toolName, rpcArgs));
            String rawText = extractText(result);
            return parseEnvelope(toolName, cleanParams, rawText, Boolean.TRUE.equals(result.isError()));
        } catch (Exception ex) {
            log.error("OpsMcpClient execution failed for tool={}: {}", toolName, ex.getMessage(), ex);
            return new OpsExecutionResult(
                    false,
                    OPS_SERVER_NAME,
                    toolName,
                    cleanParams,
                    "调用 mcp-ops-server 失败: " + ex.getMessage(),
                    Map.of(),
                    ex.getMessage(),
                    Instant.now()
            );
        }
    }

    private McpSchema.CallToolResult callWithReconnect(McpSchema.CallToolRequest request) {
        try {
            return getOrConnect().callTool(request);
        } catch (Exception firstEx) {
            log.warn("mcp-ops-server call failed, reconnecting once: {}", firstEx.getMessage());
            evict();
            return getOrConnect().callTool(request);
        }
    }

    private synchronized McpSyncClient getOrConnect() {
        if (client != null) {
            return client;
        }
        String baseUrl = properties.getOpsUrl();
        log.info("Connecting isolated Ops MCP HTTP/SSE client -> {}", baseUrl);
        HttpClientSseClientTransport transport = HttpClientSseClientTransport.builder(baseUrl).build();
        McpSyncClient created = McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(Math.max(5, properties.getRequestTimeoutSeconds())))
                .build();
        created.initialize();
        this.client = created;
        return created;
    }

    private synchronized void evict() {
        if (client != null) {
            try {
                client.close();
            } catch (Exception ignored) {
            }
            client = null;
        }
    }

    private OpsExecutionResult parseEnvelope(
            String toolName,
            Map<String, Object> cleanParams,
            String rawText,
            boolean mcpErrorFlag
    ) {
        if (rawText == null || rawText.isBlank()) {
            return new OpsExecutionResult(
                    !mcpErrorFlag,
                    OPS_SERVER_NAME,
                    toolName,
                    cleanParams,
                    mcpErrorFlag ? "mcp-ops-server returned empty error response" : "Executed " + toolName,
                    Map.of(),
                    mcpErrorFlag ? "Empty error response" : null,
                    Instant.now()
            );
        }
        try {
            JsonNode root = objectMapper.readTree(rawText);
            if (root.isArray() && !root.isEmpty() && root.get(0).has("text")) {
                root = objectMapper.readTree(root.get(0).path("text").asText("{}"));
            }
            boolean success = root.has("success") ? root.get("success").asBoolean(!mcpErrorFlag) : !mcpErrorFlag;
            String summary = root.path("summary").asText("");
            String errorMessage = root.hasNonNull("errorMessage") ? root.get("errorMessage").asText() : null;
            Map<String, Object> data = Map.of();
            if (root.has("data") && root.get("data").isObject()) {
                data = objectMapper.convertValue(root.get("data"), new TypeReference<>() {});
            }
            if (summary.isBlank()) {
                summary = success ? "运维动作执行成功: " + toolName : (errorMessage != null ? errorMessage : rawText);
            }
            return new OpsExecutionResult(
                    success,
                    OPS_SERVER_NAME,
                    toolName,
                    cleanParams,
                    summary,
                    data,
                    success ? null : (errorMessage != null ? errorMessage : summary),
                    Instant.now()
            );
        } catch (Exception parseEx) {
            return new OpsExecutionResult(
                    !mcpErrorFlag,
                    OPS_SERVER_NAME,
                    toolName,
                    cleanParams,
                    rawText,
                    Map.of(),
                    mcpErrorFlag ? rawText : null,
                    Instant.now()
            );
        }
    }

    private static String extractText(McpSchema.CallToolResult result) {
        if (result == null || result.content() == null) {
            return "";
        }
        return result.content().stream()
                .filter(c -> c instanceof McpSchema.TextContent)
                .map(c -> ((McpSchema.TextContent) c).text())
                .collect(Collectors.joining("\n"));
    }

    @PreDestroy
    public synchronized void close() {
        evict();
    }
}
