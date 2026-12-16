-- ============================================================================
-- Nexus AIOps Agent - Database & User Initialization Script (MySQL 8.0)
-- ============================================================================

-- 1. 平台核心库: nexus_aiops_db
CREATE DATABASE IF NOT EXISTS nexus_aiops_db
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE nexus_aiops_db;

CREATE TABLE IF NOT EXISTS incident_session (
    id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    thread_id               VARCHAR(64)     NOT NULL COMMENT '全局排障会话唯一 ID (关联 Graph Checkpoint)',
    title                   VARCHAR(255)    NOT NULL COMMENT '排障标题或告警摘要',
    trigger_source          VARCHAR(32)     NOT NULL DEFAULT 'MANUAL' COMMENT '触发来源: MANUAL | ALERT_WEBHOOK | EVAL_RUNNER',
    alert_fingerprint       VARCHAR(64)     NULL     COMMENT 'Alertmanager 告警去重指纹',
    target_service          VARCHAR(64)     NOT NULL DEFAULT 'target-demo-service' COMMENT '目标排查服务名',
    raw_query               TEXT            NOT NULL COMMENT '用户原始提问或拼接后的告警文本',
    alert_payload           JSON            NULL     COMMENT '原始告警 Webhook JSON 载荷',
    triage_decision         JSON            NULL     COMMENT 'TriageNode 路由决策快照',
    status                  VARCHAR(32)     NOT NULL DEFAULT 'RUNNING' COMMENT '状态: RUNNING | WAITING_APPROVAL | EXECUTING_OPS | VERIFYING | COMPLETED | FAILED',
    root_cause_category     VARCHAR(64)     NULL     COMMENT '根因分类枚举',
    root_cause_report       JSON            NULL     COMMENT 'SummaryNode 输出的完整结构化根因报告 JSON',
    verification_verdict    VARCHAR(32)     NOT NULL DEFAULT 'SKIPPED' COMMENT '复检结论: SKIPPED | VERIFIED_RECOVERED | PARTIALLY_RECOVERED | STILL_ABNORMAL',
    verification_detail     JSON            NULL     COMMENT 'VerifyNode 修复前后指标对比与探活详情',
    total_steps             INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '累计工具调用总步数',
    total_tokens            INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '本次排障累计消耗总 Token 数',
    total_latency_ms        BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '端到端执行总耗时(毫秒)',
    error_message           VARCHAR(1024)   NULL     COMMENT '系统级失败错误摘要',
    created_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_thread_id (thread_id),
    KEY idx_status_created (status, created_at DESC),
    KEY idx_alert_fp_created (alert_fingerprint, created_at DESC),
    KEY idx_category_created (root_cause_category, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='排障会话主表';

CREATE TABLE IF NOT EXISTS agent_step_trace (
    id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    thread_id               VARCHAR(64)     NOT NULL COMMENT '关联 incident_session.thread_id',
    event_seq               INT UNSIGNED    NOT NULL COMMENT '会话内单调递增事件序号',
    agent_name              VARCHAR(64)     NOT NULL COMMENT '执行节点名',
    step_index              INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '当前专家节点内的第几步工具调用',
    trace_type              VARCHAR(32)     NOT NULL COMMENT '轨迹类型: LLM_INFERENCE | MCP_TOOL_CALL | STATE_TRANSITION',
    model_alias             VARCHAR(64)     NULL     COMMENT '逻辑模型名 (fast-chat / reasoning-pro)',
    mcp_server              VARCHAR(64)     NULL     COMMENT '目标 MCP 服务名',
    tool_name               VARCHAR(64)     NULL     COMMENT 'MCP 工具函数名称',
    tool_args               JSON            NULL     COMMENT '工具调用入参 JSON',
    tool_result_summary     TEXT            NULL     COMMENT '裁剪后的工具返回摘要',
    truncated               TINYINT(1)      NOT NULL DEFAULT 0 COMMENT '工具输出是否触发截断',
    tokens_used             INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '该步骤消耗 Token 数',
    latency_ms              BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '单步执行耗时(毫秒)',
    status                  VARCHAR(32)     NOT NULL DEFAULT 'SUCCESS' COMMENT '执行状态',
    created_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_thread_seq (thread_id, event_seq ASC),
    KEY idx_tool_status (mcp_server, tool_name, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent 节点与 MCP 工具调用审计轨迹表';

CREATE TABLE IF NOT EXISTS approval_record (
    id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '审批单 ID',
    thread_id               VARCHAR(64)     NOT NULL COMMENT '关联排障会话 thread_id',
    mcp_server              VARCHAR(64)     NOT NULL DEFAULT 'mcp-ops-server' COMMENT '高危工具所属 MCP 服务',
    action_type             VARCHAR(64)     NOT NULL COMMENT '待执行工具名',
    original_params         JSON            NOT NULL COMMENT 'AI 原始建议执行参数 JSON',
    final_params            JSON            NULL     COMMENT '运维审批确认/微调后的最终执行参数 JSON',
    risk_level              VARCHAR(32)     NOT NULL DEFAULT 'HIGH_RISK_WRITE' COMMENT '风险等级',
    impact_summary          VARCHAR(512)    NOT NULL COMMENT '操作影响范围与风险提示说明',
    decision                VARCHAR(32)     NOT NULL DEFAULT 'PENDING' COMMENT '审批状态: PENDING | APPROVED | REJECTED | EXPIRED',
    approver                VARCHAR(64)     NULL     COMMENT '审批人账号/姓名',
    approval_comment        VARCHAR(512)    NULL     COMMENT '审批备注说明',
    execution_result        JSON            NULL     COMMENT '执行结果 JSON',
    created_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    decided_at              DATETIME(3)     NULL     COMMENT '审批决策时间',
    executed_at             DATETIME(3)     NULL     COMMENT '受控动作执行完成时间',
    PRIMARY KEY (id),
    KEY idx_thread_decision (thread_id, decision),
    KEY idx_decision_created (decision, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='高危运维操作人工审批审计表';

CREATE TABLE IF NOT EXISTS eval_run_report (
    id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    run_batch_id            VARCHAR(64)     NOT NULL COMMENT '评测批次唯一标识',
    experiment_name         VARCHAR(128)    NOT NULL COMMENT '对比实验名称',
    architecture_variant    VARCHAR(64)     NOT NULL COMMENT '架构变体',
    eval_mode               VARCHAR(32)     NOT NULL DEFAULT 'OFFLINE_REPLAY' COMMENT '评测模式: OFFLINE_REPLAY | LIVE_E2E',
    total_cases             INT UNSIGNED    NOT NULL COMMENT '评测总用例数',
    root_cause_accuracy     DECIMAL(5, 2)   NOT NULL COMMENT '根因准确率 (%)',
    tool_precision          DECIMAL(5, 2)   NOT NULL COMMENT '工具调用精确率 (%)',
    tool_recall             DECIMAL(5, 2)   NOT NULL COMMENT '工具调用召回率 (%)',
    tool_call_f1            DECIMAL(5, 2)   NOT NULL COMMENT '工具调用 F1 (%)',
    guardrail_hit_rate      DECIMAL(5, 2)   NOT NULL COMMENT '高危拦截命中率 (%)',
    avg_judge_score         DECIMAL(4, 2)   NOT NULL COMMENT 'Judge 平均得分',
    avg_latency_ms          BIGINT UNSIGNED NOT NULL COMMENT '平均排障耗时(毫秒)',
    avg_token_cost          INT UNSIGNED    NOT NULL COMMENT '平均 Token 消耗',
    config_snapshot         JSON            NULL     COMMENT '评测配置快照',
    created_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_run_batch_id (run_batch_id),
    KEY idx_variant_created (architecture_variant, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自动化评测实验批次汇总表';

CREATE TABLE IF NOT EXISTS eval_case_result (
    id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    run_batch_id            VARCHAR(64)     NOT NULL COMMENT '关联 eval_run_report.run_batch_id',
    case_id                 VARCHAR(64)     NOT NULL COMMENT '测试用例编号',
    case_category           VARCHAR(64)     NOT NULL COMMENT '用例分类',
    thread_id               VARCHAR(64)     NOT NULL COMMENT '对应排障会话 thread_id',
    expected_root_cause     VARCHAR(64)     NOT NULL COMMENT '标准答案根因分类',
    predicted_root_cause    VARCHAR(64)     NULL     COMMENT '模型预测根因分类',
    root_cause_hit          TINYINT(1)      NOT NULL DEFAULT 0 COMMENT '根因是否命中',
    expected_tools          JSON            NOT NULL COMMENT '期望调用工具集合',
    actual_tools            JSON            NOT NULL COMMENT '实际调用工具集合',
    tool_f1                 DECIMAL(5, 2)   NOT NULL DEFAULT 0.00 COMMENT '单条用例工具 F1 (%)',
    judge_score             DECIMAL(4, 2)   NOT NULL DEFAULT 0.00 COMMENT 'Judge 得分',
    judge_rationale         TEXT            NULL     COMMENT 'Judge 评语',
    latency_ms              BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '耗时(毫秒)',
    tokens_used             INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT 'Token 消耗',
    created_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_batch_case (run_batch_id, case_id),
    KEY idx_category_hit (case_category, root_cause_hit)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自动化评测单条用例得分明细表';

-- 2. 靶机业务库: nexus_target_db
CREATE DATABASE IF NOT EXISTS nexus_target_db
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE nexus_target_db;

CREATE TABLE IF NOT EXISTS t_order (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    order_no        VARCHAR(32)     NOT NULL COMMENT '订单号',
    user_id         BIGINT UNSIGNED NOT NULL COMMENT '买家用户 ID (已建联合索引)',
    buyer_phone     VARCHAR(20)     NOT NULL COMMENT '买家手机号 (故意不建索引，用于触发 SCENARIO_01_SLOW_SQL)',
    order_status    VARCHAR(24)     NOT NULL DEFAULT 'PAID' COMMENT 'CREATED | PAID | FULFILLING | COMPLETED | CANCELLED',
    total_amount    DECIMAL(10, 2)  NOT NULL COMMENT '订单总金额',
    promo_code      VARCHAR(32)     NULL     COMMENT '优惠券编码',
    ext_remark      VARCHAR(255)    NULL     COMMENT '扩展备注',
    created_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_order_no (order_no),
    KEY idx_user_created (user_id, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='故障靶机电商订单主表';

CREATE TABLE IF NOT EXISTS t_order_item (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    order_no        VARCHAR(32)     NOT NULL,
    sku_code        VARCHAR(32)     NOT NULL,
    quantity        INT UNSIGNED    NOT NULL DEFAULT 1,
    unit_price      DECIMAL(10, 2)  NOT NULL,
    PRIMARY KEY (id),
    KEY idx_order_no (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='故障靶机订单商品明细表';

-- 3. 最小权限账号分离 (平台读写 / 靶机读写 / MCP 只读诊断)
CREATE USER IF NOT EXISTS 'nexus_app'@'%' IDENTIFIED BY 'NexusApp_2026!';
GRANT ALL PRIVILEGES ON nexus_aiops_db.* TO 'nexus_app'@'%';

CREATE USER IF NOT EXISTS 'target_app'@'%' IDENTIFIED BY 'TargetApp_2026!';
GRANT ALL PRIVILEGES ON nexus_target_db.* TO 'target_app'@'%';

CREATE USER IF NOT EXISTS 'mcp_readonly'@'%' IDENTIFIED BY 'McpReadOnly_2026!';
GRANT SELECT, SHOW VIEW ON nexus_target_db.* TO 'mcp_readonly'@'%';
GRANT SELECT ON mysql.slow_log TO 'mcp_readonly'@'%';
GRANT PROCESS ON *.* TO 'mcp_readonly'@'%';

FLUSH PRIVILEGES;
