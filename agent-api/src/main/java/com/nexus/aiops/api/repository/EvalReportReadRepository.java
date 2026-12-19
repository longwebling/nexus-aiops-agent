package com.nexus.aiops.api.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.*;

/**
 * Read-only JDBC repository for querying automated evaluation batch reports
 * and per-case outcomes from nexus_aiops_db.eval_run_report / eval_case_result.
 */
@Repository
public class EvalReportReadRepository {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public EvalReportReadRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> findReportsPaged(String variant, String evalMode, int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, 100));

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (variant != null && !variant.isBlank()) {
            where.append(" AND architecture_variant = ?");
            params.add(variant.trim());
        }
        if (evalMode != null && !evalMode.isBlank()) {
            where.append(" AND eval_mode = ?");
            params.add(evalMode.trim());
        }

        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM eval_run_report" + where,
                Integer.class,
                params.toArray()
        );

        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add(safePage * safeSize);

        String listSql = """
                SELECT id, run_batch_id, experiment_name, architecture_variant, eval_mode,
                       total_cases, root_cause_accuracy, tool_precision, tool_recall,
                       tool_call_f1, guardrail_hit_rate, avg_judge_score,
                       avg_latency_ms, avg_token_cost, config_snapshot, created_at
                FROM eval_run_report
                """ + where + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?";

        List<Map<String, Object>> items = jdbcTemplate.queryForList(listSql, pageParams.toArray()).stream()
                .map(this::normalizeReportRow)
                .toList();

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("items", items);
        res.put("page", safePage);
        res.put("size", safeSize);
        res.put("total", total == null ? 0 : total);
        return res;
    }

    public Optional<Map<String, Object>> findReportDetail(String runBatchId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT id, run_batch_id, experiment_name, architecture_variant, eval_mode,
                       total_cases, root_cause_accuracy, tool_precision, tool_recall,
                       tool_call_f1, guardrail_hit_rate, avg_judge_score,
                       avg_latency_ms, avg_token_cost, config_snapshot, created_at
                FROM eval_run_report
                WHERE run_batch_id = ?
                """, runBatchId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }

        Map<String, Object> report = normalizeReportRow(rows.get(0));
        List<Map<String, Object>> cases = jdbcTemplate.queryForList("""
                SELECT id, run_batch_id, case_id, case_category, thread_id,
                       expected_root_cause, predicted_root_cause, root_cause_hit,
                       expected_tools, actual_tools, tool_f1, judge_score,
                       judge_rationale, latency_ms, tokens_used, created_at
                FROM eval_case_result
                WHERE run_batch_id = ?
                ORDER BY case_id ASC
                """, runBatchId).stream()
                .map(this::normalizeCaseRow)
                .toList();

        List<Map<String, Object>> categoryBreakdown = jdbcTemplate.queryForList("""
                SELECT case_category,
                       COUNT(*) AS total_cases,
                       ROUND(AVG(root_cause_hit) * 100, 2) AS root_cause_accuracy,
                       ROUND(AVG(tool_f1), 2) AS avg_tool_f1,
                       ROUND(AVG(judge_score), 2) AS avg_judge_score,
                       ROUND(AVG(tokens_used), 0) AS avg_token_cost
                FROM eval_case_result
                WHERE run_batch_id = ?
                GROUP BY case_category
                ORDER BY case_category ASC
                """, runBatchId);

        report.put("categoryBreakdown", categoryBreakdown);
        report.put("caseResults", cases);
        return Optional.of(report);
    }

    private Map<String, Object> normalizeReportRow(Map<String, Object> row) {
        Map<String, Object> copy = new LinkedHashMap<>(row);
        copy.put("config_snapshot", parseJsonOrOriginal(row.get("config_snapshot")));
        return copy;
    }

    private Map<String, Object> normalizeCaseRow(Map<String, Object> row) {
        Map<String, Object> copy = new LinkedHashMap<>(row);
        copy.put("expected_tools", parseJsonOrOriginal(row.get("expected_tools")));
        copy.put("actual_tools", parseJsonOrOriginal(row.get("actual_tools")));
        Object hit = row.get("root_cause_hit");
        if (hit instanceof Number n) {
            copy.put("root_cause_hit", n.intValue() != 0);
        }
        return copy;
    }

    private Object parseJsonOrOriginal(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return objectMapper.readValue(s, Object.class);
            } catch (Exception ignored) {
            }
        }
        return raw;
    }
}
