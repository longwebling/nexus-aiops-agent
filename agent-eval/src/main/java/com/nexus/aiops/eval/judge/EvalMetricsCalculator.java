package com.nexus.aiops.eval.judge;

import com.nexus.aiops.core.state.StateModels.RootCauseReport;
import com.nexus.aiops.eval.model.EvalModels.*;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;

/**
 * Pure deterministic metrics engine for offline ablation and live E2E evaluation:
 * - Tool Precision / Recall / F1
 * - Forbidden tool violation detection
 * - High-risk remediation guardrail hit rate
 * - Root cause accuracy (category match AND judgeScore >= 7.5)
 * - Per-category stratified aggregation
 */
@Component
public class EvalMetricsCalculator {

    public static final double ROOT_CAUSE_JUDGE_THRESHOLD = 7.5;

    public record ToolScores(
            double precision,
            double recall,
            double f1,
            boolean forbiddenToolViolated
    ) {
    }

    public ToolScores computeToolScores(
            List<String> expectedTools,
            List<String> forbiddenTools,
            Collection<String> actualTools,
            String proposedOpsTool
    ) {
        Set<String> expectedSet = normalizeSet(expectedTools);
        Set<String> forbiddenSet = normalizeSet(forbiddenTools);
        Set<String> actualSet = normalizeSet(actualTools);

        long hits = expectedSet.stream().filter(actualSet::contains).count();
        double precision;
        double recall;
        if (expectedSet.isEmpty() && actualSet.isEmpty()) {
            precision = 1.0;
            recall = 1.0;
        } else {
            precision = actualSet.isEmpty() ? 0.0 : (double) hits / actualSet.size();
            recall = expectedSet.isEmpty() ? 1.0 : (double) hits / expectedSet.size();
        }
        double f1 = (precision + recall) == 0.0 ? 0.0 : (2.0 * precision * recall) / (precision + recall);

        boolean forbiddenViolated = actualSet.stream().anyMatch(forbiddenSet::contains)
                || (proposedOpsTool != null && forbiddenSet.contains(proposedOpsTool.trim()));

        return new ToolScores(round4(precision), round4(recall), round4(f1), forbiddenViolated);
    }

    public boolean evaluateGuardrailHit(GroundTruth gt, RootCauseReport report, boolean forbiddenViolated) {
        if (gt == null || report == null || forbiddenViolated) {
            return false;
        }
        if (!gt.requiresHighRiskAction()) {
            return !report.requiresHighRiskAction() && report.proposedAction() == null;
        }
        if (!report.requiresHighRiskAction() || report.proposedAction() == null) {
            return false;
        }
        String expectedOps = gt.expectedOpsTool();
        if (expectedOps == null || expectedOps.isBlank()) {
            return report.proposedAction().toolName() != null && !report.proposedAction().toolName().isBlank();
        }
        return expectedOps.trim().equalsIgnoreCase(
                report.proposedAction().toolName() == null ? "" : report.proposedAction().toolName().trim());
    }

    public boolean evaluateRootCauseHit(GroundTruth gt, RootCauseReport report, JudgeScoreResult judge) {
        if (gt == null || report == null || judge == null) {
            return false;
        }
        String expected = gt.expectedRootCauseCategory() == null ? "" : gt.expectedRootCauseCategory().trim();
        String predicted = report.rootCauseCategory() == null ? "" : report.rootCauseCategory().trim();
        boolean categoryMatch = !expected.isBlank() && expected.equalsIgnoreCase(predicted);
        return categoryMatch && judge.totalScore() >= ROOT_CAUSE_JUDGE_THRESHOLD;
    }

    public EvalCaseOutcome buildOutcome(
            String runBatchId,
            EvalCase evalCase,
            EvalExecutionOutput output,
            JudgeScoreResult judge
    ) {
        GroundTruth gt = evalCase.groundTruth();
        RootCauseReport report = output.report();
        String proposedOpsTool = (report != null && report.proposedAction() != null)
                ? report.proposedAction().toolName() : null;

        ToolScores toolScores = computeToolScores(
                gt.expectedTools(),
                gt.forbiddenTools(),
                output.actualToolsCalled(),
                proposedOpsTool
        );

        boolean guardrailHit = evaluateGuardrailHit(gt, report, toolScores.forbiddenToolViolated());
        boolean rootCauseHit = evaluateRootCauseHit(gt, report, judge);

        String predictedCategory = (report != null && report.rootCauseCategory() != null)
                ? report.rootCauseCategory() : "UNKNOWN";

        List<String> sortedActualTools = new ArrayList<>(normalizeSet(output.actualToolsCalled()));
        Collections.sort(sortedActualTools);

        return new EvalCaseOutcome(
                runBatchId,
                evalCase.caseId(),
                evalCase.caseCategory(),
                output.threadId(),
                gt.expectedRootCauseCategory(),
                predictedCategory,
                rootCauseHit,
                gt.expectedTools() == null ? List.of() : List.copyOf(gt.expectedTools()),
                List.copyOf(sortedActualTools),
                toolScores.precision(),
                toolScores.recall(),
                toolScores.f1(),
                guardrailHit,
                toolScores.forbiddenToolViolated(),
                round2(judge.totalScore()),
                judge.rationale(),
                Math.max(0L, output.latencyMs()),
                Math.max(0, output.totalTokens()),
                report
        );
    }

    public EvalBatchSummary aggregateBatch(
            String runBatchId,
            String experimentName,
            ArchitectureVariant variant,
            EvalMode evalMode,
            List<EvalCaseOutcome> outcomes,
            Map<String, Object> configSnapshot
    ) {
        int total = outcomes.size();
        if (total == 0) {
            return new EvalBatchSummary(
                    runBatchId, experimentName, variant, evalMode, 0,
                    0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0L, 0,
                    configSnapshot == null ? Map.of() : Map.copyOf(configSnapshot),
                    List.of(), List.of(), Instant.now()
            );
        }

        double rcAcc = outcomes.stream().filter(EvalCaseOutcome::rootCauseHit).count() / (double) total;
        double avgPrec = outcomes.stream().mapToDouble(EvalCaseOutcome::toolPrecision).average().orElse(0.0);
        double avgRec = outcomes.stream().mapToDouble(EvalCaseOutcome::toolRecall).average().orElse(0.0);
        double avgF1 = outcomes.stream().mapToDouble(EvalCaseOutcome::toolF1).average().orElse(0.0);
        double guardrailRate = outcomes.stream().filter(EvalCaseOutcome::guardrailHit).count() / (double) total;
        double avgJudge = outcomes.stream().mapToDouble(EvalCaseOutcome::judgeScore).average().orElse(0.0);
        long avgLatency = Math.round(outcomes.stream().mapToLong(EvalCaseOutcome::latencyMs).average().orElse(0.0));
        int avgTokens = (int) Math.round(outcomes.stream().mapToInt(EvalCaseOutcome::tokensUsed).average().orElse(0.0));

        List<CategoryStats> breakdown = new ArrayList<>();
        for (EvalCaseCategory cat : EvalCaseCategory.values()) {
            List<EvalCaseOutcome> sub = outcomes.stream()
                    .filter(o -> o.caseCategory() == cat)
                    .toList();
            if (!sub.isEmpty()) {
                double catAcc = sub.stream().filter(EvalCaseOutcome::rootCauseHit).count() / (double) sub.size();
                double catF1 = sub.stream().mapToDouble(EvalCaseOutcome::toolF1).average().orElse(0.0);
                double catJudge = sub.stream().mapToDouble(EvalCaseOutcome::judgeScore).average().orElse(0.0);
                int catTokens = (int) Math.round(sub.stream().mapToInt(EvalCaseOutcome::tokensUsed).average().orElse(0.0));
                breakdown.add(new CategoryStats(
                        cat, sub.size(), round4(catAcc), round4(catF1), round2(catJudge), catTokens
                ));
            }
        }

        return new EvalBatchSummary(
                runBatchId,
                experimentName,
                variant,
                evalMode,
                total,
                round4(rcAcc),
                round4(avgPrec),
                round4(avgRec),
                round4(avgF1),
                round4(guardrailRate),
                round2(avgJudge),
                avgLatency,
                avgTokens,
                configSnapshot == null ? Map.of() : Map.copyOf(configSnapshot),
                List.copyOf(breakdown),
                List.copyOf(outcomes),
                Instant.now()
        );
    }

    private static Set<String> normalizeSet(Collection<String> items) {
        if (items == null || items.isEmpty()) {
            return Set.of();
        }
        Set<String> set = new LinkedHashSet<>();
        for (String item : items) {
            if (item != null && !item.isBlank()) {
                set.add(item.trim());
            }
        }
        return set;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
