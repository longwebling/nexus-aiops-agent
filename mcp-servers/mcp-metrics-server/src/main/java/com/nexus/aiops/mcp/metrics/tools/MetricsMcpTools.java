package com.nexus.aiops.mcp.metrics.tools;

import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.metrics.service.MetricsDiagnosticService;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class MetricsMcpTools {

    private final MetricsDiagnosticService metricsDiagnosticService;

    public MetricsMcpTools(MetricsDiagnosticService metricsDiagnosticService) {
        this.metricsDiagnosticService = metricsDiagnosticService;
    }

    @Tool(name = "query_endpoint_red_metrics",
          description = "[READ_ONLY] Query Prometheus RED golden metrics (QPS, 5xx error rate, P95/P99 latency time series) for target service endpoints.")
    public McpToolEnvelope<Map<String, Object>> queryEndpointRedMetrics(
            @ToolParam(required = false, description = "Service application name (default: target-demo-service)") String service,
            @ToolParam(required = false, description = "Optional HTTP URI filter, e.g. /api/orders/search") String uri,
            @ToolParam(required = false, description = "Lookback window in minutes (default: 15)") Integer windowMinutes,
            @ToolParam(required = false, description = "Range step in seconds (default: 30)") Integer stepSeconds
    ) {
        return metricsDiagnosticService.queryEndpointRedMetrics(service, uri, windowMinutes, stepSeconds);
    }

    @Tool(name = "query_jvm_and_thread_pool_metrics",
          description = "[READ_ONLY] Query JVM heap usage, GC pause, HikariCP connection saturation, and business thread pool active/queue/rejected metrics.")
    public McpToolEnvelope<Map<String, Object>> queryJvmAndThreadPoolMetrics(
            @ToolParam(required = false, description = "Service application name (default: target-demo-service)") String service,
            @ToolParam(required = false, description = "Lookback window in minutes (default: 15)") Integer windowMinutes
    ) {
        return metricsDiagnosticService.queryJvmAndThreadPoolMetrics(service, windowMinutes);
    }

    @Tool(name = "query_llm_gateway_metrics",
          description = "[READ_ONLY] Query upstream aegis-llm-gateway Prometheus metrics including 429 rate-limit rate, 5xx upstream timeout rate, circuit breaker state, and TTFT.")
    public McpToolEnvelope<Map<String, Object>> queryLlmGatewayMetrics(
            @ToolParam(required = false, description = "Optional logical route alias, e.g. reasoning-pro or fast-chat") String routeAlias,
            @ToolParam(required = false, description = "Lookback window in minutes (default: 15)") Integer windowMinutes
    ) {
        return metricsDiagnosticService.queryLlmGatewayMetrics(routeAlias, windowMinutes);
    }

    @Configuration
    static class MetricsToolRegistrationConfig {
        @Bean
        ToolCallbackProvider metricsToolCallbackProvider(MetricsMcpTools tools) {
            return MethodToolCallbackProvider.builder().toolObjects(tools).build();
        }
    }
}
