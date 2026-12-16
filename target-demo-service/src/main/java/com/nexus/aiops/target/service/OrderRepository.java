package com.nexus.aiops.target.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/**
 * JDBC repository exposing indexed fast query vs unindexed full-table-scan slow SQL paths.
 */
@Repository
public class OrderRepository {

    private final JdbcTemplate jdbcTemplate;

    public OrderRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<Map<String, Object>> searchByUserIndexed(long userId, int limit) {
        String sql = """
                SELECT id, order_no, user_id, buyer_phone, order_status, total_amount, promo_code, created_at
                FROM t_order
                WHERE user_id = ?
                ORDER BY created_at DESC
                LIMIT ?
                """;
        return jdbcTemplate.queryForList(sql, userId, limit);
    }

    /**
     * Intentionally runs an unindexed prefix-wildcard LIKE scan + filesort across 200k rows
     * to generate authentic mysql.slow_log records and EXPLAIN type=ALL.
     */
    public List<Map<String, Object>> searchByPhoneFullScan(String phoneFragment, int limit) {
        String sql = """
                SELECT id, order_no, user_id, buyer_phone, order_status, total_amount, promo_code, ext_remark, created_at
                FROM t_order
                WHERE buyer_phone LIKE ?
                  AND ext_remark LIKE '%batch-seed%'
                ORDER BY total_amount DESC, created_at DESC
                LIMIT ?
                """;
        return jdbcTemplate.queryForList(sql, "%" + phoneFragment + "%", limit);
    }

    /**
     * Compound large-page unindexed filesort query used for SCENARIO_04_COMPOUND_CONFIG_AND_SQL.
     */
    public List<Map<String, Object>> searchCompoundLargePage(int limit) {
        String sql = """
                SELECT id, order_no, user_id, buyer_phone, order_status, total_amount, ext_remark, created_at
                FROM t_order
                WHERE ext_remark LIKE '%order-channel%'
                ORDER BY ext_remark DESC, total_amount DESC
                LIMIT ?
                """;
        return jdbcTemplate.queryForList(sql, limit);
    }
}
