package com.nexus.aiops.mcp.log.tools;

import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.log.service.LogQueryService;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class LogMcpTools {

    private final LogQueryService logQueryService;

    public LogMcpTools(LogQueryService logQueryService) {
        this.logQueryService = logQueryService;
    }

    @Tool(name = "query_error_logs",
          description = "[READ_ONLY] Query structured JSONL error/warn logs by service, time window, and keyword; automatically folds framework stack frames and deduplicates by exception fingerprint.")
    public McpToolEnvelope<Map<String, Object>> queryErrorLogs(
            @ToolParam(description = "Target service name, e.g. target-demo-service") String service,
            @ToolParam(required = false, description = "ISO-8601 start time (default: 15 minutes ago)") String startTime,
            @ToolParam(required = false, description = "ISO-8601 end time (default: now)") String endTime,
            @ToolParam(required = false, description = "Minimum log level: WARN or ERROR (default: ERROR)") String minLevel,
            @ToolParam(required = false, description = "Optional keyword or endpoint URI filter") String keyword,
            @ToolParam(required = false, description = "Maximum deduplicated exception groups to return (default: 10, max: 20)") Integer limitGroups
    ) {
        return logQueryService.queryErrorLogs(service, startTime, endTime, minLevel, keyword, limitGroups);
    }

    @Tool(name = "get_logs_by_trace_id",
          description = "[READ_ONLY] Retrieve chronological full-trace logs (INFO/WARN/ERROR) for a single traceId.")
    public McpToolEnvelope<Map<String, Object>> getLogsByTraceId(
            @ToolParam(description = "Request traceId extracted from error logs") String traceId,
            @ToolParam(required = false, description = "Maximum log entries to return (default: 50)") Integer maxLines
    ) {
        return logQueryService.getLogsByTraceId(traceId, maxLines);
    }

    @Tool(name = "aggregate_exception_stats",
          description = "[READ_ONLY] Aggregate Top-K exception classes, affected endpoints, and per-minute error burst timeline.")
    public McpToolEnvelope<Map<String, Object>> aggregateExceptionStats(
            @ToolParam(description = "Target service name, e.g. target-demo-service") String service,
            @ToolParam(required = false, description = "Lookback window in minutes (default: 15, max: 60)") Integer windowMinutes,
            @ToolParam(required = false, description = "Top-K exception types to return (default: 5)") Integer topK
    ) {
        return logQueryService.aggregateExceptionStats(service, windowMinutes, topK);
    }

    @Configuration
    static class LogToolRegistrationConfig {
        @Bean
        ToolCallbackProvider logToolCallbackProvider(LogMcpTools tools) {
            return MethodToolCallbackProvider.builder().toolObjects(tools).build();
        }
    }
}
