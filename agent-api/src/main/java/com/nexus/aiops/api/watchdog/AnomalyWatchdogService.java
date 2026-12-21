package com.nexus.aiops.api.watchdog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.api.dto.AlertmanagerWebhookPayload;
import com.nexus.aiops.api.service.AlertDedupStore;
import com.nexus.aiops.api.service.IncidentOrchestrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Built-in autonomous anomaly watchdog patrolling Prometheus metrics every 5s.
 * Evaluates the same 5 production signals as deploy/prometheus/alert_rules.yml with
 * consecutive-breach anti-spike confirmation (default 2 ticks = 10s), and feeds firing
 * alerts into the unified Alertmanager webhook & Redis dedup pipeline.
 */
@Service
public class AnomalyWatchdogService {

    private static final Logger log = LoggerFactory.getLogger(AnomalyWatchdogService.class);
    private static final int MAX_RECENT_TRIGGERS = 10;

    public record RuleSpec(
            String alertName,
            String displayName,
            String severity,
            String defaultUri,
            String unit,
            double threshold,
            String promQl
    ) {
    }

    public record RuleSnapshot(
            String alertName,
            String displayName,
            String severity,
            String status, // OK | PENDING | FIRING | NO_DATA
            double currentValue,
            double threshold,
            String unit,
            int consecutiveBreaches,
            int requiredBreaches,
            String detail
    ) {
    }

    private final WatchdogProperties properties;
    private final AutoRemediationPolicy policy;
    private final IncidentOrchestrationService orchestrationService;
    private final AlertDedupStore alertDedupStore;
    private final ObjectMapper objectMapper;
    private final RestClient promClient;

    private final List<RuleSpec> rules;
    private final Map<String, Integer> breachCounters = new ConcurrentHashMap<>();
    private final Map<String, RuleSnapshot> latestSnapshots = new ConcurrentHashMap<>();
    private final Deque<Map<String, Object>> recentTriggers = new ConcurrentLinkedDeque<>();

    private volatile boolean prometheusReachable = false;
    private volatile Instant lastCheckedAt;
    private volatile String lastTriggeredThreadId;
    private volatile String lastTriggeredAlertName;
    private volatile Instant lastTriggeredAt;

    @Autowired
    public AnomalyWatchdogService(
            WatchdogProperties properties,
            AutoRemediationPolicy policy,
            IncidentOrchestrationService orchestrationService,
            AlertDedupStore alertDedupStore,
            ObjectMapper objectMapper
    ) {
        this(properties, policy, orchestrationService, alertDedupStore, objectMapper, buildDefaultClient(properties));
    }

    public AnomalyWatchdogService(
            WatchdogProperties properties,
            AutoRemediationPolicy policy,
            IncidentOrchestrationService orchestrationService,
            AlertDedupStore alertDedupStore,
            ObjectMapper objectMapper,
            RestClient.Builder restClientBuilder
    ) {
        this(properties, policy, orchestrationService, alertDedupStore, objectMapper,
                restClientBuilder.baseUrl(properties.getPrometheusBaseUrl()).build());
    }

    private AnomalyWatchdogService(
            WatchdogProperties properties,
            AutoRemediationPolicy policy,
            IncidentOrchestrationService orchestrationService,
            AlertDedupStore alertDedupStore,
            ObjectMapper objectMapper,
            RestClient promClient
    ) {
        this.properties = properties;
        this.policy = policy;
        this.orchestrationService = orchestrationService;
        this.alertDedupStore = alertDedupStore;
        this.objectMapper = objectMapper;
        this.promClient = promClient;
        this.rules = buildRuleSpecs(properties);
        for (RuleSpec r : rules) {
            latestSnapshots.put(r.alertName(), new RuleSnapshot(
                    r.alertName(), r.displayName(), r.severity(), "OK", 0.0,
                    r.threshold(), r.unit(), 0, Math.max(1, properties.getConsecutiveBreachesRequired()),
                    "等待首次巡检采样"
            ));
        }
    }

    private static RestClient buildDefaultClient(WatchdogProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(3));
        return RestClient.builder()
                .baseUrl(properties.getPrometheusBaseUrl())
                .requestFactory(factory)
                .build();
    }

    private static List<RuleSpec> buildRuleSpecs(WatchdogProperties p) {
        String svc = p.getTargetService();
        return List.of(
                new RuleSpec(
                        "TargetHighP99Latency",
                        "接口 P99 延迟",
                        "P1",
                        "/api/orders/search",
                        "ms",
                        p.getP99LatencyThresholdMs(),
                        String.format("1000 * histogram_quantile(0.99, sum(rate(http_server_requests_seconds_bucket{application=\"%s\",uri=~\"/api/.*\"}[1m])) by (le))", svc)
                ),
                new RuleSpec(
                        "TargetHigh5xxErrorRate",
                        "接口 5xx 错误率",
                        "P0",
                        "/api/orders/checkout",
                        "%",
                        p.getError5xxRateThresholdPercent(),
                        String.format("100 * sum(rate(http_server_requests_seconds_count{application=\"%s\",uri=~\"/api/.*\",outcome=\"SERVER_ERROR\"}[1m])) / clamp_min(sum(rate(http_server_requests_seconds_count{application=\"%s\",uri=~\"/api/.*\"}[1m])), 0.001)", svc, svc)
                ),
                new RuleSpec(
                        "TargetThreadPoolRejected",
                        "业务线程池拒绝数",
                        "P0",
                        "/api/orders/fulfill-async",
                        "次/分",
                        p.getThreadPoolRejectedThreshold(),
                        String.format("sum(increase(nexus_thread_pool_rejected_total{application=\"%s\"}[1m]))", svc)
                ),
                new RuleSpec(
                        "TargetDbPoolOrHeapPressure",
                        "连接池等待 / 堆内存压力",
                        "P1",
                        "/api/orders/search",
                        "%",
                        p.getJvmHeapThresholdPercent(),
                        String.format("max(vector(0) or (100 * (sum(hikaricp_connections_pending{application=\"%s\"}) > bool 0)) or (100 * sum(jvm_memory_used_bytes{application=\"%s\",area=\"heap\"}) / clamp_min(sum(jvm_memory_max_bytes{application=\"%s\",area=\"heap\"}), 1)))", svc, svc, svc)
                ),
                new RuleSpec(
                        "AegisGatewayFaultRate",
                        "Aegis 网关 429/5xx 率",
                        "P0",
                        "/api/orders/ai-risk-check",
                        "%",
                        p.getGatewayFaultRateThresholdPercent(),
                        "100 * sum(increase(aegis_gateway_requests_total{status=~\"429|502|503|504\"}[2m])) / clamp_min(sum(increase(aegis_gateway_requests_total[2m])), 1)"
                )
        );
    }

    @Scheduled(fixedDelayString = "${nexus.watchdog.poll-interval-ms:5000}", initialDelay = 8000L)
    public void scheduledPatrol() {
        if (!policy.isWatchdogEnabled()) {
            return;
        }
        try {
            evaluateOnce(false);
        } catch (Exception ex) {
            log.debug("Watchdog patrol cycle skipped: {}", ex.getMessage());
        }
    }

    /**
     * Evaluates all 5 PromQL anomaly rules once.
     *
     * @param forceDispatchEvenIfDisabled true when invoked via manual POST /api/v1/watchdog/check-now
     */
    public Map<String, Object> evaluateOnce(boolean forceDispatchEvenIfDisabled) {
        Instant now = Instant.now();
        this.lastCheckedAt = now;
        int requiredBreaches = Math.max(1, properties.getConsecutiveBreachesRequired());

        boolean anyQuerySucceeded = false;
        List<AlertmanagerWebhookPayload.AlertItem> firingAlerts = new ArrayList<>();

        for (RuleSpec rule : rules) {
            QueryResult qr = queryScalar(rule.promQl());
            if (qr.reachable()) {
                anyQuerySucceeded = true;
            }
            if (!qr.reachable()) {
                latestSnapshots.put(rule.alertName(), new RuleSnapshot(
                        rule.alertName(), rule.displayName(), rule.severity(), "NO_DATA",
                        0.0, rule.threshold(), rule.unit(), 0, requiredBreaches,
                        "Prometheus 不可达"
                ));
                continue;
            }

            double val = round2(qr.value().orElse(0.0));
            boolean breached = val > rule.threshold();
            int breaches = breached ? breachCounters.merge(rule.alertName(), 1, Integer::sum) : 0;
            if (!breached) {
                breachCounters.put(rule.alertName(), 0);
            }

            String status = !breached ? "OK" : (breaches >= requiredBreaches ? "FIRING" : "PENDING");
            String detail = breached
                    ? String.format("当前 %.2f%s > 阈值 %.1f%s（连续 %d/%d 次）",
                    val, rule.unit(), rule.threshold(), rule.unit(), breaches, requiredBreaches)
                    : String.format("当前 %.2f%s（阈值 %.1f%s）", val, rule.unit(), rule.threshold(), rule.unit());

            latestSnapshots.put(rule.alertName(), new RuleSnapshot(
                    rule.alertName(), rule.displayName(), rule.severity(), status,
                    val, rule.threshold(), rule.unit(), breaches, requiredBreaches, detail
            ));

            if (breached && breaches >= requiredBreaches) {
                Map<String, String> labels = new LinkedHashMap<>();
                labels.put("alertname", rule.alertName());
                labels.put("severity", rule.severity());
                labels.put("service", properties.getTargetService());
                labels.put("uri", rule.defaultUri());
                labels.put("detector", "nexus-watchdog");

                Map<String, String> annotations = new LinkedHashMap<>();
                annotations.put("summary", String.format("%s 异常 (%.2f%s > %.1f%s)",
                        rule.displayName(), val, rule.unit(), rule.threshold(), rule.unit()));
                annotations.put("description", String.format(
                        "自动巡检连续 %d 次检测到 %s 的 %s 达到 %.2f%s（阈值 %.1f%s），已自动触发全链路排障。",
                        breaches, properties.getTargetService(), rule.displayName(), val, rule.unit(), rule.threshold(), rule.unit()));

                firingAlerts.add(new AlertmanagerWebhookPayload.AlertItem(
                        "firing",
                        null,
                        labels,
                        annotations,
                        now.toString()
                ));
            }
        }

        this.prometheusReachable = anyQuerySucceeded;

        Map<String, Object> dispatchResult = Map.of("dispatched", false, "firingCount", firingAlerts.size());
        if (!firingAlerts.isEmpty() && (policy.isWatchdogEnabled() || forceDispatchEvenIfDisabled)) {
            // Dispatch only the highest-priority firing alert first (active-session guard suppresses storms)
            AlertmanagerWebhookPayload.AlertItem primary = firingAlerts.stream()
                    .min(Comparator.comparing(a -> "P0".equals(a.labels().get("severity")) ? 0 : 1))
                    .orElse(firingAlerts.get(0));
            AlertmanagerWebhookPayload payload = new AlertmanagerWebhookPayload("firing", List.of(primary));
            dispatchResult = orchestrationService.handleAlertmanagerWebhook(payload);
            recordDispatchIfTriggered(primary, dispatchResult, now);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checkedAt", now.toString());
        result.put("prometheusReachable", prometheusReachable);
        result.put("firingCount", firingAlerts.size());
        result.put("dispatchResult", dispatchResult);
        result.put("rules", orderedSnapshots());
        return result;
    }

    @SuppressWarnings("unchecked")
    private void recordDispatchIfTriggered(
            AlertmanagerWebhookPayload.AlertItem alert,
            Map<String, Object> dispatchResult,
            Instant now
    ) {
        Object incidentsObj = dispatchResult.get("incidents");
        if (!(incidentsObj instanceof List<?> list) || list.isEmpty()) {
            return;
        }
        Object first = list.get(0);
        if (!(first instanceof Map<?, ?> item)) {
            return;
        }
        boolean dedup = Boolean.TRUE.equals(item.get("deduplicated"));
        boolean suppressed = Boolean.TRUE.equals(item.get("suppressed"));
        String threadId = item.get("threadId") != null ? String.valueOf(item.get("threadId")) : null;
        if (!dedup && !suppressed && threadId != null) {
            String alertName = alert.labels().getOrDefault("alertname", "UnknownAlert");
            this.lastTriggeredThreadId = threadId;
            this.lastTriggeredAlertName = alertName;
            this.lastTriggeredAt = now;

            Map<String, Object> record = new LinkedHashMap<>();
            record.put("alertName", alertName);
            record.put("severity", alert.labels().getOrDefault("severity", "P1"));
            record.put("summary", alert.annotations().getOrDefault("summary", alertName));
            record.put("threadId", threadId);
            record.put("triggeredAt", now.toString());
            recentTriggers.addFirst(record);
            while (recentTriggers.size() > MAX_RECENT_TRIGGERS) {
                recentTriggers.removeLast();
            }
            log.warn("[Watchdog] Auto-triggered incident threadId={} for alert={}", threadId, alertName);
        }
    }

    public int resetCooldownAndCounters() {
        breachCounters.clear();
        for (RuleSpec r : rules) {
            RuleSnapshot old = latestSnapshots.get(r.alertName());
            if (old != null) {
                latestSnapshots.put(r.alertName(), new RuleSnapshot(
                        old.alertName(), old.displayName(), old.severity(), "OK",
                        0.0, old.threshold(), old.unit(), 0, old.requiredBreaches(),
                        "已重置冷却与连续超标计数"
                ));
            }
        }
        int cleared = alertDedupStore != null ? alertDedupStore.clearAll() : 0;
        log.info("[Watchdog] Reset breach counters and cleared {} Redis alert dedup keys", cleared);
        return cleared;
    }

    public Map<String, Object> getStatusSnapshot() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("enabled", policy.isWatchdogEnabled());
        status.put("autoRemediationEnabled", policy.isAutoRemediationEnabled());
        status.put("autoRemediationMinConfidence", policy.getMinConfidence());
        status.put("autoRemediationAllowedTools", policy.getAllowedTools());
        status.put("pollIntervalMs", properties.getPollIntervalMs());
        status.put("consecutiveBreachesRequired", properties.getConsecutiveBreachesRequired());
        status.put("targetService", properties.getTargetService());
        status.put("prometheusBaseUrl", properties.getPrometheusBaseUrl());
        status.put("prometheusReachable", prometheusReachable);
        status.put("lastCheckedAt", lastCheckedAt != null ? lastCheckedAt.toString() : null);
        status.put("lastTriggeredThreadId", lastTriggeredThreadId);
        status.put("lastTriggeredAlertName", lastTriggeredAlertName);
        status.put("lastTriggeredAt", lastTriggeredAt != null ? lastTriggeredAt.toString() : null);
        status.put("rules", orderedSnapshots());
        status.put("recentTriggers", List.copyOf(recentTriggers));
        return status;
    }

    private List<RuleSnapshot> orderedSnapshots() {
        return rules.stream()
                .map(r -> latestSnapshots.get(r.alertName()))
                .filter(Objects::nonNull)
                .toList();
    }

    private record QueryResult(boolean reachable, Optional<Double> value) {
    }

    private QueryResult queryScalar(String promQl) {
        try {
            String body = promClient.get()
                    .uri(uriBuilder -> uriBuilder.path("/api/v1/query")
                            .queryParam("query", "{promQl}")
                            .build(promQl))
                    .retrieve()
                    .body(String.class);
            if (body == null || body.isBlank()) {
                return new QueryResult(true, Optional.empty());
            }
            JsonNode root = objectMapper.readTree(body);
            JsonNode results = root.path("data").path("result");
            if (results.isArray() && !results.isEmpty()) {
                String rawVal = results.get(0).path("value").get(1).asText("NaN");
                double d = Double.parseDouble(rawVal);
                return new QueryResult(true, Double.isFinite(d) ? Optional.of(d) : Optional.empty());
            }
            return new QueryResult(true, Optional.empty());
        } catch (Exception e) {
            return new QueryResult(false, Optional.empty());
        }
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
