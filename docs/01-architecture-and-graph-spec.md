# 01 — 系统架构与 Multi-Agent 状态机编排规格说明书

> **对应模块**：`agent-core`  
> **上下游文档**：[README 总览](../README.md) · [02 MCP 工具与靶机规格](./02-mcp-tools-and-target-spec.md) · [03 API/SSE 与数据库 Schema](./03-api-sse-and-db-schema.md) · [04 评测与本地研发指南](./04-evaluation-and-dev-guide.md)

---

## 1. 系统整体运行时拓扑

Nexus AIOps Agent 采用 **前后端分离 + 状态机编排核心 + HTTP/SSE 独立 MCP 工具集群** 的分层架构。其中，**4 个只读诊断 MCP Server** 与 **1 个高危运维执行 MCP Server（`mcp-ops-server`）** 在进程、端口和权限护栏上彻底隔离。

```mermaid
flowchart TB
    subgraph Entry["触发与交互层"]
        Web["agent-web (Port 5173) - Vue 3 排障工作台"]
        Alert["Prometheus Alertmanager - Webhook 自动接警"]
    end

    subgraph Core["Agent 编排服务 (agent-api + agent-core, Port 8081)"]
        API["REST + SSE Controller"]
        Graph["Spring AI Alibaba Graph 状态机引擎"]
        Guard["Guardrail 护栏层 (权限分级 / 防死循环 / Checkpoint)"]
        Ctx["Context 压缩层 (堆栈裁剪 / 时间线对齐 / Schema 自修复)"]
        Router["LLM 分级路由客户端 (gateway / standalone 双模)"]
    end

    subgraph ReadMCP["只读诊断 MCP 集群 (HTTP/SSE, READ_ONLY)"]
        LogM["mcp-log-server (8091)"]
        SqlM["mcp-mysql-server (8092)"]
        GitM["mcp-git-server (8093)"]
        MetM["mcp-metrics-server (8094)"]
    end

    subgraph WriteMCP["受控运维 MCP (HTTP/SSE, HIGH_RISK_WRITE)"]
        OpsM["mcp-ops-server (8095)"]
    end

    subgraph Infra["靶机、AI 网关与基础设施"]
        Gateway["aegis-llm-gateway (8080) / 外部兼容 OpenAI 模型"]
        Target["target-demo-service (8082) - 电商订单履约靶机"]
        MySQL["MySQL 8.0 (3306) - 平台库 + 靶机库 (slow_log)"]
        Redis["Redis 7.2 (6379) - Graph Checkpoint + 审批锁"]
        Prom["Prometheus (9090) - 5s 实时指标采集"]
        Files["共享卷: JSONL 结构化滚动日志 + 内置靶机 Git 仓库"]
    end

    Web -->|"REST / SSE"| API
    Alert -->|"POST /webhooks/alertmanager"| API
    API --> Graph
    Graph --> Guard
    Graph --> Ctx
    Graph --> Router
    Router -->|"fast-chat / reasoning-pro"| Gateway
    Guard -->|"保存/恢复 Checkpoint"| Redis
    API -->|"会话与审计持久化"| MySQL

    Graph -->|"MCP HTTP/SSE"| LogM
    Graph -->|"MCP HTTP/SSE"| SqlM
    Graph -->|"MCP HTTP/SSE"| GitM
    Graph -->|"MCP HTTP/SSE"| MetM
    Guard -->|"携带单次 approvalToken 放行"| OpsM

    LogM --> Files
    GitM --> Files
    SqlM -->|"mcp_readonly 只读账号"| MySQL
    MetM -->|"PromQL HTTP API"| Prom
    OpsM -->|"受控运维动作 /ops/*"| Target
    Target -->|"读写订单表"| MySQL
    Target -->|"输出 JSONL 日志"| Files
    Target -->|"订单智能风控调用"| Gateway
    Prom -->|"抓取 /actuator/prometheus"| Target
    Prom -->|"抓取 /actuator/prometheus"| Gateway
```

---

## 2. Multi-Agent 状态机拓扑与流转规则

基于 **Spring AI Alibaba Graph**（`StateGraph` + `CompiledGraph`）构建有向状态图。核心编排遵循 **“小模型快速路由 → 动态子集并行取证 → 确定性证据合并与裁剪 → 强模型交叉推理 → 高危写操作中断审批 → 单次执行与自动复检”** 的确定性工程范式。

### 2.1 状态流转图

```mermaid
stateDiagram-v2
    [*] --> TriageNode: 接收提问或告警 Payload
    TriageNode --> DynamicFanOut: 输出 TriageDecision (勾选 1~4 个专家分支)

    state DynamicFanOut {
        [*] --> LogAgentNode: 包含 LOG
        [*] --> SqlAgentNode: 包含 SQL
        [*] --> GitAgentNode: 包含 GIT
        [*] --> MetricsAgentNode: 包含 METRICS
        LogAgentNode --> [*]
        SqlAgentNode --> [*]
        GitAgentNode --> [*]
        MetricsAgentNode --> [*]
    }

    DynamicFanOut --> EvidenceMergeNode: Fan-in 汇聚全部已激活分支结果
    EvidenceMergeNode --> SummaryNode: 注入裁剪与时间线对齐后的 EvidenceBundle

    SummaryNode --> FinalizeNode: 仅含只读诊断建议 (READ_ONLY)
    SummaryNode --> HumanApprovalInterrupt: 建议包含高危运维动作 (HIGH_RISK_WRITE)

    HumanApprovalInterrupt --> OpsExecuteNode: 人工批准 (APPROVED, 可含微调参数)
    HumanApprovalInterrupt --> FinalizeNode: 人工拒绝 (REJECTED) 或超时过期 (EXPIRED)

    OpsExecuteNode --> VerifyNode: 执行单次 mcp-ops-server 工具完成
    VerifyNode --> FinalizeNode: 5s 采样探活与指标对比完成 (不再自动二次写操作)
    FinalizeNode --> [*]
```

### 2.2 各节点职责与模型绑定规范

| 节点名称 | 类型 | 调用模型 | 绑定 MCP Server | 核心输入 | 核心输出与流转条件 |
| :--- | :---: | :---: | :--- | :--- | :--- |
| **`TriageNode`** | LLM 节点 | `fast-chat` | 无 | 原始提问 / Alertmanager JSON | 解析故障时间窗 `IncidentTimeWindow`、目标服务/接口、故障初筛分类，动态勾选 `activeAgents`（1~4 个；若信息模糊默认全选 4 个） |
| **`LogAgentNode`** | ReAct 子循环 | `fast-chat` | `mcp-log-server` (`8091`) | `TriageDecision` + 时间窗 | 最多 4 步工具调用，输出结构化 `DiagnosticEvidence(source=LOG)` |
| **`SqlAgentNode`** | ReAct 子循环 | `fast-chat` | `mcp-mysql-server` (`8092`) | `TriageDecision` + 时间窗 | 最多 4 步工具调用（查慢日志 → `EXPLAIN` → 查索引/锁），输出 `DiagnosticEvidence(source=SQL)` |
| **`GitAgentNode`** | ReAct 子循环 | `fast-chat` | `mcp-git-server` (`8093`) | `TriageDecision` + 时间窗 + 可选报错类名 | 最多 4 步工具调用（查近期 Commit → Diff / Blame），输出 `DiagnosticEvidence(source=GIT)` |
| **`MetricsAgentNode`** | ReAct 子循环 | `fast-chat` | `mcp-metrics-server` (`8094`) | `TriageDecision` + 时间窗 | 最多 4 步工具调用（查靶机 RED → 线程池/JVM → AI 网关指标），输出 `DiagnosticEvidence(source=METRICS)` |
| **`EvidenceMergeNode`** | 纯 Java 确定性节点 | 无 | 无 | 4 个证据槽位列表 | 按时间戳统一对齐事件轴（Timeline Alignment）、剔除空证据、计算全局上下文预算，组装 `EvidenceBundle` |
| **`SummaryNode`** | LLM 节点（含自修复） | `reasoning-pro` | 无（仅读取 `mcp-ops-server` 工具 Schema 作为提案候选） | `EvidenceBundle` + 可选修复动作目录 | 输出严格符合 Schema 的 `RootCauseReport`（含根因、置信度、交叉证据链、可选 `ProposedAction`） |
| **`OpsExecuteNode`** | 受控工具执行节点 | 无 | `mcp-ops-server` (`8095`) | 审批通过的 `ApprovalDecision` + 单次 `approvalToken` | 调用已批准的运维写工具，记录 `OpsExecutionResult` |
| **`VerifyNode`** | 确定性探活 + 指标对比 | `fast-chat`（可选摘要） | `mcp-metrics-server` + `mcp-log-server` | 修复前基线指标 + 靶机探活响应 | 等待 `5s` 指标采集窗口后发起 3 次靶机业务探活并重查错误率/P99，判定 `VERIFIED_RECOVERED` / `PARTIALLY_RECOVERED` / `STILL_ABNORMAL` |
| **`FinalizeNode`** | 纯 Java 收尾节点 | 无 | 无 | 完整 `GraphState` | 更新 `incident_session` 终态、汇总总耗时与总 Token，推送 `REPORT_COMPLETED` 事件并关闭 SSE |

> **关键安全设计**：专家取证节点与 `SummaryNode` **绝不直接挂载 `mcp-ops-server` 的可执行 ToolCallback**。`SummaryNode` 仅获知 `mcp-ops-server` 支持的修复动作 Schema 以生成“待审批提案（`ProposedAction`）”，真正的网络调用仅能在人工审批通过后由 `OpsExecuteNode` 携带一次性 `approvalToken` 发起，从架构层面杜绝大模型越权直接触发写操作。

---

## 3. 全局状态 `GraphState` 与并发合并策略（Reducer）

在并行 Fan-out 执行阶段，多个专家 Agent 并发向 `GraphState` 写回状态。为彻底避免并发覆盖（Lost Update），状态字段按**“单写者覆盖（Overwrite）”**与**“多写者隔离槽位 / 集合追加（Append / SetUnion / AtomicSum）”**严格划分。

### 3.1 `GraphState` 核心 Schema 定义

```java
package com.nexus.aiops.core.state;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Spring AI Alibaba Graph 全局状态快照定义（必须支持 Jackson 完整可序列化以存入 Redis Checkpoint）
 */
public record NexusGraphState(
    // 1. 会话基础上下文 (初始化写入，OverwriteReducer)
    String threadId,
    TriggerSource triggerSource,            // MANUAL | ALERT_WEBHOOK
    String rawQuery,
    Map<String, Object> alertPayload,
    IncidentTimeWindow timeWindow,          // startTime, endTime (默认故障发生前 15min ~ 当前)

    // 2. 路由决策 (TriageNode 独家写入，OverwriteReducer)
    TriageDecision triageDecision,          // severity, targetService, suspectEndpoints, activeAgents, hypothesis

    // 3. 并行专家证据独立槽位 (各专家只写自身专属 Key，ListAppendReducer)
    List<DiagnosticEvidence> logEvidences,
    List<DiagnosticEvidence> sqlEvidences,
    List<DiagnosticEvidence> gitEvidences,
    List<DiagnosticEvidence> metricsEvidences,

    // 4. 汇聚后的标准化时间线证据包 (EvidenceMergeNode 写入，OverwriteReducer)
    EvidenceBundle mergedEvidenceBundle,

    // 5. 全局护栏与成本追踪器 (并发安全合并 Reducer)
    Integer globalStepCount,                // SumReducer: 累加所有节点工具调用步数
    Integer totalTokensUsed,                // SumReducer: 累加各次 LLM 调用 Token
    Set<String> calledToolFingerprints,     // SetUnionReducer: 格式 "{agentName}:{toolName}:{argsSha256}"

    // 6. 根因报告与高危动作提案 (SummaryNode 写入，OverwriteReducer)
    RootCauseReport rootCauseReport,

    // 7. 人工审批、运维执行与复检闭环 (串行阶段依次写入，OverwriteReducer)
    ApprovalTicket approvalTicket,          // PENDING | APPROVED | REJECTED | EXPIRED
    OpsExecutionResult opsExecutionResult,
    VerificationResult verificationResult
) {}
```

### 3.2 `KeyStrategy`（Reducer）注册表

| 状态键（Key） | Reducer 策略 | 并发安全说明 |
| :--- | :--- | :--- |
| `threadId`, `rawQuery`, `timeWindow`, `triageDecision` | `ReplaceStrategy`（覆盖） | 仅在初始化或 `TriageNode` 单线程阶段写入一次 |
| `logEvidences`, `sqlEvidences`, `gitEvidences`, `metricsEvidences` | `AppendStrategy`（列表追加） | 4 个并行节点各自写入独立命名 Key，互不争抢同一列表 |
| `globalStepCount`, `totalTokensUsed` | `SumStrategy`（整型累加） | Fan-in 合并时将各并行分支增量步数与 Token 安全相加 |
| `calledToolFingerprints` | `UnionStrategy`（集合求并） | 合并各分支已执行的工具签名集合 |
| `mergedEvidenceBundle`, `rootCauseReport`, `approvalTicket`, `opsExecutionResult`, `verificationResult` | `ReplaceStrategy`（覆盖） | 均位于 Fan-in 之后的串行节点，无并发写冲突 |

### 3.3 核心子结构契约（`DiagnosticEvidence` 与 `RootCauseReport`）

```java
/** 单个专家 Agent 产出的结构化证据卡片 */
public record DiagnosticEvidence(
    EvidenceSource source,          // LOG | SQL | GIT | METRICS
    String agentName,
    boolean anomalyDetected,        // 该维度是否发现明确异常
    double confidence,              // 0.0 ~ 1.0
    Instant firstAnomalyTime,       // 异常首次出现时间戳（用于多源时间线对齐）
    String headline,                // 一句话核心发现（<= 120 字）
    List<String> keyFindings,       // 关键定量证据列表（如 "slow_sql 耗时 4.82s, type=ALL, rows=198420"）
    String rawSnippetSummary        // 裁剪后的核心堆栈 / Diff / SQL 片段（<= 1500 chars）
) {}

/** SummaryNode 最终输出的结构化根因报告 Schema */
public record RootCauseReport(
    String rootCauseCategory,       // SLOW_SQL | CODE_BUG_COMMIT | THREAD_POOL_EXHAUSTION | BAD_CONFIG | LLM_GATEWAY_FAULT | COMPOUND_FAULT | UNKNOWN
    String summaryTitle,
    String rootCauseDetail,         // 详细因果链推理说明
    double overallConfidence,       // 0.0 ~ 1.0
    String affectedService,
    List<TimelineEvent> alignedTimeline, // 按时间排序的“代码提交 -> 指标劣化 -> 报错出现”证据链
    List<String> manualAdviceList,  // 长期研发改进建议（如 "为 t_order(buyer_phone) 添加普通索引"）
    boolean requiresHighRiskAction, // 是否需要立即执行受控止血操作
    ProposedOpsAction proposedAction // 若 requiresHighRiskAction=true，必填具体 mcp-ops-server 工具与推荐入参
) {}
```

---

## 4. 上下文工程与防失控护栏设计

### 4.1 三级上下文压缩流水线（Context Engineering）

为解决线上万行异常堆栈与长 Diff 撑爆 Context Window、拉低推理信噪比的问题，系统在三个阶段实施递进式裁剪：

1. **L1 — MCP Server 源头降噪（服务端返回前）**：
   - **堆栈智能折叠**：保留异常首行、`Caused by:` 全链以及包名前缀匹配 `com.nexus.*` 的业务代码帧；将连续的 `org.springframework.*`、`org.apache.catalina.*`、`java.base/jdk.internal.*` 框架调用帧折叠为 `... [18 framework frames omitted]`。
   - **同指纹聚合**：同一时间窗内相同 `ExceptionClass + TopBusinessFrame` 的重复报错不重复返回全文，仅返回 `occurrenceCount`、`firstSeen`、`lastSeen` 及 1 条代表性样例堆栈。
   - **Git Diff 行级限制**：自动过滤锁文件与构建产物，单次 `get_commit_diff` 总输出上限 `150 行`。
2. **L2 — MCP Client 护栏硬截断（进入专家 Agent 上下文前）**：
   - 统一拦截器检查单次工具输出字符数：超过 `4,000 chars` 时按头尾保留策略截断（保留前 `2,800 chars` + `\n...[TRUNCATED total=N chars]...\n` + 后 `800 chars`），防止异常大报文打爆单节点 Prompt。
3. **L3 — Fan-in 结构化提炼（进入 `SummaryNode` 前）**：
   - 专家 Agent 的多轮中间 Tool Message **不进入** `SummaryNode` 上下文；`SummaryNode` 仅接收各分支提炼后的 `DiagnosticEvidence` 结构化 JSON 以及 `EvidenceMergeNode` 按 `firstAnomalyTime` 排好序的时间轴摘要，将汇总阶段输入稳定控制在 `2,500 ~ 4,000 Tokens` 以内。

### 4.2 防死循环与预算熔断护栏

在 `ToolCallingGuardrailAdvisor` 中实施三道硬阈值拦截：
- **单专家节点步数上限**：`maxToolStepsPerAgent = 4`。第 4 步工具返回后强制移除可用工具列表，要求专家立即基于已有信息生成 `DiagnosticEvidence`。
- **全局总步数上限**：`maxGlobalSteps = 16`。防止多分支累计消耗失控。
- **重复调用指纹阻断**：对 `(toolName, canonicalJsonArgs)` 计算 SHA-256 指纹：
  - 同一专家节点内**第 2 次**完全相同入参调用：不发起真实网络请求，直接返回本地提示 `"WARN: Duplicate tool call with identical arguments. Reuse previous output and proceed to conclusion."`；
  - 连续触发重复调用或异常报错满 2 次：立即跳出当前专家循环，标记 `partialEvidence = true`。

### 4.3 结构化输出 JSON Schema 自修复重试

`SummaryNode` 使用 `BeanOutputConverter<RootCauseReport>` 生成 JSON Schema 约束并执行反序列化校验：
1. **首次解析成功且业务必填校验通过**（如 `requiresHighRiskAction == true` 时 `proposedAction.toolName` 必须存在于 `mcp-ops-server` 注册清单中）→ 直接流转下一节点。
2. **解析失败或枚举/工具名幻觉校验失败** → 捕获具体 `ValidationException` 信息，构造自修复提示词：
   > `"Your previous JSON output failed schema validation at field [{fieldPath}]: {errorMessage}. Valid ops tools are {validToolNames}. Output ONLY corrected valid JSON."`
3. 最多自修复重试 **2 次**；若第 3 次仍失败，触发**优雅降级（Graceful Fallback）**：自动组装一份 `requiresHighRiskAction = false`、`rootCauseCategory = "UNKNOWN"` 的兜底报告，将各专家已收集的 `DiagnosticEvidence` 完整附入报告返回前端，确保排障任务绝不因格式错误而白屏崩溃。

---

## 5. Human-in-the-loop 断点持久化与恢复机制

### 5.1 Redis Checkpoint 存储协议

当 `SummaryNode` 产出的 `rootCauseReport.requiresHighRiskAction == true` 时，状态机在进入 `OpsExecuteNode` 前触发 **Graph Interrupt**：

1. **Redis 快照写入**：
   - **Key**：`nexus:graph:ckpt:{threadId}`
   - **TTL**：`86400 秒`（24 小时）
   - **Value**（JSON 序列化）：包含 `graphVersion`、`interruptedBeforeNode`（固定为 `"OpsExecuteNode"`）、完整的 `NexusGraphState`、一次性审批签名种子 `approvalNonce` 及 `savedAt`。
2. **MySQL 审计工单落库**：
   - 在 `approval_record` 表插入 `decision = 'PENDING'` 记录，并将 `incident_session.status` 更新为 `'WAITING_APPROVAL'`。
3. **SSE 实时通知**：
   - 向前端工作台推送 `APPROVAL_REQUIRED` 事件（内含待执行工具名、目标服务、参数列表、风险等级 `HIGH` 及回滚/影响说明），本次 HTTP/SSE 流保持或优雅结束等待回调。

### 5.2 跨重启恢复与并发幂等锁

运维人员在前端点击「批准（支持微调参数，如将限流阈值从 `50 QPS` 改为 `80 QPS`）」或「拒绝」时，调用 `POST /api/v1/incidents/{threadId}/approval`：

1. **分布式防重锁**：执行 Redis `SET nexus:lock:approve:{threadId} {requestId} NX EX 30`，防止多人同时点击审批造成重复下发运维指令。
2. **状态反序列化恢复**：从 `nexus:graph:ckpt:{threadId}` 读取完整的 `NexusGraphState`（**即使等待审批期间 `agent-api` 服务重启，亦可无损恢复上下文**；若 Redis Key 已过期则以 MySQL 记录判定为 `EXPIRED`）。
3. **参数覆写与单次令牌签发**：
   - 若 `decision == APPROVED`：使用审批人确认后的 `finalParams` 覆写 `proposedAction.toolArgs`，使用 HMAC-SHA256 签发绑定 `(threadId, toolName, finalParamsHash, exp=60s)` 的一次性 `approvalToken`，唤醒 `CompiledGraph` 从 `OpsExecuteNode` 继续流转至 `VerifyNode` → `FinalizeNode`。
   - 若 `decision == REJECTED`：记录拒绝原因，跳过 `OpsExecuteNode` 与 `VerifyNode`，直接唤醒 `FinalizeNode` 归档诊断报告。

### 5.3 `VerifyNode` 单次自动复检判定规范

`OpsExecuteNode` 调用 `mcp-ops-server` 成功后，进入 `VerifyNode` 执行闭环验证（**硬性约束：复检结束后必须流转至 `FinalizeNode`，绝不自动触发第二轮写操作**）：
1. 等待 `5 秒` 采集窗口（让靶机状态切换生效且 Prometheus 完成至少 1 次新指标抓取）。
2. 对靶机受影响业务接口发起 `3 次` 轻量 HTTP 探活请求，记录实时 HTTP 状态码与响应耗时。
3. 调用 `mcp-metrics-server` 与 `mcp-log-server` 查询最近 `1 分钟` 错误率、P99 与新增异常日志数：
   - **探活全部 200 且 P99 < 500ms 且无新增同指纹报错** → `VERIFIED_RECOVERED`
   - **探活恢复 200 但指标仍在收敛中** → `PARTIALLY_RECOVERED`
   - **探活仍报错或超时** → `STILL_ABNORMAL`（在最终报告显著提示运维人工介入）。

---

## 6. AI 网关分级路由与双模式切换规范

为兼顾**“与项目一 `aegis-llm-gateway` 全链路联动演示”**及**“本项目独立开发调试/离线跑批”**，`agent-core` 通过 Spring Profile 提供零代码改动的双模式切换。

### 6.1 逻辑模型分级职责

| Bean 名称 | 逻辑路由别名 | 适用节点 | 采样温度 (`temperature`) | 设计考量 |
| :--- | :--- | :--- | :---: | :--- |
| `fastChatClient` | `fast-chat` | `TriageNode`、4 个专家取证子循环、`VerifyNode` 摘要 | `0.1` | 高频工具调用与结构化提取场景，追求低 TTFT 与低 Token 成本 |
| `reasoningChatClient` | `reasoning-pro` | `SummaryNode`、`agent-eval` 中的 `LLM-as-a-Judge` | `0.2` | 跨源时间线因果推理、抗噪音干扰排除与高危修复决策，追求最高推理准确率 |

### 6.2 可观测追踪 Header 透传约定

`agent-core` 注册全局 `RestClientCustomizer` / WebClient 过滤器，每次发起大模型请求时自动从 Reactor Context / ThreadLocal 注入以下 HTTP Header，供 `aegis-llm-gateway` 记录调用链与按节点统计成本：
- `X-Source-App: nexus-aiops-agent`
- `X-Thread-Id: {threadId}`（排障会话唯一 ID）
- `X-Agent-Node: {nodeName}`（如 `TriageNode`、`SqlAgentNode`、`SummaryNode`）

### 6.3 双模式 `application.yml` 配置契约

```yaml
nexus:
  llm:
    # 模式一 (application-gateway.yml, 双项目联调默认模式): 统一指向项目一 aegis-llm-gateway
    base-url: ${AEGIS_GATEWAY_BASE_URL:http://localhost:8080/v1}
    api-key: ${AEGIS_GATEWAY_API_KEY:ag-nexus-internal-key}
    models:
      fast-chat: fast-chat
      reasoning-pro: reasoning-pro
    timeout-seconds:
      fast-chat: 20
      reasoning-pro: 60

---
# 模式二 (application-standalone.yml, 独立开发模式): 直连任意兼容 OpenAI 协议的模型服务商 (以阿里云百炼 / DeepSeek 为例)
spring:
  config:
    activate:
      on-profile: standalone
nexus:
  llm:
    base-url: ${STANDALONE_LLM_BASE_URL:https://dashscope.aliyuncs.com/compatible-mode/v1}
    api-key: ${STANDALONE_LLM_API_KEY}
    models:
      fast-chat: ${STANDALONE_FAST_MODEL:qwen-plus}
      reasoning-pro: ${STANDALONE_REASONING_MODEL:qwen-max}
```
