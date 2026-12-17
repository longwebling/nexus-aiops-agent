package com.nexus.aiops.core.event;

import java.time.Instant;
import java.util.Map;

/**
 * Structured event emitted by agent-core nodes and persisted/streamed by agent-api.
 */
public record IncidentEvent(
        String threadId,
        SseEventType eventType,
        String agentName,
        int stepIndex,
        String traceType,
        String modelAlias,
        String mcpServer,
        String toolName,
        Map<String, Object> toolArgs,
        String summary,
        boolean truncated,
        int tokensUsed,
        long latencyMs,
        String status,
        Map<String, Object> payload,
        Instant timestamp
) {
    public static IncidentEvent nodeTransition(
            String threadId,
            SseEventType eventType,
            String agentName,
            String modelAlias,
            String summary,
            int tokensUsed,
            long latencyMs,
            Map<String, Object> payload
    ) {
        return new IncidentEvent(
                threadId, eventType, agentName, 0,
                modelAlias != null ? "LLM_INFERENCE" : "STATE_TRANSITION",
                modelAlias, null, null, null, summary, false,
                tokensUsed, latencyMs, "SUCCESS", payload, Instant.now()
        );
    }

    public static IncidentEvent toolCalled(
            String threadId,
            String agentName,
            int stepIndex,
            String mcpServer,
            String toolName,
            Map<String, Object> toolArgs,
            Map<String, Object> payload
    ) {
        return new IncidentEvent(
                threadId, SseEventType.MCP_TOOL_CALLED, agentName, stepIndex,
                "MCP_TOOL_CALL", null, mcpServer, toolName, toolArgs,
                "Calling " + mcpServer + "/" + toolName, false,
                0, 0L, "SUCCESS", payload, Instant.now()
        );
    }

    public static IncidentEvent toolResult(
            String threadId,
            String agentName,
            int stepIndex,
            String mcpServer,
            String toolName,
            Map<String, Object> toolArgs,
            String summary,
            boolean truncated,
            long latencyMs,
            String status,
            Map<String, Object> payload
    ) {
        return new IncidentEvent(
                threadId, SseEventType.MCP_TOOL_RESULT, agentName, stepIndex,
                "MCP_TOOL_CALL", null, mcpServer, toolName, toolArgs,
                summary, truncated, 0, latencyMs, status, payload, Instant.now()
        );
    }
}
