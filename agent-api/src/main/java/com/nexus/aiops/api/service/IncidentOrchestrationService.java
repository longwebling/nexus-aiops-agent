package com.nexus.aiops.api.service;

import com.nexus.aiops.api.dto.AlertmanagerWebhookPayload;
import com.nexus.aiops.api.dto.InvestigateRequest;
import com.nexus.aiops.api.repository.IncidentJdbcRepository;
import com.nexus.aiops.api.sse.IncidentSseHub;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.event.SseEventType;
import com.nexus.aiops.core.graph.TroubleshootingGraphService;
import com.nexus.aiops.core.graph.TroubleshootingGraphService.InvestigationCommand;
import com.nexus.aiops.core.graph.TroubleshootingGraphService.TroubleshootingRunResult;
import com.nexus.aiops.core.state.StateModels.RootCauseReport;
import com.nexus.aiops.core.state.StateModels.TriggerSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class IncidentOrchestrationService {

    private static final Logger log = LoggerFactory.getLogger(IncidentOrchestrationService.class);
    private static final Duration ALERT_DEDUP_COOLDOWN = Duration.ofMinutes(5);
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private final TroubleshootingGraphService graphService;
    private final IncidentJdbcRepository repository;
    private final IncidentSseHub sseHub;
    private final AlertDedupStore alertDedupStore;

    public IncidentOrchestrationService(
            TroubleshootingGraphService graphService,
            IncidentJdbcRepository repository,
            IncidentSseHub sseHub,
            AlertDedupStore alertDedupStore
    ) {
        this.graphService = graphService;
        this.repository = repository;
        this.sseHub = sseHub;
        this.alertDedupStore = alertDedupStore;
    }

    public Map<String, Object> startManualInvestigation(InvestigateRequest req) {
        String threadId = generateThreadId();
        String targetService = (req.targetService() == null || req.targetService().isBlank())
                ? "target-demo-service" : req.targetService();
        String title = (req.title() == null || req.title().isBlank())
                ? summarizeTitle(req.query()) : req.title();
        int lookback = req.lookbackMinutes() == null ? 15 : Math.max(1, Math.min(req.lookbackMinutes(), 180));

        launchAsync(threadId, title, TriggerSource.MANUAL, null, targetService, req.query(), null, lookback);

        return Map.of(
                "threadId", threadId,
                "status", "RUNNING",
                "streamUrl", "/api/v1/incidents/" + threadId + "/stream",
                "createdAt", Instant.now().toString()
        );
    }

    public Map<String, Object> handleAlertmanagerWebhook(AlertmanagerWebhookPayload payload) {
        if (payload == null || payload.alerts() == null || payload.alerts().isEmpty()) {
            return Map.of("accepted", false, "reason", "No alerts in webhook payload");
        }

        List<Map<String, Object>> results = new ArrayList<>();
        for (AlertmanagerWebhookPayload.AlertItem alert : payload.alerts()) {
            String alertStatus = alert.status() != null ? alert.status() : payload.status();
            if (!"firing".equalsIgnoreCase(alertStatus)) {
                results.add(Map.of("status", "IGNORED_NON_FIRING", "alertStatus", String.valueOf(alertStatus)));
                continue;
            }

            Map<String, String> labels = alert.labels() == null ? Map.of() : alert.labels();
            Map<String, String> annotations = alert.annotations() == null ? Map.of() : alert.annotations();
            String service = labels.getOrDefault("service", "target-demo-service");
            String alertName = labels.getOrDefault("alertname", "UnknownAlert");
            String uri = labels.getOrDefault("uri", "");
            String fingerprint = (alert.fingerprint() != null && !alert.fingerprint().isBlank())
                    ? alert.fingerprint()
                    : sha256Hex(alertName + "|" + service + "|" + uri);

            String candidateThreadId = generateThreadId();
            Optional<String> existing = alertDedupStore.claimOrGetExisting(
                    fingerprint, candidateThreadId, ALERT_DEDUP_COOLDOWN);
            if (existing.isPresent()) {
                results.add(Map.of(
                        "deduplicated", true,
                        "fingerprint", fingerprint,
                        "threadId", existing.get(),
                        "streamUrl", "/api/v1/incidents/" + existing.get() + "/stream"
                ));
                continue;
            }

            String summary = annotations.getOrDefault("summary", alertName);
            String desc = annotations.getOrDefault("description", summary);
            String title = "[Alert] " + alertName + " - " + summary;
            String query = String.format("Alertmanager Firing Alert [%s] (severity=%s, service=%s, uri=%s): %s. Details: %s",
                    alertName, labels.getOrDefault("severity", "warning"), service, uri, summary, desc);

            Map<String, Object> rawAlertMap = Map.of(
                    "alertname", alertName,
                    "fingerprint", fingerprint,
                    "labels", labels,
                    "annotations", annotations,
                    "startsAt", String.valueOf(alert.startsAt())
            );

            launchAsync(candidateThreadId, title, TriggerSource.ALERT_WEBHOOK, fingerprint, service, query, rawAlertMap, 15);
            results.add(Map.of(
                    "deduplicated", false,
                    "fingerprint", fingerprint,
                    "threadId", candidateThreadId,
                    "streamUrl", "/api/v1/incidents/" + candidateThreadId + "/stream"
            ));
        }

        return Map.of("accepted", true, "processedCount", results.size(), "incidents", results);
    }

    public Optional<Map<String, Object>> getIncidentDetail(String threadId) {
        return repository.findSessionByThreadId(threadId).map(session -> {
            Map<String, Object> detail = new LinkedHashMap<>(session);
            detail.put("stepTraces", repository.findTracesAfterSeq(threadId, 0));
            return detail;
        });
    }

    public Map<String, Object> listIncidents(String status, String triggerSource, String category, int page, int size) {
        return repository.findSessionsPaged(status, triggerSource, category, page, size);
    }

    private void launchAsync(
            String threadId,
            String title,
            TriggerSource triggerSource,
            String alertFingerprint,
            String targetService,
            String rawQuery,
            Map<String, Object> alertPayload,
            int lookbackMinutes
    ) {
        repository.createSession(threadId, title, triggerSource.name(), alertFingerprint, targetService, rawQuery, alertPayload);

        int startSeq = sseHub.nextSeq(threadId);
        Map<String, Object> startPayload = Map.of(
                "title", title,
                "triggerSource", triggerSource.name(),
                "targetService", targetService,
                "lookbackMinutes", lookbackMinutes
        );
        IncidentEvent startEvent = IncidentEvent.nodeTransition(
                threadId, SseEventType.SESSION_STARTED, "Orchestrator", null,
                "排障会话已创建: " + title, 0, 0L, startPayload);
        repository.appendStepTrace(threadId, startSeq, startEvent);
        sseHub.publish(threadId, startSeq, SseEventType.SESSION_STARTED, "Orchestrator", startPayload);

        Thread.ofVirtual().name("incident-" + threadId).start(() -> runGraph(
                new InvestigationCommand(threadId, triggerSource, targetService, rawQuery, alertPayload, lookbackMinutes)
        ));
    }

    private void runGraph(InvestigationCommand command) {
        String threadId = command.threadId();
        long startMs = System.currentTimeMillis();
        try {
            TroubleshootingRunResult result = graphService.execute(command, event -> {
                int seq = sseHub.nextSeq(threadId);
                try {
                    repository.appendStepTrace(threadId, seq, event);
                } catch (Exception dbEx) {
                    log.warn("Failed to persist step trace for {}: {}", threadId, dbEx.getMessage());
                }
                sseHub.publish(threadId, seq, event.eventType(), event.agentName(), event.payload());
            });

            if (result.triageDecision() != null) {
                repository.updateTriageDecision(threadId, result.triageDecision());
            }

            RootCauseReport report = result.rootCauseReport();
            String category = report != null ? report.rootCauseCategory() : "UNKNOWN";
            repository.completeSession(
                    threadId,
                    "COMPLETED",
                    category,
                    report,
                    result.totalSteps(),
                    result.totalTokens(),
                    result.totalLatencyMs()
            );

            int doneSeq = sseHub.nextSeq(threadId);
            Map<String, Object> donePayload = new LinkedHashMap<>();
            donePayload.put("finalStatus", "COMPLETED");
            donePayload.put("rootCauseReport", report);
            donePayload.put("totalSteps", result.totalSteps());
            donePayload.put("totalTokens", result.totalTokens());
            donePayload.put("totalLatencyMs", result.totalLatencyMs());

            IncidentEvent doneEvent = IncidentEvent.nodeTransition(
                    threadId, SseEventType.REPORT_COMPLETED, "FinalizeNode", null,
                    "排障分析完成: " + (report != null ? report.summaryTitle() : "已完成"),
                    0, result.totalLatencyMs(), donePayload);
            repository.appendStepTrace(threadId, doneSeq, doneEvent);
            sseHub.publish(threadId, doneSeq, SseEventType.REPORT_COMPLETED, "FinalizeNode", donePayload);
        } catch (Exception ex) {
            long latencyMs = System.currentTimeMillis() - startMs;
            log.error("Troubleshooting execution failed for threadId={}: {}", threadId, ex.getMessage(), ex);
            repository.failSession(threadId, ex.getMessage(), latencyMs);

            int failSeq = sseHub.nextSeq(threadId);
            Map<String, Object> failPayload = Map.of(
                    "errorCode", ex.getClass().getSimpleName(),
                    "errorMessage", ex.getMessage() == null ? "Unexpected error" : ex.getMessage(),
                    "failedAtNode", "TroubleshootingGraph"
            );
            IncidentEvent failEvent = new IncidentEvent(
                    threadId, SseEventType.SESSION_FAILED, "Orchestrator", 0,
                    "STATE_TRANSITION", null, null, null, null,
                    "排障异常终止: " + ex.getMessage(), false, 0, latencyMs, "FAILED", failPayload, Instant.now());
            try {
                repository.appendStepTrace(threadId, failSeq, failEvent);
            } catch (Exception ignored) {
            }
            sseHub.publish(threadId, failSeq, SseEventType.SESSION_FAILED, "Orchestrator", failPayload);
        }
    }

    private static String generateThreadId() {
        String date = DATE_FMT.format(Instant.now());
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        return "inc_" + date + "_" + suffix;
    }

    private static String summarizeTitle(String query) {
        if (query == null || query.isBlank()) {
            return "线上故障智能排障";
        }
        String singleLine = query.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= 60 ? singleLine : singleLine.substring(0, 60) + "...";
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 12; i++) {
                sb.append(String.format("%02x", bytes[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
