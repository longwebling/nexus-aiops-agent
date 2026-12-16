package com.nexus.aiops.mcp.common;

import java.time.Instant;

/**
 * Unified response envelope returned by all Nexus MCP tools.
 */
public record McpToolEnvelope<T>(
        boolean success,
        String serverName,
        String toolName,
        RiskLevel riskLevel,
        boolean truncated,
        String summary,
        T data,
        Instant collectedAt,
        String errorMessage
) {
    public static <T> McpToolEnvelope<T> ok(
            String serverName,
            String toolName,
            RiskLevel riskLevel,
            String summary,
            T data
    ) {
        return new McpToolEnvelope<>(true, serverName, toolName, riskLevel, false, summary, data, Instant.now(), null);
    }

    public static <T> McpToolEnvelope<T> ok(
            String serverName,
            String toolName,
            RiskLevel riskLevel,
            boolean truncated,
            String summary,
            T data
    ) {
        return new McpToolEnvelope<>(true, serverName, toolName, riskLevel, truncated, summary, data, Instant.now(), null);
    }

    public static <T> McpToolEnvelope<T> fail(
            String serverName,
            String toolName,
            RiskLevel riskLevel,
            String errorMessage
    ) {
        return new McpToolEnvelope<>(false, serverName, toolName, riskLevel, false, errorMessage, null, Instant.now(), errorMessage);
    }
}
