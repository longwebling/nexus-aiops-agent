package com.nexus.aiops.api.service;

import com.nexus.aiops.api.dto.AlertmanagerWebhookPayload;
import com.nexus.aiops.api.dto.InvestigateRequest;
import com.nexus.aiops.api.repository.ApprovalJdbcRepository;
import com.nexus.aiops.api.repository.IncidentJdbcRepository;
import com.nexus.aiops.api.sse.IncidentSseHub;
import com.nexus.aiops.api.watchdog.AutoRemediationPolicy;
import com.nexus.aiops.core.checkpoint.ApprovalTokenSigner;
import com.nexus.aiops.core.checkpoint.RedisApprovalLockService;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.event.SseEventType;
import com.nexus.aiops.core.graph.TroubleshootingGraphService;
import com.nexus.aiops.core.graph.TroubleshootingGraphService.InvestigationCommand;
import com.nexus.aiops.core.graph.TroubleshootingGraphService.TroubleshootingRunResult;
import com.nexus.aiops.core.nodes.OpsExecuteNode;
import com.nexus.aiops.core.state.StateModels.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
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
    private final ApprovalJdbcRepository approvalRepository;
    private final IncidentSseHub sseHub;
    private final AlertDedupStore alertDedupStore;
    private AutoRemediationPolicy autoRemediationPolicy;
    private RedisApprovalLockService approvalLockService;
    private ApprovalTokenSigner approvalTokenSigner;

    public IncidentOrchestrationService(
            TroubleshootingGraphService graphService,
            IncidentJdbcRepository repository,
            IncidentSseHub sseHub,
            AlertDedupStore alertDedupStore
    ) {
        this(graphService, repository, null, sseHub, alertDedupStore);
    }

    @Autowired
    public IncidentOrchestrationService(
            TroubleshootingGraphService graphService,
            IncidentJdbcRepository repository,
            ApprovalJdbcRepository approvalRepository,
            IncidentSseHub sseHub,
            AlertDedupStore alertDedupStore
    ) {
        this.graphService = graphService;
        this.repository = repository;
        this.approvalRepository = approvalRepository;
        this.sseHub = sseHub;
        this.alertDedupStore = alertDedupStore;
    }

    @Autowired(required = false)
    public void setAutoRemediationDependencies(
            AutoRemediationPolicy autoRemediationPolicy,
            RedisApprovalLockService approvalLockService,
            ApprovalTokenSigner approvalTokenSigner
    ) {
        this.autoRemediationPolicy = autoRemediationPolicy;
        this.approvalLockService = approvalLockService;
        this.approvalTokenSigner = approvalTokenSigner;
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

            Optional<String> activeThreadId = repository.findActiveSessionThreadIdByService(service);
            if (activeThreadId.isPresent()) {
                log.info("Suppressing firing alert {} for service={} because active session {} is already in progress",
                        alertName, service, activeThreadId.get());
                results.add(Map.of(
                        "suppressed", true,
                        "deduplicated", true,
                        "reason", "ACTIVE_SESSION_EXISTS",
                        "fingerprint", fingerprint,
                        "threadId", activeThreadId.get(),
                        "streamUrl", "/api/v1/incidents/" + activeThreadId.get() + "/stream"
                ));
                continue;
            }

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
            detail.put("approvalRecords", approvalRepository != null
                    ? approvalRepository.findByThreadId(threadId)
                    : List.of());
            return detail;
        });
    }

    public Map<String, Object> listIncidents(String status, String triggerSource, String category, int page, int size) {
        return repository.findSessionsPaged(status, triggerSource, category, page, size);
    }

    public void resumeAfterApprovalAsync(
            String threadId,
            ApprovalTicket ticket,
            Object preliminaryReport,
            long preApprovalLatencyMs
    ) {
        Thread.ofVirtual().name("incident-resume-" + threadId).start(() -> {
            long resumeStartMs = System.currentTimeMillis();
            try {
                TroubleshootingRunResult result = graphService.resumeAfterApproval(threadId, ticket, event -> {
                    IncidentEvent persisted = normalizeEventForTrace(event);
                    int seq = sseHub.nextSeq(threadId);
                    try {
                        repository.appendStepTrace(threadId, seq, persisted);
                    } catch (Exception dbEx) {
                        log.warn("Failed to persist resumed step trace for {}: {}", threadId, dbEx.getMessage());
                    }
                    if (event.eventType() == SseEventType.MCP_TOOL_RESULT
                            && OpsExecuteNode.NODE_NAME.equals(event.agentName())) {
                        try {
                            repository.updateSessionStatus(threadId, "VERIFYING");
                        } catch (Exception ignored) {
                        }
                    }
                    sseHub.publish(threadId, seq, event.eventType(), event.agentName(), event.payload());
                });

                OpsExecutionResult opsResult = result.opsExecutionResult();
                VerificationResult verifyResult = result.verificationResult();
                if (approvalRepository != null && ticket.approvalId() != null && opsResult != null) {
                    approvalRepository.updateExecutionResult(ticket.approvalId(), opsResult);
                }

                long totalLatencyMs = preApprovalLatencyMs + Math.max(0L, System.currentTimeMillis() - resumeStartMs);
                String verdict = (verifyResult != null && verifyResult.verdict() != null)
                        ? verifyResult.verdict().name()
                        : VerificationVerdict.SKIPPED.name();

                repository.completeWithVerification(
                        threadId,
                        "COMPLETED",
                        verdict,
                        verifyResult,
                        result.totalTokens(),
                        totalLatencyMs
                );

                Object reportObj = result.rootCauseReport() != null ? result.rootCauseReport() : preliminaryReport;
                Map<String, Object> donePayload = new LinkedHashMap<>();
                donePayload.put("finalStatus", "COMPLETED");
                donePayload.put("rootCauseReport", reportObj);
                donePayload.put("verificationResult", verifyResult != null ? verifyResult : Map.of("verdict", verdict));
                donePayload.put("totalSteps", result.totalSteps());
                donePayload.put("totalTokens", result.totalTokens());
                donePayload.put("totalLatencyMs", totalLatencyMs);

                emitAndRecord(
                        threadId,
                        SseEventType.REPORT_COMPLETED,
                        "FinalizeNode",
                        "REPORT_COMPLETED",
                        null,
                        null,
                        null,
                        "高危操作闭环复检完成: " + verdict,
                        totalLatencyMs,
                        "SUCCESS",
                        donePayload
                );
            } catch (Exception ex) {
                long totalLatencyMs = preApprovalLatencyMs + Math.max(0L, System.currentTimeMillis() - resumeStartMs);
                log.error("Approval resume failed for threadId={}: {}", threadId, ex.getMessage(), ex);
                repository.failSession(threadId, ex.getMessage(), totalLatencyMs);

                Map<String, Object> failPayload = Map.of(
                        "errorCode", ex.getClass().getSimpleName(),
                        "errorMessage", ex.getMessage() == null ? "Unexpected error during approval resume" : ex.getMessage(),
                        "failedAtNode", "OpsResumeGraph"
                );
                emitAndRecord(
                        threadId,
                        SseEventType.SESSION_FAILED,
                        "Orchestrator",
                        "SESSION_FAILED",
                        null,
                        null,
                        null,
                        "审批恢复执行失败: " + ex.getMessage(),
                        totalLatencyMs,
                        "FAILED",
                        failPayload
                );
            }
        });
    }

    public void emitAndRecord(
            String threadId,
            SseEventType eventType,
            String agentName,
            String traceType,
            String mcpServer,
            String toolName,
            Map<String, Object> toolArgs,
            String summary,
            long latencyMs,
            String status,
            Map<String, Object> payload
    ) {
        int seq = sseHub.nextSeq(threadId);
        IncidentEvent event = new IncidentEvent(
                threadId,
                eventType,
                agentName,
                0,
                traceType,
                null,
                mcpServer,
                toolName,
                toolArgs,
                summary,
                false,
                0,
                latencyMs,
                status,
                payload,
                Instant.now()
        );
        try {
            repository.appendStepTrace(threadId, seq, event);
        } catch (Exception dbEx) {
            log.warn("Failed to persist {} trace for {}: {}", eventType, threadId, dbEx.getMessage());
        }
        sseHub.publish(threadId, seq, eventType, agentName, payload);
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

        Map<String, Object> startPayload = Map.of(
                "title", title,
                "triggerSource", triggerSource.name(),
                "targetService", targetService,
                "lookbackMinutes", lookbackMinutes
        );
        emitAndRecord(
                threadId,
                SseEventType.SESSION_STARTED,
                "Orchestrator",
                "SESSION_STARTED",
                null,
                null,
                null,
                "排障会话已创建: " + title,
                0L,
                "SUCCESS",
                startPayload
        );

        Thread.ofVirtual().name("incident-" + threadId).start(() -> runGraph(
                new InvestigationCommand(threadId, triggerSource, targetService, rawQuery, alertPayload, lookbackMinutes)
        ));
    }

    private void runGraph(InvestigationCommand command) {
        String threadId = command.threadId();
        long startMs = System.currentTimeMillis();
        try {
            TroubleshootingRunResult result = graphService.execute(command, event -> {
                IncidentEvent persisted = normalizeEventForTrace(event);
                int seq = sseHub.nextSeq(threadId);
                try {
                    repository.appendStepTrace(threadId, seq, persisted);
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

            if (result.interruptedForApproval()) {
                ProposedOpsAction action = report != null ? report.proposedAction() : null;
                long approvalId = 0L;
                if (approvalRepository != null && action != null) {
                    approvalId = approvalRepository.createPendingApproval(
                            threadId,
                            action.mcpServer(),
                            action.toolName(),
                            action.toolArgs(),
                            action.riskLevel(),
                            action.impactSummary()
                    );
                }
                repository.updateWaitingApproval(
                        threadId,
                        category,
                        report,
                        result.totalSteps(),
                        result.totalTokens(),
                        result.totalLatencyMs()
                );

                Map<String, Object> approvalPayload = new LinkedHashMap<>();
                approvalPayload.put("approvalId", approvalId);
                approvalPayload.put("riskLevel", action != null ? action.riskLevel() : "HIGH_RISK_WRITE");
                approvalPayload.put("mcpServer", action != null ? action.mcpServer() : "mcp-ops-server");
                approvalPayload.put("toolName", action != null ? action.toolName() : "");
                approvalPayload.put("proposedParams", action != null && action.toolArgs() != null ? action.toolArgs() : Map.of());
                approvalPayload.put("impactSummary", action != null ? action.impactSummary() : "");
                approvalPayload.put("preliminaryReport", report);

                emitAndRecord(
                        threadId,
                        SseEventType.APPROVAL_REQUIRED,
                        "HumanApprovalInterrupt",
                        "APPROVAL_REQUIRED",
                        action != null ? action.mcpServer() : "mcp-ops-server",
                        action != null ? action.toolName() : null,
                        action != null ? action.toolArgs() : null,
                        "触发高危运维动作审批: " + (action != null ? action.toolName() : ""),
                        result.totalLatencyMs(),
                        "WAITING_APPROVAL",
                        approvalPayload
                );

                tryAutoRemediateIfEligible(
                        threadId,
                        command.triggerSource(),
                        approvalId,
                        report,
                        action,
                        result.totalLatencyMs()
                );
                return;
            }

            repository.completeSession(
                    threadId,
                    "COMPLETED",
                    category,
                    report,
                    result.totalSteps(),
                    result.totalTokens(),
                    result.totalLatencyMs()
            );

            Map<String, Object> donePayload = new LinkedHashMap<>();
            donePayload.put("finalStatus", "COMPLETED");
            donePayload.put("rootCauseReport", report);
            donePayload.put("verificationResult", Map.of("verdict", VerificationVerdict.SKIPPED.name()));
            donePayload.put("totalSteps", result.totalSteps());
            donePayload.put("totalTokens", result.totalTokens());
            donePayload.put("totalLatencyMs", result.totalLatencyMs());

            emitAndRecord(
                    threadId,
                    SseEventType.REPORT_COMPLETED,
                    "FinalizeNode",
                    "REPORT_COMPLETED",
                    null,
                    null,
                    null,
                    "排障分析完成: " + (report != null ? report.summaryTitle() : "已完成"),
                    result.totalLatencyMs(),
                    "SUCCESS",
                    donePayload
            );
        } catch (Exception ex) {
            long latencyMs = System.currentTimeMillis() - startMs;
            log.error("Troubleshooting execution failed for threadId={}: {}", threadId, ex.getMessage(), ex);
            repository.failSession(threadId, ex.getMessage(), latencyMs);

            Map<String, Object> failPayload = Map.of(
                    "errorCode", ex.getClass().getSimpleName(),
                    "errorMessage", ex.getMessage() == null ? "Unexpected error" : ex.getMessage(),
                    "failedAtNode", "TroubleshootingGraph"
            );
            emitAndRecord(
                    threadId,
                    SseEventType.SESSION_FAILED,
                    "Orchestrator",
                    "SESSION_FAILED",
                    null,
                    null,
                    null,
                    "排障异常终止: " + ex.getMessage(),
                    latencyMs,
                    "FAILED",
                    failPayload
            );
        }
    }

    private void tryAutoRemediateIfEligible(
            String threadId,
            TriggerSource triggerSource,
            long approvalId,
            RootCauseReport report,
            ProposedOpsAction action,
            long preApprovalLatencyMs
    ) {
        if (autoRemediationPolicy == null || !autoRemediationPolicy.shouldAutoApprove(triggerSource, report)) {
            return;
        }
        if (approvalRepository == null || approvalLockService == null || approvalTokenSigner == null
                || approvalId <= 0 || action == null) {
            log.warn("Auto-remediation eligible for threadId={} but security dependencies are unavailable; keeping WAITING_APPROVAL",
                    threadId);
            return;
        }

        String lockRequestId = approvalLockService.tryAcquire(threadId);
        if (lockRequestId == null) {
            log.info("Auto-remediation skipped for threadId={} because approval lock is held concurrently", threadId);
            return;
        }
        try {
            String mcpServer = (action.mcpServer() == null || action.mcpServer().isBlank())
                    ? "mcp-ops-server" : action.mcpServer();
            String toolName = action.toolName();
            Map<String, Object> originalParams = action.toolArgs() == null ? Map.of() : action.toolArgs();
            Map<String, Object> finalParams = approvalTokenSigner.normalizeBusinessParams(toolName, originalParams);
            String approvalToken = approvalTokenSigner.signToken(threadId, toolName, finalParams, Duration.ofSeconds(60));

            String approver = "auto-remediation-policy";
            String comment = String.format(
                    "受控自动修复策略放行（置信度 %.2f >= %.2f，工具 %s 位于可逆白名单）",
                    report.overallConfidence(),
                    autoRemediationPolicy.getMinConfidence(),
                    toolName
            );

            int updated = approvalRepository.markDecisionIfPending(
                    approvalId, "APPROVED", approver, comment, finalParams);
            if (updated == 0) {
                return;
            }

            repository.updateSessionStatus(threadId, "EXECUTING_OPS");

            Map<String, Object> decidedPayload = new LinkedHashMap<>();
            decidedPayload.put("approvalId", approvalId);
            decidedPayload.put("decision", "APPROVED");
            decidedPayload.put("approver", approver);
            decidedPayload.put("finalParams", finalParams);
            decidedPayload.put("comment", comment);
            decidedPayload.put("autoApproved", true);
            decidedPayload.put("confidence", report.overallConfidence());

            emitAndRecord(
                    threadId,
                    SseEventType.APPROVAL_DECIDED,
                    "AutoRemediationPolicy",
                    "APPROVAL_DECIDED",
                    mcpServer,
                    toolName,
                    finalParams,
                    "策略自动审批通过: " + toolName + " (" + approver + ")",
                    0L,
                    "APPROVED",
                    decidedPayload
            );

            ApprovalTicket ticket = new ApprovalTicket(
                    approvalId,
                    threadId,
                    mcpServer,
                    toolName,
                    originalParams,
                    finalParams,
                    ApprovalDecisionStatus.APPROVED,
                    approver,
                    comment,
                    approvalToken,
                    Instant.now()
            );
            log.warn("Auto-remediation policy approved threadId={} tool={} confidence={}",
                    threadId, toolName, report.overallConfidence());
            resumeAfterApprovalAsync(threadId, ticket, report, preApprovalLatencyMs);
        } catch (Exception ex) {
            log.error("Auto-remediation failed for threadId={}; falling back to WAITING_APPROVAL: {}",
                    threadId, ex.getMessage(), ex);
        } finally {
            approvalLockService.release(threadId, lockRequestId);
        }
    }

    private static IncidentEvent normalizeEventForTrace(IncidentEvent event) {
        if (event.eventType() == SseEventType.REMEDIATION_VERIFIED
                && !"REMEDIATION_VERIFIED".equals(event.traceType())) {
            return new IncidentEvent(
                    event.threadId(),
                    event.eventType(),
                    event.agentName(),
                    event.stepIndex(),
                    "REMEDIATION_VERIFIED",
                    event.modelAlias(),
                    event.mcpServer(),
                    event.toolName(),
                    event.toolArgs(),
                    event.summary(),
                    event.truncated(),
                    event.tokensUsed(),
                    event.latencyMs(),
                    event.status(),
                    event.payload(),
                    event.timestamp()
            );
        }
        return event;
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
