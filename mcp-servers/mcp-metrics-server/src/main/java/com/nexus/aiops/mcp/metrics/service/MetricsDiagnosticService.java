package com.nexus.aiops.mcp.metrics.service;

import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.common.RiskLevel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class MetricsDiagnosticService {

    private static final String SERVER_NAME = "mcp-metrics-server";
    private final PrometheusQueryClient promClient;
    private final AegisAdminMetricsClient aegisAdminClient;

    public MetricsDiagnosticService(PrometheusQueryClient promClient) {
        this(promClient, null);
    }

    @Autowired
    public MetricsDiagnosticService(PrometheusQueryClient promClient, AegisAdminMetricsClient aegisAdminClient) {
        this.promClient = promClient;
        this.aegisAdminClient = aegisAdminClient;
    }

    public McpToolEnvelope<Map<String, Object>> queryEndpointRedMetrics(
            String service, String uri, Integer windowMinutes, Integer stepSeconds
    ) {
        String svc = (service == null || service.isBlank()) ? "target-demo-service" : service;
        int win = Math.max(1, Math.min(windowMinutes == null ? 15 : windowMinutes, 120));
        int step = Math.max(5, Math.min(stepSeconds == null ? 30 : stepSeconds, 300));
        String selector = buildHttpSelector(svc, uri);

        String qpsQuery = String.format("sum(rate(http_server_requests_seconds_count{%s}[1m]))", selector);
        String errQuery = String.format(
                "100 * sum(rate(http_server_requests_seconds_count{%s,outcome=\"SERVER_ERROR\"}[1m])) / clamp_min(sum(rate(http_server_requests_seconds_count{%s}[1m])), 0.0001)",
                selector, selector);
        String p95Query = String.format(
                "1000 * histogram_quantile(0.95, sum(rate(http_server_requests_seconds_bucket{%s}[1m])) by (le))", selector);
        String p99Query = String.format(
                "1000 * histogram_quantile(0.99, sum(rate(http_server_requests_seconds_bucket{%s}[1m])) by (le))", selector);

        double currentQps = round2(promClient.queryInstantScalar(qpsQuery).orElse(0.0));
        double errorRate = round2(promClient.queryInstantScalar(errQuery).orElse(0.0));
        double p95Ms = round2(promClient.queryInstantScalar(p95Query).orElse(0.0));
        double p99Ms = round2(promClient.queryInstantScalar(p99Query).orElse(0.0));

        Instant end = Instant.now();
        Instant start = end.minus(win, ChronoUnit.MINUTES);
        List<Map<String, Object>> p99Series = promClient.queryRangeSeries(p99Query, start, end, step);
        double peakP99 = p99Series.stream()
                .mapToDouble(p -> ((Number) p.get("value")).doubleValue())
                .max().orElse(p99Ms);
        String anomalyStart = p99Series.stream()
                .filter(p -> ((Number) p.get("value")).doubleValue() > 500.0)
                .map(p -> String.valueOf(p.get("timestamp")))
                .findFirst().orElse(null);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("service", svc);
        data.put("uri", uri == null ? "ALL" : uri);
        data.put("currentQps", currentQps);
        data.put("peakP99LatencyMs", round2(peakP99));
        data.put("error5xxRatePercent", errorRate);
        data.put("p95LatencyMs", p95Ms);
        data.put("p99LatencyMs", p99Ms);
        data.put("anomalyStartTime", anomalyStart);
        data.put("timeSeries", p99Series);

        String summary = String.format("%s (%s): QPS=%.2f, 5xx=%.2f%%, P95=%.1fms, P99=%.1fms",
                svc, uri == null ? "ALL" : uri, currentQps, errorRate, p95Ms, p99Ms);
        return McpToolEnvelope.ok(SERVER_NAME, "query_endpoint_red_metrics", RiskLevel.READ_ONLY, summary, data);
    }

    public McpToolEnvelope<Map<String, Object>> queryJvmAndThreadPoolMetrics(String service, Integer windowMinutes) {
        String svc = (service == null || service.isBlank()) ? "target-demo-service" : service;
        int win = Math.max(1, Math.min(windowMinutes == null ? 15 : windowMinutes, 120));

        double heapUsedPct = round2(promClient.queryInstantScalar(
                String.format("100 * sum(jvm_memory_used_bytes{application=\"%s\",area=\"heap\"}) / clamp_min(sum(jvm_memory_max_bytes{application=\"%s\",area=\"heap\"}), 1)", svc, svc)
        ).orElse(0.0));
        double gcPauseMsPerMin = round2(promClient.queryInstantScalar(
                String.format("1000 * 60 * sum(rate(jvm_gc_pause_seconds_sum{application=\"%s\"}[%dm]))", svc, Math.min(win, 5))
        ).orElse(0.0));
        double hikariActive = round2(promClient.queryInstantScalar(
                String.format("sum(hikaricp_connections_active{application=\"%s\"})", svc)).orElse(0.0));
        double hikariPending = round2(promClient.queryInstantScalar(
                String.format("sum(hikaricp_connections_pending{application=\"%s\"})", svc)).orElse(0.0));

        double poolActive = round2(promClient.queryInstantScalar(
                String.format("nexus_thread_pool_active_threads{application=\"%s\",pool=\"order-fulfill-pool\"}", svc)).orElse(0.0));
        double poolMax = round2(promClient.queryInstantScalar(
                String.format("nexus_thread_pool_max_threads{application=\"%s\",pool=\"order-fulfill-pool\"}", svc)).orElse(0.0));
        double poolQueued = round2(promClient.queryInstantScalar(
                String.format("nexus_thread_pool_queue_size{application=\"%s\",pool=\"order-fulfill-pool\"}", svc)).orElse(0.0));
        double poolCap = round2(promClient.queryInstantScalar(
                String.format("nexus_thread_pool_queue_capacity{application=\"%s\",pool=\"order-fulfill-pool\"}", svc)).orElse(20.0));
        double poolRejected = round2(promClient.queryInstantScalar(
                String.format("nexus_thread_pool_rejected_total{application=\"%s\",pool=\"order-fulfill-pool\"}", svc)).orElse(0.0));

        Map<String, Object> poolInfo = Map.of(
                "poolName", "order-fulfill-pool",
                "activeThreads", (int) poolActive,
                "maxThreads", (int) poolMax,
                "queuedTasks", (int) poolQueued,
                "queueCapacity", (int) poolCap,
                "rejectedTotal", (long) poolRejected
        );

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("service", svc);
        data.put("jvmHeapUsedPercent", heapUsedPct);
        data.put("gcPauseMsPerMin", gcPauseMsPerMin);
        data.put("hikariActiveConnections", (int) hikariActive);
        data.put("hikariPendingThreads", (int) hikariPending);
        data.put("threadPools", List.of(poolInfo));

        String summary = String.format("%s 资源指标: Heap=%.1f%%, HikariActive=%d (Pending=%d), order-fulfill-pool=%d/%d (rejected=%d)",
                svc, heapUsedPct, (int) hikariActive, (int) hikariPending, (int) poolActive, (int) poolMax, (long) poolRejected);
        return McpToolEnvelope.ok(SERVER_NAME, "query_jvm_and_thread_pool_metrics", RiskLevel.READ_ONLY, summary, data);
    }

    public McpToolEnvelope<Map<String, Object>> queryLlmGatewayMetrics(String routeAlias, Integer windowMinutes) {
        int win = Math.max(1, Math.min(windowMinutes == null ? 15 : windowMinutes, 120));
        String routeFilter = (routeAlias != null && !routeAlias.isBlank())
                ? String.format("route=\"%s\"", escapeLabel(routeAlias)) : "";

        String totalExpr = routeFilter.isEmpty()
                ? String.format("sum(increase(aegis_gateway_requests_total[%dm]))", win)
                : String.format("sum(increase(aegis_gateway_requests_total{%s}[%dm]))", routeFilter, win);
        String r429Expr = routeFilter.isEmpty()
                ? String.format("sum(increase(aegis_gateway_requests_total{status=\"429\"}[%dm]))", win)
                : String.format("sum(increase(aegis_gateway_requests_total{%s,status=\"429\"}[%dm]))", routeFilter, win);
        String r504Expr = routeFilter.isEmpty()
                ? String.format("sum(increase(aegis_gateway_requests_total{status=~\"504|502|503\"}[%dm]))", win)
                : String.format("sum(increase(aegis_gateway_requests_total{%s,status=~\"504|502|503\"}[%dm]))", routeFilter, win);
        String ttftExpr = routeFilter.isEmpty()
                ? String.format("1000 * sum(rate(aegis_gateway_ttft_seconds_sum[%dm])) / clamp_min(sum(rate(aegis_gateway_ttft_seconds_count[%dm])), 0.0001)", win, win)
                : String.format("1000 * sum(rate(aegis_gateway_ttft_seconds_sum{%s}[%dm])) / clamp_min(sum(rate(aegis_gateway_ttft_seconds_count{%s}[%dm])), 0.0001)", routeFilter, win, routeFilter, win);

        double total = promClient.queryInstantScalar(totalExpr).orElse(0.0);
        double cnt429 = promClient.queryInstantScalar(r429Expr).orElse(0.0);
        double cnt504 = promClient.queryInstantScalar(r504Expr).orElse(0.0);
        double avgTtftMs = round2(promClient.queryInstantScalar(ttftExpr).orElse(0.0));
        double rate429Pct = total > 0 ? round2((cnt429 / total) * 100.0) : 0.0;
        double rate504Pct = total > 0 ? round2((cnt504 / total) * 100.0) : 0.0;
        boolean promUp = promClient.isHealthy();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("routeAlias", (routeAlias == null || routeAlias.isBlank()) ? "ALL" : routeAlias);
        data.put("gatewayAvailable", promUp);
        data.put("totalRequests", Math.round(total));
        data.put("rateLimited429Percent", rate429Pct);
        data.put("upstreamTimeout504Percent", rate504Pct);
        String circuitBreakerState = rate504Pct > 30.0 ? "OPEN" : "CLOSED";
        data.put("circuitBreakerState", circuitBreakerState);
        data.put("avgTtftMs", avgTtftMs);

        // Enrich with real-time aegis-llm-gateway Admin telemetry when reachable (graceful fallback otherwise)
        boolean liveGatewayConnected = false;
        if (aegisAdminClient != null) {
            Optional<Map<String, Object>> liveSummaryOpt = aegisAdminClient.fetchMetricsSummary();
            Optional<Map<String, Object>> liveConfigOpt = aegisAdminClient.fetchConfigOverview();
            if (liveSummaryOpt.isPresent()) {
                liveGatewayConnected = true;
                data.put("liveGatewaySummary", liveSummaryOpt.get());
            }
            if (liveConfigOpt.isPresent()) {
                liveGatewayConnected = true;
                Object channelsObj = liveConfigOpt.get().get("channels");
                if (channelsObj instanceof List<?> channels) {
                    data.put("liveGatewayChannels", channels);
                    for (Object ch : channels) {
                        if (ch instanceof Map<?, ?> chMap) {
                            String cbState = String.valueOf(chMap.get("circuitBreakerState"));
                            if ("OPEN".equalsIgnoreCase(cbState) || "HALF_OPEN".equalsIgnoreCase(cbState)) {
                                circuitBreakerState = cbState.toUpperCase(Locale.ROOT);
                                data.put("circuitBreakerState", circuitBreakerState);
                            }
                        }
                    }
                }
                Object routesObj = liveConfigOpt.get().get("routes");
                if (routesObj instanceof List<?> routes) {
                    data.put("liveGatewayRoutes", routes);
                }
            }
        }
        data.put("liveGatewayConnected", liveGatewayConnected);
        if (liveGatewayConnected) {
            data.put("gatewayAvailable", true);
        }

        String summary = String.format("AI 网关 (%s) 最近 %dm: 总请求=%d, 429限流率=%.1f%%, 5xx超时率=%.1f%%, 平均TTFT=%.1fms, 实时网关联动=%s",
                data.get("routeAlias"), win, Math.round(total), rate429Pct, rate504Pct, avgTtftMs, liveGatewayConnected);
        return McpToolEnvelope.ok(SERVER_NAME, "query_llm_gateway_metrics", RiskLevel.READ_ONLY, summary, data);
    }

    private static String buildHttpSelector(String service, String uri) {
        StringBuilder sb = new StringBuilder();
        sb.append("application=\"").append(escapeLabel(service)).append("\"");
        if (uri != null && !uri.isBlank()) {
            sb.append(",uri=\"").append(escapeLabel(uri)).append("\"");
        }
        return sb.toString();
    }

    private static String escapeLabel(String val) {
        return val.replace("\\", "").replace("\"", "");
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
