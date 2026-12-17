package com.nexus.aiops.core.react;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.event.IncidentEventListener;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Intercepting ToolCallback wrapper that records call fingerprints, enforces L2 output
 * truncation (4,000 chars), measures latency, and publishes MCP_TOOL_CALLED / MCP_TOOL_RESULT events.
 */
public class TracingToolCallback implements ToolCallback {

    public static final int L2_MAX_RESULT_CHARS = 4000;

    private final ToolCallback delegate;
    private final String threadId;
    private final String agentName;
    private final String mcpServer;
    private final AtomicInteger stepCounter;
    private final Set<String> fingerprints;
    private final IncidentEventListener eventListener;
    private final ObjectMapper objectMapper;

    public TracingToolCallback(
            ToolCallback delegate,
            String threadId,
            String agentName,
            String mcpServer,
            AtomicInteger stepCounter,
            Set<String> fingerprints,
            IncidentEventListener eventListener,
            ObjectMapper objectMapper
    ) {
        this.delegate = delegate;
        this.threadId = threadId;
        this.agentName = agentName;
        this.mcpServer = mcpServer;
        this.stepCounter = stepCounter;
        this.fingerprints = fingerprints;
        this.eventListener = eventListener;
        this.objectMapper = objectMapper;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String toolInput) {
        String toolName = delegate.getToolDefinition().name();
        int step = stepCounter.incrementAndGet();
        Map<String, Object> parsedArgs = parseArgs(toolInput);
        String fp = agentName + ":" + toolName + ":" + sha256Short(toolInput == null ? "" : toolInput);
        fingerprints.add(fp);

        Map<String, Object> callPayload = new LinkedHashMap<>();
        callPayload.put("stepIndex", step);
        callPayload.put("agentName", agentName);
        callPayload.put("mcpServer", mcpServer);
        callPayload.put("toolName", toolName);
        callPayload.put("toolArgs", parsedArgs);
        eventListener.onEvent(IncidentEvent.toolCalled(
                threadId, agentName, step, mcpServer, toolName, parsedArgs, callPayload));

        long start = System.currentTimeMillis();
        String rawResult;
        boolean success = true;
        try {
            rawResult = delegate.call(toolInput);
            if (rawResult == null) {
                rawResult = "{}";
            }
        } catch (Exception ex) {
            success = false;
            rawResult = "{\"success\":false,\"errorMessage\":\"" + escapeJson(ex.getMessage()) + "\"}";
        }
        long latencyMs = System.currentTimeMillis() - start;

        boolean truncated = false;
        String finalResult = rawResult;
        if (rawResult.length() > L2_MAX_RESULT_CHARS) {
            int head = 2800;
            int tail = 800;
            finalResult = rawResult.substring(0, head)
                    + "\n...[TRUNCATED total=" + rawResult.length() + " chars]...\n"
                    + rawResult.substring(rawResult.length() - tail);
            truncated = true;
        }

        String summary = extractSummary(rawResult, toolName, success);
        Map<String, Object> resPayload = new LinkedHashMap<>();
        resPayload.put("stepIndex", step);
        resPayload.put("agentName", agentName);
        resPayload.put("mcpServer", mcpServer);
        resPayload.put("toolName", toolName);
        resPayload.put("success", success);
        resPayload.put("truncated", truncated);
        resPayload.put("summary", summary);
        resPayload.put("latencyMs", latencyMs);

        eventListener.onEvent(IncidentEvent.toolResult(
                threadId, agentName, step, mcpServer, toolName, parsedArgs,
                summary, truncated, latencyMs, success ? "SUCCESS" : "FAILED", resPayload));

        return finalResult;
    }

    private Map<String, Object> parseArgs(String toolInput) {
        if (toolInput == null || toolInput.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(toolInput, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of("raw", toolInput);
        }
    }

    private String extractSummary(String rawResult, String toolName, boolean success) {
        if (!success) {
            return "Tool " + toolName + " execution failed";
        }
        try {
            JsonNode root = objectMapper.readTree(rawResult);
            if (root.has("summary") && !root.path("summary").asText("").isBlank()) {
                return root.path("summary").asText();
            }
            // MCP tool envelope may be wrapped inside text content array
            if (root.isArray() && !root.isEmpty() && root.get(0).has("text")) {
                JsonNode inner = objectMapper.readTree(root.get(0).path("text").asText("{}"));
                if (inner.has("summary")) {
                    return inner.path("summary").asText();
                }
            }
        } catch (Exception ignored) {
        }
        String trimmed = rawResult.replaceAll("\\s+", " ").trim();
        return trimmed.length() > 160 ? trimmed.substring(0, 160) + "..." : trimmed;
    }

    private static String sha256Short(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(input.hashCode());
        }
    }

    private static String escapeJson(String s) {
        return s == null ? "unknown error" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
