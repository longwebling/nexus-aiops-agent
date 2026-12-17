package com.nexus.aiops.core.nodes;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.event.SseEventType;
import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.mcp.SpecialistToolProvider;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.StateModels.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Post-remediation Verification Node (read-only).
 * Waits a sampling window, executes 3 business HTTP probes against target-demo-service,
 * queries mcp-metrics-server & mcp-log-server, computes recovery verdict, and emits REMEDIATION_VERIFIED.
 */
@Component
public class VerifyNode implements NodeAction {

    private static final Logger log = LoggerFactory.getLogger(VerifyNode.class);
    public static final String NODE_NAME = "VerifyNode";
    private static final int PROBE_COUNT = 3;

    private static final Pattern P99_PATTERN = Pattern.compile("(?i)p99\\s*[=:]\\s*([0-9]+(?:\\.[0-9]+)?)\\s*ms");
    private static final Pattern P95_PATTERN = Pattern.compile("(?i)p95\\s*[=:]\\s*([0-9]+(?:\\.[0-9]+)?)\\s*ms");
    private static final Pattern ERR5XX_PATTERN = Pattern.compile("(?i)5xx\\s*[=:]\\s*([0-9]+(?:\\.[0-9]+)?)\\s*%");
    private static final Pattern QPS_PATTERN = Pattern.compile("(?i)qps\\s*[=:]\\s*([0-9]+(?:\\.[0-9]+)?)");

    private final RestClient restClient;
    private final SpecialistToolProvider toolProvider;
    private final ObjectMapper objectMapper;
    private final EventListenerRegistry listenerRegistry;
    private final int waitSeconds;

    @Autowired
    public VerifyNode(
            ObjectProvider<RestClient.Builder> restClientBuilderProvider,
            SpecialistToolProvider toolProvider,
            ObjectMapper objectMapper,
            EventListenerRegistry listenerRegistry,
            @Value("${nexus.target.base-url:http://localhost:8082}") String targetBaseUrl,
            @Value("${nexus.verify.wait-seconds:5}") int waitSeconds
    ) {
        this(restClientBuilderProvider != null
                        ? restClientBuilderProvider.getIfAvailable(RestClient::builder)
                        : RestClient.builder(),
                toolProvider, objectMapper, listenerRegistry, targetBaseUrl, waitSeconds);
    }

    public VerifyNode(
            RestClient.Builder restClientBuilder,
            SpecialistToolProvider toolProvider,
            ObjectMapper objectMapper,
            EventListenerRegistry listenerRegistry,
            String targetBaseUrl,
            int waitSeconds
    ) {
        RestClient.Builder builder = restClientBuilder != null ? restClientBuilder : RestClient.builder();
        this.restClient = builder.baseUrl(normalizeBaseUrl(targetBaseUrl)).build();
        this.toolProvider = toolProvider;
        this.objectMapper = objectMapper;
        this.listenerRegistry = listenerRegistry;
        this.waitSeconds = Math.max(0, waitSeconds);
    }

    private record ProbeSpec(String method, String uri, Object body) {
    }

    @Override
    public Map<String, Object> apply(OverAllState state) {
        String threadId = state.value(GraphStateKeys.THREAD_ID, String.class).orElse("unknown");
        TriageDecision triage = state.value(GraphStateKeys.TRIAGE_DECISION, TriageDecision.class).orElse(null);
        EvidenceBundle bundle = state.value(GraphStateKeys.MERGED_EVIDENCE_BUNDLE, EvidenceBundle.class).orElse(null);
        RootCauseReport report = state.value(GraphStateKeys.ROOT_CAUSE_REPORT, RootCauseReport.class).orElse(null);
        OpsExecutionResult opsResult = state.value(GraphStateKeys.OPS_EXECUTION_RESULT, OpsExecutionResult.class).orElse(null);
        String rawQuery = state.value(GraphStateKeys.RAW_QUERY, String.class).orElse("");
        String targetService = triage != null && triage.targetService() != null && !triage.targetService().isBlank()
                ? triage.targetService()
                : state.value(GraphStateKeys.TARGET_SERVICE, String.class).orElse("target-demo-service");

        long startMs = System.currentTimeMillis();
        Map<String, Object> beforeMetrics = extractBeforeMetrics(bundle, opsResult);

        if (waitSeconds > 0) {
            try {
                Thread.sleep(waitSeconds * 1000L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }

        ProbeSpec probeSpec = selectProbeSpec(triage, report, rawQuery);
        List<Integer> probeHttpStatuses = new ArrayList<>(PROBE_COUNT);
        List<Long> probeLatenciesMs = new ArrayList<>(PROBE_COUNT);
        boolean anyProbeException = false;

        for (int i = 0; i < PROBE_COUNT; i++) {
            long pStart = System.currentTimeMillis();
            int status;
            try {
                status = executeProbe(probeSpec);
            } catch (RestClientResponseException httpEx) {
                status = httpEx.getStatusCode().value();
            } catch (Exception ex) {
                anyProbeException = true;
                status = 0;
                log.warn("VerifyNode probe #{} failed for {} {}: {}", i + 1, probeSpec.method(), probeSpec.uri(), ex.getMessage());
            }
            long pLat = System.currentTimeMillis() - pStart;
            probeHttpStatuses.add(status);
            probeLatenciesMs.add(pLat);
        }

        Map<String, Object> afterMetrics = new LinkedHashMap<>();
        afterMetrics.put("probedEndpoint", probeSpec.uri());
        double avgProbeLatency = probeLatenciesMs.stream().mapToLong(Long::longValue).average().orElse(0.0);
        afterMetrics.put("probeAvgLatencyMs", round2(avgProbeLatency));

        queryAfterMetrics(targetService, probeSpec.uri(), afterMetrics);
        int newErrorLogCount = queryRecentErrorLogCount(targetService);
        afterMetrics.put("newErrorLogCount", newErrorLogCount);

        boolean all200 = !anyProbeException
                && probeHttpStatuses.size() == PROBE_COUNT
                && probeHttpStatuses.stream().allMatch(s -> s == 200);
        Double afterP99 = afterMetrics.get("p99LatencyMs") instanceof Number n ? n.doubleValue() : null;

        VerificationVerdict verdict;
        if (!all200) {
            verdict = VerificationVerdict.STILL_ABNORMAL;
        } else if (((afterP99 != null && afterP99 < 500.0) || avgProbeLatency < 500.0) && newErrorLogCount == 0) {
            verdict = VerificationVerdict.VERIFIED_RECOVERED;
        } else {
            verdict = VerificationVerdict.PARTIALLY_RECOVERED;
        }

        boolean opsExecuted = opsResult != null && opsResult.success();
        String summary = String.format(
                "复检结论 [%s]: 对 %s %s 发起 %d 次探活状态=%s, 平均延迟=%.1fms, 近1分钟新增ERROR日志=%d条",
                verdict.name(), probeSpec.method(), probeSpec.uri(), PROBE_COUNT,
                probeHttpStatuses, avgProbeLatency, newErrorLogCount);

        VerificationResult verificationResult = new VerificationResult(
                verdict,
                List.copyOf(probeHttpStatuses),
                List.copyOf(probeLatenciesMs),
                Collections.unmodifiableMap(beforeMetrics),
                Collections.unmodifiableMap(afterMetrics),
                newErrorLogCount,
                summary,
                Instant.now()
        );

        long totalLatencyMs = System.currentTimeMillis() - startMs;
        Map<String, Object> ssePayload = new LinkedHashMap<>();
        ssePayload.put("opsExecuted", opsExecuted);
        ssePayload.put("verdict", verdict.name());
        ssePayload.put("beforeMetrics", beforeMetrics);
        ssePayload.put("afterMetrics", afterMetrics);
        ssePayload.put("probeHttpStatuses", probeHttpStatuses);
        ssePayload.put("probeLatenciesMs", probeLatenciesMs);
        ssePayload.put("newErrorLogCount", newErrorLogCount);
        ssePayload.put("summary", summary);

        listenerRegistry.get(threadId).onEvent(IncidentEvent.nodeTransition(
                threadId, SseEventType.REMEDIATION_VERIFIED, NODE_NAME, null,
                summary, 0, totalLatencyMs, ssePayload));

        return Map.of(GraphStateKeys.VERIFICATION_RESULT, verificationResult);
    }

    private int executeProbe(ProbeSpec spec) {
        if ("POST".equalsIgnoreCase(spec.method())) {
            Integer code = restClient.post()
                    .uri(spec.uri())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(spec.body() == null ? Map.of() : spec.body())
                    .exchange((req, res) -> res.getStatusCode().value());
            return code == null ? 0 : code;
        }
        String queryUri = "/api/orders/search".equals(spec.uri())
                ? "/api/orders/search?userId=1001&pageSize=20"
                : spec.uri();
        Integer code = restClient.get()
                .uri(queryUri)
                .exchange((req, res) -> res.getStatusCode().value());
        return code == null ? 0 : code;
    }

    private ProbeSpec selectProbeSpec(TriageDecision triage, RootCauseReport report, String rawQuery) {
        List<String> candidates = new ArrayList<>();
        if (triage != null && triage.suspectEndpoints() != null) {
            candidates.addAll(triage.suspectEndpoints());
        }
        if (report != null && report.proposedAction() != null && report.proposedAction().toolArgs() != null) {
            Object ep = report.proposedAction().toolArgs().get("endpoint");
            if (ep != null) {
                candidates.add(String.valueOf(ep));
            }
        }
        if (rawQuery != null) {
            candidates.add(rawQuery);
        }

        for (String c : candidates) {
            if (c == null) {
                continue;
            }
            if (c.contains("/api/orders/checkout")) {
                return new ProbeSpec("POST", "/api/orders/checkout",
                        Map.of("orderNo", "VERIFY-PROBE", "rawAmount", 199.00));
            }
            if (c.contains("/api/orders/fulfill-async")) {
                return new ProbeSpec("POST", "/api/orders/fulfill-async",
                        Map.of("orderNo", "VERIFY-PROBE"));
            }
            if (c.contains("/api/orders/ai-risk-check")) {
                return new ProbeSpec("POST", "/api/orders/ai-risk-check",
                        Map.of("orderNo", "VERIFY-PROBE", "amount", 599.0));
            }
            if (c.contains("/api/orders/search")) {
                return new ProbeSpec("GET", "/api/orders/search", null);
            }
        }
        return new ProbeSpec("GET", "/api/orders/search", null);
    }

    private Map<String, Object> extractBeforeMetrics(EvidenceBundle bundle, OpsExecutionResult opsResult) {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("opsToolName", opsResult != null ? opsResult.toolName() : null);
        before.put("opsExecuted", opsResult != null && opsResult.success());
        if (bundle == null || bundle.evidences() == null) {
            return before;
        }
        List<String> headlines = new ArrayList<>();
        for (DiagnosticEvidence ev : bundle.evidences()) {
            if (ev.anomalyDetected()) {
                headlines.add("[" + ev.source() + "] " + ev.headline());
            }
            if (ev.source() == EvidenceSource.METRICS) {
                before.put("metricsHeadline", ev.headline());
                String combined = String.join(" ",
                        ev.headline() == null ? "" : ev.headline(),
                        ev.keyFindings() == null ? "" : String.join(" ", ev.keyFindings()),
                        ev.rawSnippetSummary() == null ? "" : ev.rawSnippetSummary());
                extractDouble(P99_PATTERN, combined).ifPresent(v -> before.put("p99LatencyMs", v));
                extractDouble(P95_PATTERN, combined).ifPresent(v -> before.put("p95LatencyMs", v));
                extractDouble(ERR5XX_PATTERN, combined).ifPresent(v -> before.put("error5xxRatePercent", v));
                extractDouble(QPS_PATTERN, combined).ifPresent(v -> before.put("currentQps", v));
            }
        }
        if (!headlines.isEmpty()) {
            before.put("anomalyHeadlines", headlines);
        }
        return before;
    }

    private void queryAfterMetrics(String targetService, String uri, Map<String, Object> afterMetrics) {
        if (toolProvider == null) {
            return;
        }
        try {
            List<ToolCallback> tools = toolProvider.getToolsFor(EvidenceSource.METRICS);
            if (tools == null || tools.isEmpty()) {
                return;
            }
            findTool(tools, "query_endpoint_red_metrics").ifPresent(tool -> {
                try {
                    String args = objectMapper.writeValueAsString(Map.of(
                            "service", targetService,
                            "uri", uri,
                            "windowMinutes", 1,
                            "stepSeconds", 15
                    ));
                    JsonNode data = parseToolData(tool.call(args));
                    if (data != null) {
                        copyNumericIfPresent(data, afterMetrics, "currentQps");
                        copyNumericIfPresent(data, afterMetrics, "p95LatencyMs");
                        copyNumericIfPresent(data, afterMetrics, "p99LatencyMs");
                        copyNumericIfPresent(data, afterMetrics, "error5xxRatePercent");
                    }
                } catch (Exception ex) {
                    log.debug("VerifyNode query_endpoint_red_metrics skipped: {}", ex.getMessage());
                }
            });

            findTool(tools, "query_jvm_and_thread_pool_metrics").ifPresent(tool -> {
                try {
                    String args = objectMapper.writeValueAsString(Map.of(
                            "service", targetService,
                            "windowMinutes", 1
                    ));
                    JsonNode data = parseToolData(tool.call(args));
                    if (data != null) {
                        copyNumericIfPresent(data, afterMetrics, "jvmHeapUsedPercent");
                        copyNumericIfPresent(data, afterMetrics, "hikariActiveConnections");
                        copyNumericIfPresent(data, afterMetrics, "hikariPendingThreads");
                        if (data.has("threadPools")) {
                            afterMetrics.put("threadPools", objectMapper.convertValue(
                                    data.get("threadPools"), new TypeReference<List<Map<String, Object>>>() {}));
                        }
                    }
                } catch (Exception ex) {
                    log.debug("VerifyNode query_jvm_and_thread_pool_metrics skipped: {}", ex.getMessage());
                }
            });
        } catch (Exception ex) {
            log.warn("VerifyNode metrics check degraded gracefully: {}", ex.getMessage());
        }
    }

    private int queryRecentErrorLogCount(String targetService) {
        if (toolProvider == null) {
            return 0;
        }
        try {
            List<ToolCallback> tools = toolProvider.getToolsFor(EvidenceSource.LOG);
            if (tools == null || tools.isEmpty()) {
                return 0;
            }
            Optional<ToolCallback> logTool = findTool(tools, "query_error_logs");
            if (logTool.isEmpty()) {
                return 0;
            }
            Instant now = Instant.now();
            String args = objectMapper.writeValueAsString(Map.of(
                    "service", targetService,
                    "startTime", now.minusSeconds(60).toString(),
                    "endTime", now.toString(),
                    "minLevel", "ERROR",
                    "limitGroups", 10
            ));
            JsonNode data = parseToolData(logTool.get().call(args));
            if (data != null) {
                if (data.has("totalMatchedLines")) {
                    return Math.max(0, data.get("totalMatchedLines").asInt(0));
                }
                if (data.has("groups") && data.get("groups").isArray()) {
                    return data.get("groups").size();
                }
            }
        } catch (Exception ex) {
            log.warn("VerifyNode log check degraded gracefully: {}", ex.getMessage());
        }
        return 0;
    }

    private JsonNode parseToolData(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(rawJson);
            if (root.isArray() && !root.isEmpty() && root.get(0).has("text")) {
                root = objectMapper.readTree(root.get(0).path("text").asText("{}"));
            }
            if (root.has("data") && root.get("data").isObject()) {
                return root.get("data");
            }
            return root;
        } catch (Exception e) {
            return null;
        }
    }

    private static Optional<ToolCallback> findTool(List<ToolCallback> tools, String name) {
        return tools.stream()
                .filter(t -> t.getToolDefinition() != null && name.equals(t.getToolDefinition().name()))
                .findFirst();
    }

    private static void copyNumericIfPresent(JsonNode source, Map<String, Object> target, String field) {
        if (source.has(field) && source.get(field).isNumber()) {
            target.put(field, source.get(field).numberValue());
        }
    }

    private static Optional<Double> extractDouble(Pattern p, String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        Matcher m = p.matcher(text);
        if (m.find()) {
            try {
                return Optional.of(Double.parseDouble(m.group(1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return Optional.empty();
    }

    private static String normalizeBaseUrl(String raw) {
        String base = (raw == null || raw.isBlank()) ? "http://localhost:8082" : raw.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
