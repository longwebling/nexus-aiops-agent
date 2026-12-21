package com.nexus.aiops.api.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.event.IncidentEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.*;

/**
 * MySQL JDBC repository for nexus_aiops_db.incident_session and agent_step_trace.
 */
@Repository
public class IncidentJdbcRepository {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public IncidentJdbcRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public void createSession(
            String threadId,
            String title,
            String triggerSource,
            String alertFingerprint,
            String targetService,
            String rawQuery,
            Map<String, Object> alertPayload
    ) {
        String sql = """
                INSERT INTO incident_session
                  (thread_id, title, trigger_source, alert_fingerprint, target_service, raw_query, alert_payload, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'RUNNING')
                """;
        jdbcTemplate.update(sql,
                threadId,
                truncate(title, 250),
                triggerSource,
                alertFingerprint,
                targetService,
                rawQuery,
                toJsonOrNull(alertPayload));
    }

    public void updateTriageDecision(String threadId, Object triageDecision) {
        jdbcTemplate.update(
                "UPDATE incident_session SET triage_decision = ? WHERE thread_id = ?",
                toJsonOrNull(triageDecision), threadId);
    }

    public void completeSession(
            String threadId,
            String status,
            String rootCauseCategory,
            Object rootCauseReport,
            int totalSteps,
            int totalTokens,
            long totalLatencyMs
    ) {
        String sql = """
                UPDATE incident_session
                SET status = ?,
                    root_cause_category = ?,
                    root_cause_report = ?,
                    total_steps = ?,
                    total_tokens = ?,
                    total_latency_ms = ?
                WHERE thread_id = ?
                """;
        jdbcTemplate.update(sql,
                status,
                rootCauseCategory,
                toJsonOrNull(rootCauseReport),
                totalSteps,
                totalTokens,
                totalLatencyMs,
                threadId);
    }

    public void failSession(String threadId, String errorMessage, long totalLatencyMs) {
        jdbcTemplate.update(
                "UPDATE incident_session SET status = 'FAILED', error_message = ?, total_latency_ms = ? WHERE thread_id = ?",
                truncate(errorMessage, 1000), totalLatencyMs, threadId);
    }

    public int findMaxEventSeq(String threadId) {
        Integer max = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(event_seq), 0) FROM agent_step_trace WHERE thread_id = ?",
                Integer.class, threadId);
        return max == null ? 0 : max;
    }

    public Optional<String> findActiveSessionThreadIdByService(String targetService) {
        if (targetService == null || targetService.isBlank()) {
            return Optional.empty();
        }
        List<String> rows = jdbcTemplate.queryForList(
                """
                SELECT thread_id
                FROM incident_session
                WHERE target_service = ?
                  AND status IN ('RUNNING', 'WAITING_APPROVAL', 'EXECUTING_OPS', 'VERIFYING')
                ORDER BY created_at DESC
                LIMIT 1
                """,
                String.class,
                targetService
        );
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0));
    }

    public void updateSessionStatus(String threadId, String status) {
        jdbcTemplate.update(
                "UPDATE incident_session SET status = ? WHERE thread_id = ?",
                status, threadId);
    }

    public void updateWaitingApproval(
            String threadId,
            String rootCauseCategory,
            Object rootCauseReport,
            int totalSteps,
            int totalTokens,
            long totalLatencyMs
    ) {
        String sql = """
                UPDATE incident_session
                SET status = 'WAITING_APPROVAL',
                    root_cause_category = ?,
                    root_cause_report = ?,
                    total_steps = ?,
                    total_tokens = ?,
                    total_latency_ms = ?
                WHERE thread_id = ?
                """;
        jdbcTemplate.update(sql,
                rootCauseCategory,
                toJsonOrNull(rootCauseReport),
                totalSteps,
                totalTokens,
                totalLatencyMs,
                threadId);
    }

    public void completeWithVerification(
            String threadId,
            String status,
            String verificationVerdict,
            Object verificationDetail,
            int totalTokens,
            long totalLatencyMs
    ) {
        String sql = """
                UPDATE incident_session
                SET status = ?,
                    verification_verdict = ?,
                    verification_detail = ?,
                    total_tokens = ?,
                    total_latency_ms = ?
                WHERE thread_id = ?
                """;
        jdbcTemplate.update(sql,
                status,
                verificationVerdict,
                toJsonOrNull(verificationDetail),
                totalTokens,
                totalLatencyMs,
                threadId);
    }

    public void appendStepTrace(String threadId, int eventSeq, IncidentEvent event) {
        String sql = """
                INSERT INTO agent_step_trace
                  (thread_id, event_seq, agent_name, step_index, trace_type, model_alias,
                   mcp_server, tool_name, tool_args, tool_result_summary, truncated,
                   tokens_used, latency_ms, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        jdbcTemplate.update(sql,
                threadId,
                eventSeq,
                event.agentName(),
                event.stepIndex(),
                event.traceType(),
                event.modelAlias(),
                event.mcpServer(),
                event.toolName(),
                toJsonOrNull(event.toolArgs()),
                event.summary(),
                event.truncated() ? 1 : 0,
                event.tokensUsed(),
                event.latencyMs(),
                event.status());
    }

    public Optional<Map<String, Object>> findSessionByThreadId(String threadId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                """
                SELECT id, thread_id, title, trigger_source, alert_fingerprint, target_service,
                       raw_query, alert_payload, triage_decision, status, root_cause_category,
                       root_cause_report, verification_verdict, verification_detail,
                       total_steps, total_tokens, total_latency_ms, error_message, created_at, updated_at
                FROM incident_session
                WHERE thread_id = ?
                """, threadId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> row = new LinkedHashMap<>(rows.get(0));
        parseJsonColumns(row, "alert_payload", "triage_decision", "root_cause_report", "verification_detail");
        return Optional.of(row);
    }

    public Map<String, Object> findSessionsPaged(
            String status, String triggerSource, String category, int page, int size
    ) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, 50));

        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> params = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            where.append(" AND status = ? ");
            params.add(status);
        }
        if (triggerSource != null && !triggerSource.isBlank()) {
            where.append(" AND trigger_source = ? ");
            params.add(triggerSource);
        }
        if (category != null && !category.isBlank()) {
            where.append(" AND root_cause_category = ? ");
            params.add(category);
        }

        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM incident_session" + where, Long.class, params.toArray());

        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add(safePage * safeSize);
        List<Map<String, Object>> items = jdbcTemplate.queryForList(
                """
                SELECT id, thread_id, title, trigger_source, target_service, status,
                       root_cause_category, verification_verdict, total_steps, total_tokens,
                       total_latency_ms, created_at, updated_at
                FROM incident_session
                """ + where + " ORDER BY created_at DESC LIMIT ? OFFSET ?",
                pageParams.toArray());

        return Map.of(
                "page", safePage,
                "size", safeSize,
                "total", total == null ? 0L : total,
                "items", items
        );
    }

    public List<Map<String, Object>> findTracesAfterSeq(String threadId, int afterSeq) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                """
                SELECT event_seq, agent_name, step_index, trace_type, model_alias,
                       mcp_server, tool_name, tool_args, tool_result_summary,
                       truncated, tokens_used, latency_ms, status, created_at
                FROM agent_step_trace
                WHERE thread_id = ? AND event_seq > ?
                ORDER BY event_seq ASC
                """, threadId, afterSeq);
        for (Map<String, Object> row : rows) {
            parseJsonColumns(row, "tool_args");
        }
        return rows;
    }

    private String toJsonOrNull(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    private void parseJsonColumns(Map<String, Object> row, String... keys) {
        for (String key : keys) {
            Object raw = row.get(key);
            if (raw instanceof String s && !s.isBlank()) {
                try {
                    row.put(key, objectMapper.readValue(s, Object.class));
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
