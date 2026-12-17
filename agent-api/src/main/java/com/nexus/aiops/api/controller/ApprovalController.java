package com.nexus.aiops.api.controller;

import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.nexus.aiops.api.dto.ApiResponse;
import com.nexus.aiops.api.dto.ApprovalRequest;
import com.nexus.aiops.api.repository.ApprovalJdbcRepository;
import com.nexus.aiops.api.repository.IncidentJdbcRepository;
import com.nexus.aiops.api.service.IncidentOrchestrationService;
import com.nexus.aiops.core.checkpoint.ApprovalTokenSigner;
import com.nexus.aiops.core.checkpoint.RedisApprovalLockService;
import com.nexus.aiops.core.checkpoint.RedisCheckpointSaver;
import com.nexus.aiops.core.event.SseEventType;
import com.nexus.aiops.core.graph.TroubleshootingGraphService;
import com.nexus.aiops.core.state.StateModels.ApprovalDecisionStatus;
import com.nexus.aiops.core.state.StateModels.ApprovalTicket;
import com.nexus.aiops.core.state.StateModels.VerificationVerdict;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Human-in-the-loop approval endpoint with Redis SET NX concurrency lock,
 * MySQL conditional CAS update, Redis checkpoint expiry detection, and single-use HMAC token signing.
 */
@RestController
@RequestMapping("/api/v1/incidents")
@CrossOrigin(origins = "*")
public class ApprovalController {

    private final RedisApprovalLockService lockService;
    private final RedisCheckpointSaver checkpointSaver;
    private final ApprovalTokenSigner tokenSigner;
    private final IncidentJdbcRepository incidentRepository;
    private final ApprovalJdbcRepository approvalRepository;
    private final TroubleshootingGraphService graphService;
    private final IncidentOrchestrationService orchestrationService;

    public ApprovalController(
            RedisApprovalLockService lockService,
            RedisCheckpointSaver checkpointSaver,
            ApprovalTokenSigner tokenSigner,
            IncidentJdbcRepository incidentRepository,
            ApprovalJdbcRepository approvalRepository,
            TroubleshootingGraphService graphService,
            IncidentOrchestrationService orchestrationService
    ) {
        this.lockService = lockService;
        this.checkpointSaver = checkpointSaver;
        this.tokenSigner = tokenSigner;
        this.incidentRepository = incidentRepository;
        this.approvalRepository = approvalRepository;
        this.graphService = graphService;
        this.orchestrationService = orchestrationService;
    }

    @PostMapping("/{threadId}/approval")
    public ResponseEntity<ApiResponse<Map<String, Object>>> submitApproval(
            @PathVariable String threadId,
            @Valid @RequestBody ApprovalRequest request
    ) {
        String decision = request.decision() == null ? "" : request.decision().trim().toUpperCase(Locale.ROOT);
        if (!"APPROVED".equals(decision) && !"REJECTED".equals(decision)) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(ApiResponse.fail(400, "decision must be APPROVED or REJECTED"));
        }

        String lockRequestId = lockService.tryAcquire(threadId);
        if (lockRequestId == null) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.fail(409, "Concurrent approval request in progress for threadId: " + threadId));
        }

        try {
            Optional<Map<String, Object>> sessionOpt = incidentRepository.findSessionByThreadId(threadId);
            if (sessionOpt.isEmpty()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ApiResponse.fail(404, "Incident session not found: " + threadId));
            }
            Map<String, Object> session = sessionOpt.get();
            String currentStatus = String.valueOf(session.get("status"));
            if (!"WAITING_APPROVAL".equalsIgnoreCase(currentStatus)) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiResponse.fail(409, "Incident session is not waiting for approval (status=" + currentStatus + ")"));
            }

            Optional<Map<String, Object>> approvalOpt = approvalRepository.findLatestByThreadId(threadId);
            if (approvalOpt.isEmpty()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ApiResponse.fail(404, "Approval record not found for threadId: " + threadId));
            }
            Map<String, Object> approvalRecord = approvalOpt.get();
            long approvalId = ((Number) approvalRecord.get("id")).longValue();
            if (request.approvalId() != null && !Objects.equals(request.approvalId(), approvalId)) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiResponse.fail(409, "Mismatched approvalId: expected " + approvalId));
            }

            String currentDecision = String.valueOf(approvalRecord.get("decision"));
            if (!"PENDING".equalsIgnoreCase(currentDecision)) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiResponse.fail(409, "Approval already decided: " + currentDecision));
            }

            long preLatencyMs = toLong(session.get("total_latency_ms"));
            int totalTokens = toInt(session.get("total_tokens"));
            int totalSteps = toInt(session.get("total_steps"));
            Object preliminaryReport = session.get("root_cause_report");
            String mcpServer = String.valueOf(approvalRecord.getOrDefault("mcp_server", "mcp-ops-server"));
            String toolName = String.valueOf(approvalRecord.get("action_type"));
            Map<String, Object> originalParams = asStringMap(approvalRecord.get("original_params"));

            if ("REJECTED".equals(decision)) {
                int updated = approvalRepository.markDecisionIfPending(
                        approvalId, "REJECTED", request.approver(), request.comment(), null);
                if (updated == 0) {
                    return ResponseEntity.status(HttpStatus.CONFLICT)
                            .body(ApiResponse.fail(409, "Approval record was already updated concurrently"));
                }

                Map<String, Object> skippedVerification = Map.of(
                        "verdict", VerificationVerdict.SKIPPED.name(),
                        "summary", "人工审批拒绝执行高危操作，复检已跳过"
                );
                incidentRepository.completeWithVerification(
                        threadId, "COMPLETED", VerificationVerdict.SKIPPED.name(),
                        skippedVerification, totalTokens, preLatencyMs);

                ApprovalTicket rejectedTicket = new ApprovalTicket(
                        approvalId, threadId, mcpServer, toolName, originalParams, null,
                        ApprovalDecisionStatus.REJECTED, request.approver(), request.comment(), null, Instant.now());
                try {
                    graphService.resumeAfterApproval(threadId, rejectedTicket, e -> {});
                } catch (Exception ignored) {
                    checkpointSaver.clear(RunnableConfig.builder().threadId(threadId).build());
                }

                Map<String, Object> decidedPayload = new LinkedHashMap<>();
                decidedPayload.put("approvalId", approvalId);
                decidedPayload.put("decision", "REJECTED");
                decidedPayload.put("approver", request.approver());
                decidedPayload.put("finalParams", null);
                decidedPayload.put("comment", request.comment());
                orchestrationService.emitAndRecord(
                        threadId, SseEventType.APPROVAL_DECIDED, "ApprovalController", "APPROVAL_DECIDED",
                        mcpServer, toolName, null,
                        "人工审批拒绝: " + toolName + " (" + request.approver() + ")",
                        0L, "REJECTED", decidedPayload);

                Map<String, Object> donePayload = new LinkedHashMap<>();
                donePayload.put("finalStatus", "COMPLETED");
                donePayload.put("rootCauseReport", preliminaryReport);
                donePayload.put("verificationResult", skippedVerification);
                donePayload.put("totalSteps", totalSteps);
                donePayload.put("totalTokens", totalTokens);
                donePayload.put("totalLatencyMs", preLatencyMs);
                orchestrationService.emitAndRecord(
                        threadId, SseEventType.REPORT_COMPLETED, "FinalizeNode", "REPORT_COMPLETED",
                        null, null, null,
                        "排障会话已归档（人工审批拒绝高危动作）",
                        preLatencyMs, "SUCCESS", donePayload);

                return ResponseEntity.ok(ApiResponse.ok(Map.of(
                        "threadId", threadId,
                        "previousStatus", "WAITING_APPROVAL",
                        "currentStatus", "COMPLETED",
                        "resumedFromCheckpoint", false
                )));
            }

            // Branch: APPROVED
            boolean checkpointPresent = checkpointSaver.get(
                    RunnableConfig.builder().threadId(threadId).build()).isPresent();
            if (!checkpointPresent) {
                approvalRepository.markExpiredIfPending(approvalId);
                incidentRepository.failSession(threadId, "Approval checkpoint expired in Redis", preLatencyMs);

                Map<String, Object> failPayload = Map.of(
                        "errorCode", "CHECKPOINT_EXPIRED",
                        "errorMessage", "Approval checkpoint expired in Redis",
                        "failedAtNode", "ApprovalController"
                );
                orchestrationService.emitAndRecord(
                        threadId, SseEventType.SESSION_FAILED, "Orchestrator", "SESSION_FAILED",
                        mcpServer, toolName, null,
                        "审批恢复失败: Redis Checkpoint 已过期",
                        preLatencyMs, "FAILED", failPayload);

                return ResponseEntity.status(HttpStatus.GONE)
                        .body(ApiResponse.fail(410, "Approval checkpoint expired"));
            }

            Map<String, Object> chosenParams = (request.modifiedParams() == null || request.modifiedParams().isEmpty())
                    ? originalParams
                    : request.modifiedParams();
            Map<String, Object> finalParams = tokenSigner.normalizeBusinessParams(toolName, chosenParams);
            String approvalToken = tokenSigner.signToken(threadId, toolName, finalParams, Duration.ofSeconds(60));

            int updated = approvalRepository.markDecisionIfPending(
                    approvalId, "APPROVED", request.approver(), request.comment(), finalParams);
            if (updated == 0) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiResponse.fail(409, "Approval record was already updated concurrently"));
            }

            incidentRepository.updateSessionStatus(threadId, "EXECUTING_OPS");

            Map<String, Object> decidedPayload = new LinkedHashMap<>();
            decidedPayload.put("approvalId", approvalId);
            decidedPayload.put("decision", "APPROVED");
            decidedPayload.put("approver", request.approver());
            decidedPayload.put("finalParams", finalParams);
            decidedPayload.put("comment", request.comment());
            orchestrationService.emitAndRecord(
                    threadId, SseEventType.APPROVAL_DECIDED, "ApprovalController", "APPROVAL_DECIDED",
                    mcpServer, toolName, finalParams,
                    "人工审批通过: " + toolName + " (" + request.approver() + ")",
                    0L, "APPROVED", decidedPayload);

            ApprovalTicket approvedTicket = new ApprovalTicket(
                    approvalId,
                    threadId,
                    mcpServer,
                    toolName,
                    originalParams,
                    finalParams,
                    ApprovalDecisionStatus.APPROVED,
                    request.approver(),
                    request.comment(),
                    approvalToken,
                    Instant.now()
            );
            orchestrationService.resumeAfterApprovalAsync(threadId, approvedTicket, preliminaryReport, preLatencyMs);

            return ResponseEntity.ok(ApiResponse.ok(Map.of(
                    "threadId", threadId,
                    "previousStatus", "WAITING_APPROVAL",
                    "currentStatus", "EXECUTING_OPS",
                    "resumedFromCheckpoint", true
            )));
        } finally {
            lockService.release(threadId, lockRequestId);
        }
    }

    private static Map<String, Object> asStringMap(Object raw) {
        if (raw instanceof Map<?, ?> m) {
            Map<String, Object> copy = new LinkedHashMap<>();
            m.forEach((k, v) -> {
                if (k != null) {
                    copy.put(String.valueOf(k), v);
                }
            });
            return copy;
        }
        return Map.of();
    }

    private static long toLong(Object val) {
        return val instanceof Number n ? n.longValue() : 0L;
    }

    private static int toInt(Object val) {
        return val instanceof Number n ? n.intValue() : 0;
    }
}
