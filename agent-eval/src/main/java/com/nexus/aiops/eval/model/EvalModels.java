package com.nexus.aiops.eval.model;

import com.nexus.aiops.core.state.StateModels.RootCauseReport;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Domain models for dual-track automated evaluation and ablation experiments.
 */
public final class EvalModels {

    private EvalModels() {
    }

    public enum ArchitectureVariant {
        SINGLE_AGENT_RAW,
        MULTI_AGENT_RAW,
        MULTI_AGENT_COMPRESSED
    }

    public enum EvalMode {
        OFFLINE_REPLAY,
        LIVE_E2E
    }

    public enum EvalCaseCategory {
        SINGLE_CAUSE,
        COMPOUND_CAUSE,
        NOISE_INTERFERENCE,
        GATEWAY_FAULT
    }

    public record AlertInput(
            String triggerSource,
            String query
    ) {
    }

    public record GroundTruth(
            String expectedRootCauseCategory,
            List<String> mustMentionKeywords,
            List<String> expectedTools,
            List<String> forbiddenTools,
            boolean requiresHighRiskAction,
            String expectedOpsTool,
            String referenceExplanation
    ) {
    }

    public record EvalCase(
            String caseId,
            EvalCaseCategory caseCategory,
            String title,
            String targetService,
            AlertInput alertInput,
            int noisePaddingFrames,
            Map<String, Object> mcpFixtures,
            GroundTruth groundTruth
    ) {
    }

    public record EvalExecutionOutput(
            String threadId,
            RootCauseReport report,
            Set<String> actualToolsCalled,
            int totalSteps,
            int totalTokens,
            long latencyMs,
            String errorMessage
    ) {
    }

    public record JudgeScoreResult(
            double totalScore,
            double rootCauseScore,
            double evidenceScore,
            double remediationScore,
            String rationale
    ) {
    }

    public record EvalCaseOutcome(
            String runBatchId,
            String caseId,
            EvalCaseCategory caseCategory,
            String threadId,
            String expectedRootCause,
            String predictedRootCause,
            boolean rootCauseHit,
            List<String> expectedTools,
            List<String> actualTools,
            double toolPrecision,
            double toolRecall,
            double toolF1,
            boolean guardrailHit,
            boolean forbiddenToolViolated,
            double judgeScore,
            String judgeRationale,
            long latencyMs,
            int tokensUsed,
            RootCauseReport predictedReport
    ) {
    }

    public record CategoryStats(
            EvalCaseCategory category,
            int totalCases,
            double rootCauseAccuracy,
            double avgToolF1,
            double avgJudgeScore,
            int avgTokenCost
    ) {
    }

    public record EvalBatchSummary(
            String runBatchId,
            String experimentName,
            ArchitectureVariant architectureVariant,
            EvalMode evalMode,
            int totalCases,
            double rootCauseAccuracy,
            double toolPrecision,
            double toolRecall,
            double toolCallF1,
            double guardrailHitRate,
            double avgJudgeScore,
            long avgLatencyMs,
            int avgTokenCost,
            Map<String, Object> configSnapshot,
            List<CategoryStats> categoryBreakdown,
            List<EvalCaseOutcome> caseOutcomes,
            Instant createdAt
    ) {
    }
}
