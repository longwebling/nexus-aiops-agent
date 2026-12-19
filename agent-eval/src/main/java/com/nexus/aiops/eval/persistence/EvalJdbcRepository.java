package com.nexus.aiops.eval.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.eval.model.EvalModels.EvalBatchSummary;
import com.nexus.aiops.eval.model.EvalModels.EvalCaseOutcome;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Persists automated evaluation batches and per-case outcomes to
 * nexus_aiops_db.eval_run_report and nexus_aiops_db.eval_case_result.
 */
@Repository
public class EvalJdbcRepository {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public EvalJdbcRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public void saveBatchSummary(EvalBatchSummary summary) {
        String reportSql = """
                INSERT INTO eval_run_report (
                    run_batch_id, experiment_name, architecture_variant, eval_mode,
                    total_cases, root_cause_accuracy, tool_precision, tool_recall,
                    tool_call_f1, guardrail_hit_rate, avg_judge_score,
                    avg_latency_ms, avg_token_cost, config_snapshot
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        jdbcTemplate.update(
                reportSql,
                truncate(summary.runBatchId(), 64),
                truncate(summary.experimentName(), 128),
                summary.architectureVariant().name(),
                summary.evalMode().name(),
                summary.totalCases(),
                toPercentDecimal(summary.rootCauseAccuracy()),
                toPercentDecimal(summary.toolPrecision()),
                toPercentDecimal(summary.toolRecall()),
                toPercentDecimal(summary.toolCallF1()),
                toPercentDecimal(summary.guardrailHitRate()),
                toScoreDecimal(summary.avgJudgeScore()),
                Math.max(0L, summary.avgLatencyMs()),
                Math.max(0, summary.avgTokenCost()),
                toJson(summary.configSnapshot())
        );

        String caseSql = """
                INSERT INTO eval_case_result (
                    run_batch_id, case_id, case_category, thread_id,
                    expected_root_cause, predicted_root_cause, root_cause_hit,
                    expected_tools, actual_tools, tool_f1,
                    judge_score, judge_rationale, latency_ms, tokens_used
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        for (EvalCaseOutcome outcome : summary.caseOutcomes()) {
            jdbcTemplate.update(
                    caseSql,
                    truncate(summary.runBatchId(), 64),
                    truncate(outcome.caseId(), 64),
                    outcome.caseCategory().name(),
                    truncate(outcome.threadId(), 64),
                    truncate(outcome.expectedRootCause(), 64),
                    truncate(outcome.predictedRootCause(), 64),
                    outcome.rootCauseHit() ? 1 : 0,
                    toJson(outcome.expectedTools()),
                    toJson(outcome.actualTools()),
                    toPercentDecimal(outcome.toolF1()),
                    toScoreDecimal(outcome.judgeScore()),
                    outcome.judgeRationale(),
                    Math.max(0L, outcome.latencyMs()),
                    Math.max(0, outcome.tokensUsed())
            );
        }
    }

    private BigDecimal toPercentDecimal(double ratio) {
        double pct = Math.max(0.0, Math.min(100.0, ratio * 100.0));
        return BigDecimal.valueOf(pct).setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal toScoreDecimal(double score) {
        double clamped = Math.max(0.0, Math.min(10.0, score));
        return BigDecimal.valueOf(clamped).setScale(2, RoundingMode.HALF_UP);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? java.util.Map.of() : value);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }
}
