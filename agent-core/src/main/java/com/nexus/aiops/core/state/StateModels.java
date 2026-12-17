package com.nexus.aiops.core.state;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Structured domain records stored in NexusGraphState and returned via REST/SSE.
 */
public final class StateModels {

    private StateModels() {
    }

    public enum TriggerSource {
        MANUAL,
        ALERT_WEBHOOK,
        EVAL_RUNNER
    }

    public enum EvidenceSource {
        LOG,
        SQL,
        GIT,
        METRICS
    }

    public record IncidentTimeWindow(
            Instant startTime,
            Instant endTime
    ) {
    }

    public record TriageDecision(
            String severity,
            String targetService,
            List<String> suspectEndpoints,
            List<EvidenceSource> activeAgents,
            String hypothesis
    ) {
    }

    public record DiagnosticEvidence(
            EvidenceSource source,
            String agentName,
            boolean anomalyDetected,
            double confidence,
            Instant firstAnomalyTime,
            String headline,
            List<String> keyFindings,
            String rawSnippetSummary
    ) {
    }

    public record BranchRunStats(
            int stepsExecuted,
            int tokensUsed,
            java.util.Set<String> toolFingerprints
    ) {
    }

    public record TimelineEvent(
            String timestamp,
            String source,
            String description
    ) {
    }

    public record EvidenceBundle(
            String threadId,
            String targetService,
            IncidentTimeWindow timeWindow,
            TriageDecision triageDecision,
            List<DiagnosticEvidence> evidences,
            List<TimelineEvent> alignedTimeline
    ) {
    }

    public record ProposedOpsAction(
            String mcpServer,
            String toolName,
            Map<String, Object> toolArgs,
            String riskLevel,
            String impactSummary
    ) {
    }

    public record RootCauseReport(
            String rootCauseCategory,
            String summaryTitle,
            String rootCauseDetail,
            double overallConfidence,
            String affectedService,
            List<TimelineEvent> alignedTimeline,
            List<String> manualAdviceList,
            boolean requiresHighRiskAction,
            ProposedOpsAction proposedAction
    ) {
    }

    public enum ApprovalDecisionStatus {
        PENDING,
        APPROVED,
        REJECTED,
        EXPIRED
    }

    public enum VerificationVerdict {
        SKIPPED,
        VERIFIED_RECOVERED,
        PARTIALLY_RECOVERED,
        STILL_ABNORMAL
    }

    public record ApprovalTicket(
            Long approvalId,
            String threadId,
            String mcpServer,
            String toolName,
            Map<String, Object> originalParams,
            Map<String, Object> finalParams,
            ApprovalDecisionStatus decision,
            String approver,
            String comment,
            String approvalToken,
            Instant decidedAt
    ) {
    }

    public record OpsExecutionResult(
            boolean success,
            String mcpServer,
            String toolName,
            Map<String, Object> executedParams,
            String summary,
            Map<String, Object> data,
            String errorMessage,
            Instant executedAt
    ) {
    }

    public record VerificationResult(
            VerificationVerdict verdict,
            List<Integer> probeHttpStatuses,
            List<Long> probeLatenciesMs,
            Map<String, Object> beforeMetrics,
            Map<String, Object> afterMetrics,
            int newErrorLogCount,
            String summary,
            Instant verifiedAt
    ) {
    }
}
