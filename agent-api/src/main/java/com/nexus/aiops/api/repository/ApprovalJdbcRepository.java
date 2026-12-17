package com.nexus.aiops.api.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.*;

/**
 * MySQL JDBC repository for nexus_aiops_db.approval_record.
 */
@Repository
public class ApprovalJdbcRepository {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public ApprovalJdbcRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public long createPendingApproval(
            String threadId,
            String mcpServer,
            String actionType,
            Map<String, Object> originalParams,
            String riskLevel,
            String impactSummary
    ) {
        String sql = """
                INSERT INTO approval_record
                  (thread_id, mcp_server, action_type, original_params, risk_level, impact_summary, decision)
                VALUES (?, ?, ?, ?, ?, ?, 'PENDING')
                """;
        String origJson = toJsonOrDefault(originalParams, "{}");
        String safeServer = (mcpServer == null || mcpServer.isBlank()) ? "mcp-ops-server" : mcpServer;
        String safeRisk = (riskLevel == null || riskLevel.isBlank()) ? "HIGH_RISK_WRITE" : riskLevel;
        String safeImpact = truncate(impactSummary == null ? "High-risk remediation operation" : impactSummary, 500);

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(con -> {
            PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, threadId);
            ps.setString(2, safeServer);
            ps.setString(3, actionType);
            ps.setString(4, origJson);
            ps.setString(5, safeRisk);
            ps.setString(6, safeImpact);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        return key != null ? key.longValue() : 0L;
    }

    public Optional<Map<String, Object>> findLatestByThreadId(String threadId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                """
                SELECT id, thread_id, mcp_server, action_type, original_params, final_params,
                       risk_level, impact_summary, decision, approver, approval_comment,
                       execution_result, created_at, decided_at, executed_at
                FROM approval_record
                WHERE thread_id = ?
                ORDER BY id DESC
                LIMIT 1
                """, threadId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> row = new LinkedHashMap<>(rows.get(0));
        parseJsonColumns(row, "original_params", "final_params", "execution_result");
        return Optional.of(row);
    }

    public List<Map<String, Object>> findByThreadId(String threadId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                """
                SELECT id, thread_id, mcp_server, action_type, original_params, final_params,
                       risk_level, impact_summary, decision, approver, approval_comment,
                       execution_result, created_at, decided_at, executed_at
                FROM approval_record
                WHERE thread_id = ?
                ORDER BY id ASC
                """, threadId);
        List<Map<String, Object>> result = new ArrayList<>(rows.size());
        for (Map<String, Object> raw : rows) {
            Map<String, Object> row = new LinkedHashMap<>(raw);
            parseJsonColumns(row, "original_params", "final_params", "execution_result");
            result.add(row);
        }
        return result;
    }

    public int markDecisionIfPending(
            long approvalId,
            String decision,
            String approver,
            String comment,
            Map<String, Object> finalParams
    ) {
        String sql = """
                UPDATE approval_record
                SET decision = ?,
                    approver = ?,
                    approval_comment = ?,
                    final_params = ?,
                    decided_at = NOW(3)
                WHERE id = ? AND decision = 'PENDING'
                """;
        return jdbcTemplate.update(sql,
                decision,
                truncate(approver, 64),
                truncate(comment, 500),
                finalParams == null ? null : toJsonOrDefault(finalParams, null),
                approvalId);
    }

    public int markExpiredIfPending(long approvalId) {
        return jdbcTemplate.update(
                "UPDATE approval_record SET decision = 'EXPIRED', decided_at = NOW(3) WHERE id = ? AND decision = 'PENDING'",
                approvalId);
    }

    public void updateExecutionResult(long approvalId, Object executionResult) {
        jdbcTemplate.update(
                "UPDATE approval_record SET execution_result = ?, executed_at = NOW(3) WHERE id = ?",
                toJsonOrDefault(executionResult, null), approvalId);
    }

    private String toJsonOrDefault(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return fallback;
        }
    }

    private void parseJsonColumns(Map<String, Object> row, String... keys) {
        for (String key : keys) {
            Object raw = row.get(key);
            if (raw instanceof String s && !s.isBlank()) {
                try {
                    row.put(key, objectMapper.readValue(s, MAP_TYPE));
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
