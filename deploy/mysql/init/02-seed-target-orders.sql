-- ============================================================================
-- Seed 200,000 realistic e-commerce orders into nexus_target_db.t_order
-- Uses cross-join of digit tables (no recursion depth limits, executes in ~3-5s)
-- ============================================================================

USE nexus_target_db;

SET SESSION unique_checks = 0;
SET SESSION foreign_key_checks = 0;

INSERT INTO t_order (order_no, user_id, buyer_phone, order_status, total_amount, promo_code, ext_remark, created_at)
SELECT
    CONCAT('ORD', LPAD(seq.n, 10, '0')) AS order_no,
    (seq.n % 50000) + 1 AS user_id,
    CONCAT('138', LPAD((seq.n * 7919) % 100000000, 8, '0')) AS buyer_phone,
    ELT((seq.n % 5) + 1, 'CREATED', 'PAID', 'FULFILLING', 'COMPLETED', 'CANCELLED') AS order_status,
    ROUND(19.90 + (seq.n % 980) + ((seq.n % 99) / 100.0), 2) AS total_amount,
    IF(seq.n % 4 = 0, CONCAT('VIP', LPAD(seq.n % 20, 2, '0')), NULL) AS promo_code,
    CONCAT('order-channel-', (seq.n % 8), '-region-', (seq.n % 12), '-batch-seed-payload-for-full-scan-realism') AS ext_remark,
    TIMESTAMPADD(SECOND, -(seq.n % 2592000), CURRENT_TIMESTAMP(3)) AS created_at
FROM (
    SELECT (d5.d * 100000 + d4.d * 10000 + d3.d * 1000 + d2.d * 100 + d1.d * 10 + d0.d + 1) AS n
    FROM
        (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) d0
        CROSS JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) d1
        CROSS JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) d2
        CROSS JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) d3
        CROSS JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) d4
        CROSS JOIN (SELECT 0 d UNION ALL SELECT 1) d5
) seq
WHERE NOT EXISTS (SELECT 1 FROM t_order LIMIT 1);

SET SESSION unique_checks = 1;
SET SESSION foreign_key_checks = 1;

ANALYZE TABLE t_order;
