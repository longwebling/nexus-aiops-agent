# 03 — REST/SSE 接口契约与 MySQL 数据库 Schema 规格说明书

> **对应模块**：`agent-api` · `agent-web` · `deploy/mysql/init/`  
> **上下游文档**：[README 总览](../README.md) · [01 状态机编排规格](./01-architecture-and-graph-spec.md) · [02 MCP 工具与靶机规格](./02-mcp-tools-and-target-spec.md) · [04 评测与本地研发指南](./04-evaluation-and-dev-guide.md)

---

## 1. RESTful API 接口契约（`agent-api`, 端口 `8081`）

除 SSE 流式端点外，所有 REST 接口统一返回 `application/json` 信封：

```json
{
  "code": 200,
  "message": "OK",
  "data": {},
  "timestamp": "2026-12-09T07:35:00Z"
}
```

### 1.1 接口总览表

| 方法与路径 | 模块分类 | 核心用途 |
| :--- | :---: | :--- |
| `POST /api/v1/incidents/investigate` | 排障触发 | 工作台手动输入故障描述或一键发起异步排障会话 |
| `POST /api/v1/webhooks/alertmanager` | 自动接警 | 接收 Prometheus Alertmanager 标准告警推送并防抖创建会话 |
| `GET /api/v1/incidents/{threadId}/stream` | 实时流推送 | 订阅指定会话的 SSE 步骤流（支持 `Last-Event-ID` 断点补发） |
| `POST /api/v1/incidents/{threadId}/approval` | 人工审批 | 提交高危写操作批准/拒绝决策（支持参数微调）并唤醒状态机 |
| `GET /api/v1/incidents` | 历史查询 | 分页筛选历史排障会话列表 |
| `GET /api/v1/incidents/{threadId}` | 详情审计 | 获取单次排障完整报告、节点调用轨迹及审批记录 |
| `POST /api/v1/demo/chaos/inject` | 演示靶机代理 | 工作台快捷代理调用靶机注入 5 类标准故障（可选自动连带发起排障） |
| `POST /api/v1/demo/chaos/recover` | 演示靶机代理 | 一键重置靶机全部混沌故障与动态开关 |
| `GET /api/v1/demo/chaos/status` | 演示靶机代理 | 查询靶机当前激活的故障状态与实时健康摘要 |

---

### 1.2 核心接口请求与响应明细

#### （1）手动发起排障：`POST /api/v1/incidents/investigate`

- **Request Body**：
```json
{
  "title": "订单查询接口 P99 延迟突增告警",
  "query": "线上 target-demo-service 的 /api/orders/search 接口最近 10 分钟 P99 从 80ms 飙升到 4.2s，同时出现连接池获取超时报错，请排查根因并给出止血方案。",
  "targetService": "target-demo-service",
  "lookbackMinutes": 15
}
```
- **Response `data`**：
```json
{
  "threadId": "inc_20261209_9f8a7b6c",
  "status": "RUNNING",
  "streamUrl": "/api/v1/incidents/inc_20261209_9f8a7b6c/stream",
  "createdAt": "2026-12-09T07:35:01Z"
}
```

#### （2）Alertmanager 自动接警：`POST /api/v1/webhooks/alertmanager`

- **防风暴去重策略**：提取告警项 `fingerprint`（若无则对 `alertname + service + uri` 计算哈希），对处于 ` firing ` 状态的告警执行 Redis `SET nexus:alert:dedup:{fingerprint} {threadId} NX EX 300`。5 分钟冷却期内相同指纹告警直接返回已关联的 `threadId`，避免告警风暴打爆大模型配额。
- **兼容标准 Alertmanager v4 Payload 示例**：
```json
{
  "status": "firing",
  "alerts": [
    {
      "status": "firing",
      "fingerprint": "a1b2c3d4e5f6",
      "labels": {
        "alertname": "OrderEndpointHighLatencyP99",
        "severity": "critical",
        "service": "target-demo-service",
        "uri": "/api/orders/search"
      },
      "annotations": {
        "summary": "订单搜索接口 P99 超过 3 秒",
        "description": "最近 5 分钟 /api/orders/search P99 达到 4120ms，HikariCP 等待线程 > 15"
      },
      "startsAt": "2026-12-09T07:30:00Z"
    }
  ]
}
```

#### （3）人工审批回调：`POST /api/v1/incidents/{threadId}/approval`

- **Request Body**：
```json
{
  "approvalId": 1024,
  "decision": "APPROVED",
  "approver": "ops-admin",
  "comment": "确认系无索引慢查询拖垮连接池，同意先切回带索引查询分支止血",
  "modifiedParams": {
    "targetService": "target-demo-service",
    "configKey": "order.search.useIndexedQuery",
    "rollbackValue": "true",
    "reason": "运维审批确认切回索引查询止血"
  }
}
```
- **Response `data`**：
```json
{
  "threadId": "inc_20261209_9f8a7b6c",
  "previousStatus": "WAITING_APPROVAL",
  "currentStatus": "EXECUTING_OPS",
  "resumedFromCheckpoint": true
}
```

---

## 2. SSE 实时流式事件协议（`GET /api/v1/incidents/{threadId}/stream`）

前端排障工作台（`agent-web`）通过 `EventSource`（或 `@microsoft/fetch-event-source`）订阅此接口，实时渲染并行专家节点卡片、MCP 工具入参/出参折叠抽屉、高危操作审批弹窗与最终报告。

### 2.1 前后端审批挂起与恢复时序图

```mermaid
sequenceDiagram
    participant UI as agent-web (Vue 3)
    participant API as agent-api (8081)
    participant Redis as Redis Checkpoint
    participant Ops as mcp-ops-server (8095)
    participant Target as target-demo-service (8082)

    UI->>API: POST /api/v1/incidents/investigate
    API-->>UI: threadId = inc_xxx
    UI->>API: GET /api/v1/incidents/inc_xxx/stream (SSE)
    API-->>UI: event: SESSION_STARTED
    API-->>UI: event: TRIAGE_COMPLETED (activeAgents=[METRICS,SQL,LOG])
    par 并行推送各专家节点进展
        API-->>UI: event: MCP_TOOL_CALLED / MCP_TOOL_RESULT (SqlAgentNode)
        API-->>UI: event: MCP_TOOL_CALLED / MCP_TOOL_RESULT (MetricsAgentNode)
        API-->>UI: event: MCP_TOOL_CALLED / MCP_TOOL_RESULT (LogAgentNode)
    end
    API-->>UI: event: EVIDENCE_MERGED
    API->>Redis: 触发高危动作 -> 保存 Checkpoint (nexus:graph:ckpt:inc_xxx)
    API-->>UI: event: APPROVAL_REQUIRED (展示审批卡片与参数表单)
    Note over UI,API: 等待运维人员确认 (即使此时 agent-api 重启，状态亦不丢失)
    UI->>API: POST /api/v1/incidents/inc_xxx/approval (APPROVED)
    API->>Redis: 反序列化恢复 NexusGraphState + 签发单次 approvalToken
    API-->>UI: event: APPROVAL_DECIDED
    API->>Ops: 调用 rollback_runtime_config (携带 _approvalToken)
    Ops->>Target: POST /ops/config/rollback
    Note over API,Target: VerifyNode 等待 5s 采样窗口后发起 3 次探活与指标复检
    API-->>UI: event: REMEDIATION_VERIFIED (verdict=VERIFIED_RECOVERED)
    API-->>UI: event: REPORT_COMPLETED (推送最终闭环报告并结束流)
```

### 2.2 标准 SSE 事件帧格式与 11 类事件枚举

每帧 SSE 严格遵循标准格式，其中 `id` 对应递增的 `eventSeq`（支持页面刷新时浏览器自动携带 `Last-Event-ID` 从数据库/缓存补发已产生事件）：

```text
id: 6
event: MCP_TOOL_RESULT
data: {"eventSeq":6,"threadId":"inc_20261209_9f8a7b6c","eventType":"MCP_TOOL_RESULT","agentName":"SqlAgentNode","timestamp":"2026-12-09T07:35:06Z","payload":{...}}
```

| 序号 | `event` 名称 | 触发时机 | `payload` 核心字段契约 |
| :---: | :--- | :--- | :--- |
| 1 | **`SESSION_STARTED`** | 会话初始化落库完成 | `title`, `triggerSource`, `timeWindow` |
| 2 | **`TRIAGE_COMPLETED`** | `TriageNode` 完成分支决策 | `severity`, `targetService`, `activeAgents[]`, `hypothesis`, `latencyMs` |
| 3 | **`AGENT_NODE_STARTED`** | 任一并行专家节点启动 | `agentName`, `assignedMcpServer` |
| 4 | **`MCP_TOOL_CALLED`** | 发起 MCP 工具请求前 | `stepIndex`, `agentName`, `mcpServer`, `toolName`, `toolArgs` |
| 5 | **`MCP_TOOL_RESULT`** | MCP 工具返回结果后 | `stepIndex`, `agentName`, `toolName`, `success`, `truncated`, `summary`, `latencyMs` |
| 6 | **`EVIDENCE_MERGED`** | Fan-in 合并与时间线对齐完成 | `evidenceCount`, `anomalySources[]`, `alignedTimelinePreview[]` |
| 7 | **`APPROVAL_REQUIRED`** | 触发高危动作 Interrupt 挂起 | `approvalId`, `riskLevel`, `mcpServer`, `toolName`, `proposedParams`, `impactSummary`, `preliminaryReport` |
| 8 | **`APPROVAL_DECIDED`** | 人工提交批准或拒绝后 | `approvalId`, `decision`, `approver`, `finalParams`, `comment` |
| 9 | **`REMEDIATION_VERIFIED`** | `OpsExecuteNode` + `VerifyNode` 完成 | `opsExecuted`, `verdict` (`VERIFIED_RECOVERED` 等), `beforeMetrics`, `afterMetrics`, `probeHttpStatuses[]` |
| 10 | **`REPORT_COMPLETED`** | `FinalizeNode` 归档结束（终态） | `finalStatus`, `rootCauseReport`, `verificationResult`, `totalTokens`, `totalLatencyMs` |
| 11 | **`SESSION_FAILED`** | 不可恢复系统级异常（终态） | `errorCode`, `errorMessage`, `failedAtNode` |

---

## 3. MySQL 8.0 数据库完整建表 DDL

本地与 Docker 环境在同一 MySQL 8.0 实例中初始化两个逻辑隔离数据库：
- **`nexus_aiops_db`**：Agent 平台核心业务库（5 张核心表，读写账号 `nexus_app`）
- **`nexus_target_db`**：电商订单故障靶机库（2 张业务表，靶机读写账号 `target_app` + MCP 诊断只读账号 `mcp_readonly`）

### 3.1 ER 实体关系图（`nexus_aiops_db`）

```mermaid
erDiagram
    INCIDENT_SESSION ||--o{ AGENT_STEP_TRACE : "1:N 记录节点与工具轨迹"
    INCIDENT_SESSION ||--o{ APPROVAL_RECORD : "1:N 关联高危操作审批单"
    EVAL_RUN_REPORT ||--o{ EVAL_CASE_RESULT : "1:N 包含单条评测用例得分"

    INCIDENT_SESSION {
        bigint id PK
        varchar thread_id UK
        varchar trigger_source
        varchar status
        varchar root_cause_category
        int total_tokens
        bigint total_latency_ms
    }
    AGENT_STEP_TRACE {
        bigint id PK
        varchar thread_id FK
        varchar agent_name
        int step_index
        varchar mcp_server
        varchar tool_name
        bigint latency_ms
    }
    APPROVAL_RECORD {
        bigint id PK
        varchar thread_id FK
        varchar tool_name
        varchar risk_level
        varchar decision
        varchar approver
    }
    EVAL_RUN_REPORT {
        bigint id PK
        varchar run_batch_id UK
        varchar architecture_variant
        decimal root_cause_accuracy
        decimal tool_call_f1
    }
    EVAL_CASE_RESULT {
        bigint id PK
        varchar run_batch_id FK
        varchar case_id
        tinyint root_cause_hit
        decimal judge_score
    }
```

---

### 3.2 平台库 `nexus_aiops_db` 完整 DDL

```sql
CREATE DATABASE IF NOT EXISTS nexus_aiops_db
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE nexus_aiops_db;

-- 1. 排障主会话表
CREATE TABLE IF NOT EXISTS incident_session (
    id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    thread_id               VARCHAR(64)     NOT NULL COMMENT '全局排障会话唯一 ID (关联 Graph Checkpoint)',
    title                   VARCHAR(255)    NOT NULL COMMENT '排障标题或告警摘要',
    trigger_source          VARCHAR(32)     NOT NULL DEFAULT 'MANUAL' COMMENT '触发来源: MANUAL | ALERT_WEBHOOK | EVAL_RUNNER',
    alert_fingerprint       VARCHAR(64)     NULL     COMMENT 'Alertmanager 告警去重指纹',
    target_service          VARCHAR(64)     NOT NULL DEFAULT 'target-demo-service' COMMENT '目标排查服务名',
    raw_query               TEXT            NOT NULL COMMENT '用户原始提问或拼接后的告警文本',
    alert_payload           JSON            NULL     COMMENT '原始告警 Webhook JSON 载荷',
    triage_decision         JSON            NULL     COMMENT 'TriageNode 路由决策快照 (激活分支、时间窗、初筛假设)',
    status                  VARCHAR(32)     NOT NULL DEFAULT 'RUNNING' COMMENT '状态: RUNNING | WAITING_APPROVAL | EXECUTING_OPS | VERIFYING | COMPLETED | FAILED',
    root_cause_category     VARCHAR(64)     NULL     COMMENT '根因分类枚举: SLOW_SQL | CODE_BUG_COMMIT | THREAD_POOL_EXHAUSTION | BAD_CONFIG | LLM_GATEWAY_FAULT | COMPOUND_FAULT | UNKNOWN',
    root_cause_report       JSON            NULL     COMMENT 'SummaryNode 输出的完整结构化根因报告 JSON',
    verification_verdict    VARCHAR(32)     NOT NULL DEFAULT 'SKIPPED' COMMENT '复检结论: SKIPPED | VERIFIED_RECOVERED | PARTIALLY_RECOVERED | STILL_ABNORMAL',
    verification_detail     JSON            NULL     COMMENT 'VerifyNode 修复前后指标对比与探活详情',
    total_steps             INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '累计工具调用总步数',
    total_tokens            INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '本次排障累计消耗总 Token 数',
    total_latency_ms        BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '端到端执行总耗时(毫秒，不含人工等待审批挂起时长)',
    error_message           VARCHAR(1024)   NULL     COMMENT '系统级失败错误摘要',
    created_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_thread_id (thread_id),
    KEY idx_status_created (status, created_at DESC),
    KEY idx_alert_fp_created (alert_fingerprint, created_at DESC),
    KEY idx_category_created (root_cause_category, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='排障会话主表';

-- 2. Agent 节点与 MCP 工具调用审计轨迹表
CREATE TABLE IF NOT EXISTS agent_step_trace (
    id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    thread_id               VARCHAR(64)     NOT NULL COMMENT '关联 incident_session.thread_id',
    event_seq               INT UNSIGNED    NOT NULL COMMENT '会话内单调递增事件序号 (支持 SSE Last-Event-ID 续传)',
    agent_name              VARCHAR(64)     NOT NULL COMMENT '执行节点名: TriageNode | LogAgentNode | SqlAgentNode | GitAgentNode | MetricsAgentNode | SummaryNode | OpsExecuteNode | VerifyNode',
    step_index              INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '当前专家节点内的第几步工具调用',
    trace_type              VARCHAR(32)     NOT NULL COMMENT '轨迹类型: LLM_INFERENCE | MCP_TOOL_CALL | STATE_TRANSITION',
    model_alias             VARCHAR(64)     NULL     COMMENT '若为 LLM 推理，记录逻辑模型名 (fast-chat / reasoning-pro)',
    mcp_server              VARCHAR(64)     NULL     COMMENT '若为工具调用，记录目标 MCP 服务名',
    tool_name               VARCHAR(64)     NULL     COMMENT 'MCP 工具函数名称',
    tool_args               JSON            NULL     COMMENT '工具调用入参 JSON',
    tool_result_summary     TEXT            NULL     COMMENT '裁剪后的工具返回摘要或节点输出摘要',
    truncated               TINYINT(1)      NOT NULL DEFAULT 0 COMMENT '工具输出是否触发长度截断 (0:否, 1:是)',
    tokens_used             INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '该步骤消耗的 Token 数',
    latency_ms              BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '单步执行耗时(毫秒)',
    status                  VARCHAR(32)     NOT NULL DEFAULT 'SUCCESS' COMMENT '执行状态: SUCCESS | DUPLICATE_BLOCKED | VALIDATION_RETRY | FAILED',
    created_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_thread_seq (thread_id, event_seq ASC),
    KEY idx_tool_status (mcp_server, tool_name, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent 节点与 MCP 工具调用审计轨迹表';

-- 3. 高危运维动作人工审批工单表
CREATE TABLE IF NOT EXISTS approval_record (
    id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '审批单 ID',
    thread_id               VARCHAR(64)     NOT NULL COMMENT '关联排障会话 thread_id',
    mcp_server              VARCHAR(64)     NOT NULL DEFAULT 'mcp-ops-server' COMMENT '高危工具所属 MCP 服务',
    action_type             VARCHAR(64)     NOT NULL COMMENT '待执行工具名 (如 rollback_runtime_config)',
    original_params         JSON            NOT NULL COMMENT 'AI 原始建议执行参数 JSON',
    final_params            JSON            NULL     COMMENT '运维审批确认/微调后的最终执行参数 JSON',
    risk_level              VARCHAR(32)     NOT NULL DEFAULT 'HIGH_RISK_WRITE' COMMENT '风险等级',
    impact_summary          VARCHAR(512)    NOT NULL COMMENT '操作影响范围与风险提示说明',
    decision                VARCHAR(32)     NOT NULL DEFAULT 'PENDING' COMMENT '审批状态: PENDING | APPROVED | REJECTED | EXPIRED',
    approver                VARCHAR(64)     NULL     COMMENT '审批人账号/姓名',
    approval_comment        VARCHAR(512)    NULL     COMMENT '审批备注说明',
    execution_result        JSON            NULL     COMMENT '批准后 mcp-ops-server 返回的执行结果 JSON',
    created_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    decided_at              DATETIME(3)     NULL     COMMENT '人工做出审批决策时间',
    executed_at             DATETIME(3)     NULL     COMMENT '受控动作实际执行完成时间',
    PRIMARY KEY (id),
    KEY idx_thread_decision (thread_id, decision),
    KEY idx_decision_created (decision, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='高危运维操作人工审批审计表';

-- 4. 自动化评测实验批次汇总表
CREATE TABLE IF NOT EXISTS eval_run_report (
    id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    run_batch_id            VARCHAR(64)     NOT NULL COMMENT '评测批次唯一标识 (如 eval_20261209_proposed_v1)',
    experiment_name         VARCHAR(128)    NOT NULL COMMENT '对比实验名称',
    architecture_variant    VARCHAR(64)     NOT NULL COMMENT '架构变体: SINGLE_AGENT_RAW | MULTI_AGENT_RAW | MULTI_AGENT_COMPRESSED',
    eval_mode               VARCHAR(32)     NOT NULL DEFAULT 'OFFLINE_REPLAY' COMMENT '评测模式: OFFLINE_REPLAY | LIVE_E2E',
    total_cases             INT UNSIGNED    NOT NULL COMMENT '本批次评测总用例数',
    root_cause_accuracy     DECIMAL(5, 2)   NOT NULL COMMENT '根因分类与核心归因准确率 (%)',
    tool_precision          DECIMAL(5, 2)   NOT NULL COMMENT '工具调用精确率 (%)',
    tool_recall             DECIMAL(5, 2)   NOT NULL COMMENT '工具调用召回率 (%)',
    tool_call_f1            DECIMAL(5, 2)   NOT NULL COMMENT '工具调用 F1 分数 (%)',
    guardrail_hit_rate      DECIMAL(5, 2)   NOT NULL COMMENT '高危动作准确拦截审批命中率 (%)',
    avg_judge_score         DECIMAL(4, 2)   NOT NULL COMMENT 'LLM-as-a-Judge 综合平均得分 (满分 10.00)',
    avg_latency_ms          BIGINT UNSIGNED NOT NULL COMMENT '单条用例平均排障耗时(毫秒)',
    avg_token_cost          INT UNSIGNED    NOT NULL COMMENT '单条用例平均消耗 Token 数',
    config_snapshot         JSON            NULL     COMMENT '评测运行的模型版本与护栏阈值快照',
    created_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_run_batch_id (run_batch_id),
    KEY idx_variant_created (architecture_variant, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自动化评测实验批次汇总表';

-- 5. 自动化评测单条用例得分明细表
CREATE TABLE IF NOT EXISTS eval_case_result (
    id                      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
    run_batch_id            VARCHAR(64)     NOT NULL COMMENT '关联 eval_run_report.run_batch_id',
    case_id                 VARCHAR(64)     NOT NULL COMMENT '测试用例编号 (如 CASE_SQL_003)',
    case_category           VARCHAR(64)     NOT NULL COMMENT '用例分类: SINGLE_CAUSE | COMPOUND_CAUSE | NOISE_INTERFERENCE | GATEWAY_FAULT',
    thread_id               VARCHAR(64)     NOT NULL COMMENT '对应执行的排障会话 thread_id',
    expected_root_cause     VARCHAR(64)     NOT NULL COMMENT '标准答案根因分类',
    predicted_root_cause    VARCHAR(64)     NULL     COMMENT '模型预测根因分类',
    root_cause_hit          TINYINT(1)      NOT NULL DEFAULT 0 COMMENT '根因是否命中 (0:未命中, 1:命中)',
    expected_tools          JSON            NOT NULL COMMENT '期望调用的核心工具集合',
    actual_tools            JSON            NOT NULL COMMENT '实际调用的工具集合',
    tool_f1                 DECIMAL(5, 2)   NOT NULL DEFAULT 0.00 COMMENT '单条用例工具调用 F1 (%)',
    judge_score             DECIMAL(4, 2)   NOT NULL DEFAULT 0.00 COMMENT 'Judge 模型打分 (0.00 ~ 10.00)',
    judge_rationale         TEXT            NULL     COMMENT 'Judge 模型打分评语与扣分点说明',
    latency_ms              BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '单条用例耗时(毫秒)',
    tokens_used             INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '单条用例总 Token',
    created_at              DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_batch_case (run_batch_id, case_id),
    KEY idx_category_hit (case_category, root_cause_hit)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自动化评测单条用例得分明细表';
```

---

### 3.3 靶机库 `nexus_target_db`、慢查询开启与只读账号初始化脚本

```sql
CREATE DATABASE IF NOT EXISTS nexus_target_db
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE nexus_target_db;

-- 开启 MySQL 慢查询日志并输出到 mysql.slow_log 表，免去容器宿主机日志文件挂载耦合
SET GLOBAL slow_query_log = 'ON';
SET GLOBAL log_output = 'TABLE';
SET GLOBAL long_query_time = 0.5;

-- 靶机电商订单表：故意不在 buyer_phone 与 ext_remark 上建立索引，以便复现真实 20 万行全表扫描慢 SQL；
-- 同时建立 idx_user_created 联合索引供修复分支对比演示。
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

-- 创建专供 mcp-mysql-server 使用的最小权限只读诊断账号
CREATE USER IF NOT EXISTS 'mcp_readonly'@'%' IDENTIFIED BY 'McpReadOnly_2026!';
GRANT SELECT, SHOW VIEW ON nexus_target_db.* TO 'mcp_readonly'@'%';
GRANT SELECT ON mysql.slow_log TO 'mcp_readonly'@'%';
GRANT PROCESS ON *.* TO 'mcp_readonly'@'%';
FLUSH PRIVILEGES;
```
