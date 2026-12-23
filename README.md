<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/logo-dark.svg" />
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/logo-light.svg" />
  <img src="docs/assets/logo-light.svg" width="72" height="72" alt="Nexus AIOps Agent Fox Logo" />
</picture>

# Nexus AIOps Agent

**基于标准 MCP 协议与 Multi-Agent 动态并行图编排的企业级智能排障平台**

Spring AI Alibaba Graph 动态子集并行 · 4+1 MCP 读写物理隔离 · Redis Checkpoint 跨重启审批<br/>
Prometheus/Alertmanager + Watchdog 双通道自动发现与受控自愈 · 40+5 双轨评测 · 联动 `aegis-llm-gateway`

<p>
  <a href="https://github.com/longwebling/nexus-aiops-agent/actions/workflows/ci.yml">
    <img src="https://github.com/longwebling/nexus-aiops-agent/actions/workflows/ci.yml/badge.svg" alt="CI" />
  </a>
  <img src="https://img.shields.io/badge/Java-21_LTS-ED8B00?style=flat-square&logo=openjdk&logoColor=white" alt="Java 21" />
  <img src="https://img.shields.io/badge/Spring_Boot-3.4.5-6DB33F?style=flat-square&logo=springboot&logoColor=white" alt="Spring Boot 3.4.5" />
  <img src="https://img.shields.io/badge/Spring_AI-1.0_MCP-6DB33F?style=flat-square&logo=spring&logoColor=white" alt="Spring AI 1.0 MCP" />
  <img src="https://img.shields.io/badge/Alibaba_Graph-Multi--Agent-FF6A00?style=flat-square" alt="Spring AI Alibaba Graph" />
  <img src="https://img.shields.io/badge/Redis-Checkpoint_HITL-DC382D?style=flat-square&logo=redis&logoColor=white" alt="Redis Checkpoint" />
  <img src="https://img.shields.io/badge/Workbench-Vue_3.5_%2B_Tailwind-4FC08D?style=flat-square&logo=vuedotjs&logoColor=white" alt="Vue 3.5 Workbench" />
</p>

<p>
  <a href="#-视觉预览">视觉预览</a> •
  <a href="#-3-步闭环体验">闭环体验</a> •
  <a href="#-系统架构与编排链路">核心架构</a> •
  <a href="#-硬核工程设计深度剖析">工程设计</a> •
  <a href="#-实测消融评测与双项目联调收益">实测数据</a> •
  <a href="#-快速启动">快速启动</a>
</p>

</div>

<!-- [GITHUB_NATIVE_VIDEO_SLOT] 录制好 2 分钟端到端排障审批恢复演示 MP4 后，拖入 GitHub Issue 编辑框生成 https://github.com/user-attachments/assets/... 链接，独占一行粘贴在此注释下方（上下各留空行）即可在首屏渲染 GitHub 原生高清视频播放器。分镜脚本见 docs/05-demo-and-interview-guide.md -->

<p align="center">
  <img src="docs/assets/hero-incident-detail.png" width="100%" alt="Nexus AIOps Agent Incident Detail Workbench" />
</p>

<p align="center">
  <sub>▲ <b>结论优先的智能排障详情页</b>：6 步闭环进度条 · 多源交叉根因定性（直指 <code>aegis-llm-gateway</code> 429 限流）· 人工审批执行降级与 3/3 业务探活复检 <code>VERIFIED_RECOVERED</code></sub>
</p>

---

## ✨ 为什么需要 Nexus AIOps Agent？

线上故障排查往往横跨日志、慢 SQL、Git 变更、Prometheus 指标乃至上游 AI 网关，而简单的“单 Agent + 本地 Function Calling”在真实生产环境下会迅速暴露 4 个硬伤：

| 传统排障 / 单 Agent 痛点 | Nexus AIOps Agent 工程解法 |
| :--- | :--- |
| **排障上下文割裂，串行定位 MTTR 长**：人工或单 Agent 逐一查日志、慢查询、代码提交与监控大盘 | 基于 **Spring AI Alibaba Graph** + JDK 21 虚拟线程实现 `Triage → 动态 1~4 路并行专家 → 时间线对齐`，未选中分支 0 成本短路 |
| **单 Agent 挂载十余工具，幻觉与 Token 爆炸**：万字框架堆栈与历史噪音日志直接淹没推理上下文 | **三级上下文压缩**（MCP 源头栈折叠 → 客户端 `4000 chars` 硬截断 → `DiagnosticEvidence` 卡片提炼）+ 单专家 4 步/全局 16 步熔断与重复指纹阻断 |
| **工具集成耦合且读写混杂**：本地 Bean 直调难复用，LLM 一旦幻觉即可误触写操作或删库 SQL | **4+1 独立进程 HTTP/SSE MCP 集群**（`agent-core` 编译期零依赖）；MySQL 只读账号 + **JSqlParser AST 白名单**；写操作物理隔离至 `mcp-ops-server` |
| **高危变更缺审批、重启丢现场、修复无验证**：放任自动写操作风险极高，内存挂起无法跨重启恢复 | **Graph Interrupt + Redis Checkpoint** 跨进程无损恢复 + `SET NX` 并发防重锁 + 单次 **HMAC `approvalToken`** 验签 + **`VerifyNode` 5s 自动探活复检** |
| **仅靠人工点击发起排查，无法无人值守感知线上异常**：Demo 级系统只能演练，真实故障发生时无法主动发现与响应 | **Prometheus Alertmanager + 内置 Watchdog 双通道监测**（5 条生产规则 + 10s 防毛刺 + 活跃会话风暴抑制 + 5min 冷却），默认人工审批门禁，亦支持热切换高置信度白名单**受控自动修复** |

---

## 🖥️ 视觉预览

工作台采用 **Vue 3.5 + TypeScript + Element Plus + Tailwind CSS** 克制暗黑设计，完整覆盖混沌故障演练、并行专家 SSE 实时追踪、审批复检闭环与自动化消融评测：

<table>
  <tr>
    <td width="50%" valign="top">
      <img src="docs/assets/preview-overview.png" alt="总览台、异常自动巡检哨兵与 5 大混沌故障" width="100%" />
      <h4>⚡ 总览台、异常自动巡检哨兵与 5 大混沌故障</h4>
      <p>实时展示 5 项 Prometheus 生产指标规则状态、巡检与受控自动修复热切换开关及 20 万行电商靶机健康态；关闭「注入后立即排障」即可体验零点击自动发现与右上角实时告警弹窗联动。</p>
    </td>
    <td width="50%" valign="top">
      <img src="docs/assets/preview-process.png" alt="并行专家排查过程与 MCP 工具轨迹" width="100%" />
      <h4>🔀 并行专家取证与 MCP 工具调用轨迹</h4>
      <p>实时可视化 <code>LOG / SQL / GIT / METRICS</code> 四路专家并行状态（未激活分支自动灰色短路），逐条回放 MCP 工具耗时、L2 <code>结果已截断</code> 护栏标记与 SSE 事件流。</p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <img src="docs/assets/preview-verify.png" alt="高危审批执行与修复复检对比视图" width="100%" />
      <h4>🛡️ 高危受控执行与自动探活复检对比</h4>
      <p>人工审批（支持参数微调）并经单次 HMAC 令牌执行高危止血后，自动等待 5s 采样窗口发起 3 次业务探活与前后指标/日志对比，客观判定 <code>VERIFIED_RECOVERED</code>。</p>
    </td>
    <td width="50%" valign="top">
      <img src="docs/assets/preview-eval.png" alt="自动化评测与四类故障分层消融详情页" width="100%" />
      <h4>📊 自动化评测与四类场景分层消融看板</h4>
      <p>直观呈现离线快照回放与在线 E2E 批次的根因准确率、工具 F1、高危护栏命中率、LLM-as-a-Judge 得分、平均耗时与 Token 消耗，支持下钻至单条用例归因。</p>
    </td>
  </tr>
</table>

---

## ⚡ 3 步闭环体验

无需手写任何胶水代码，通过 3 条 REST / SSE 调用即可驱动完整「**故障注入 → 并行排障挂起 → 审批恢复复检**」闭环（亦可在 `http://localhost:5174` 图形化一键演练）：

```bash
# 1. 向内置电商订单靶机一键注入故障（示例：上游 Aegis 网关 429 配额限流）
curl -X POST http://localhost:8081/api/v1/demo/chaos/inject \
  -H "Content-Type: application/json" \
  -d '{"scenarioCode":"SCENARIO_05_GATEWAY_RATE_LIMIT","autoTraffic":true}'

# 2. 发起智能排障（获取 threadId 并订阅支持 Last-Event-ID 断线续传的 SSE 实时流）
curl -X POST http://localhost:8081/api/v1/incidents/investigate \
  -H "Content-Type: application/json" \
  -d '{"targetService":"target-demo-service","query":"/api/orders/ai-risk-check 大量 429 报错，请定位根因并给出止血方案"}'

# 3. 收到 WAITING_APPROVAL 高危提案后提交人工审批（支持 modifiedParams 微调参数与跨重启恢复）
curl -X POST http://localhost:8081/api/v1/incidents/{threadId}/approval \
  -H "Content-Type: application/json" \
  -d '{"decision":"APPROVED","approver":"sre-oncall","comment":"批准切换备用路由降级止血"}'
```

> **🤖 生产级零点击模式（无需调用 `/investigate`）**：直接向靶机注入真实故障（`POST http://localhost:8082/chaos/inject`），**Prometheus Alertmanager** 与内置 **Watchdog 哨兵** 会在 **10–15 秒**内连续 2 次确认指标越界并自动发起排障，工作台右上角自动弹出告警跳转通知；如需体验无人值守自愈，可在总览页开启 **「受控自动修复」**（或调用 `PUT /api/v1/watchdog/config` 设 `autoRemediationEnabled=true`），对置信度 `≥ 0.85` 的白名单可逆动作经分布式锁与单次 HMAC 令牌自动完成止血与复检。

### 🎯 内置 5 大闭环故障演练场景 & 双项目生态联动

> **双项目协同架构**：默认 `gateway` 模式将所有大模型推理分级接入兄弟项目 **[`aegis-llm-gateway`](https://github.com/longwebling/aegis-llm-gateway)**（分诊与专家取证走 `fast-chat`，跨源归纳与裁判走 `reasoning-pro`，透传 `X-Trace-Id` 实现单次排障成本 100% 精确对账，并将网关实时遥测纳入排障视野）；同时保留 `standalone` 模式支持直连 DeepSeek / Qwen 等任意 OpenAI 兼容服务。

| 场景编号 | 故障类型 | 核心取证链路 | 审批受控止血动作 (`mcp-ops-server`) |
| :--- | :--- | :--- | :--- |
| `SCENARIO_01_SLOW_SQL` | 慢 SQL 索引失效 | `query_slow_sql_records` + `explain_sql_plan`（20 万行 `type=ALL`） | `rollback_runtime_config`（恢复索引查询） |
| `SCENARIO_02_PROMO_NPE_COMMIT` | 缺陷代码提交 | `query_error_logs` + JGit `list_recent_commits` / `blame_source_lines` | `rollback_runtime_config`（关闭 V2 促销开关） |
| `SCENARIO_03_ASYNC_POOL_EXHAUSTED` | 异步线程池打满 | `query_jvm_and_thread_pool_metrics` + `RejectedExecutionException` | `reset_business_thread_pool`（扩容 + 收敛超时） |
| `SCENARIO_04_COMPOUND_CONFIG_AND_SQL` | 复合配置 + 慢排序 | 多源时间线对齐（超大分页 Commit + `filesort` + 噪音过滤） | `rollback_runtime_config`（回滚 `maxPageSize=100`） |
| `SCENARIO_05_GATEWAY_RATE_LIMIT` | **AI 网关跨项目限流** | 排除靶机嫌疑 + `query_llm_gateway_metrics`（Prometheus + Aegis 实时遥测） | `switch_gateway_degrade_policy`（切换路由 / 本地降级） |

---

## 🏗️ 系统架构与编排链路

所有排障请求（工作台手动触发、Prometheus Alertmanager 主动推送或内置 Watchdog 5s 巡检哨兵）进入 `agent-api` 后，先经 **10s 防毛刺 + 活跃会话风暴抑制 + Redis 5min 冷却** 过滤，再沿 **动态并行取证 → 证据归并 → 强推理归纳 → 人工断点审批 / 受控自动策略 → 加密执行与探活复检** 全状态机流转：

```mermaid
flowchart LR
    Entry["触发入口<br/>工作台手动 / Alertmanager<br/>+ Watchdog 5s 双通道巡检"] --> Guard["防毛刺与风暴抑制<br/>10s 确认 / 活跃会话拦截 / 5m 冷却"]
    Guard --> Triage["1. TriageNode<br/>fast-chat 动态路由"]
    Triage --> FanOut{"动态 1~4 路并行<br/>虚拟线程 Fan-out"}

    FanOut --> LogA["LogAgent<br/>mcp-log :8091"]
    FanOut --> SqlA["SqlAgent<br/>mcp-mysql :8092"]
    FanOut --> GitA["GitAgent<br/>mcp-git :8093"]
    FanOut --> MetA["MetricsAgent<br/>mcp-metrics :8094"]

    LogA --> Merge["2. EvidenceMerge<br/>槽位归并 & 时间线对齐"]
    SqlA --> Merge
    GitA --> Merge
    MetA --> Merge

    Merge --> Summary["3. SummaryNode<br/>reasoning-pro + 2x 自修复"]
    Summary --> Gate{"包含高危写操作?"}

    Gate -- "否 (READ_ONLY)" --> Done["归档 & SSE 完结"]
    Gate -- "是 (HIGH_RISK)" --> Pause["4. Graph Interrupt<br/>Redis Checkpoint 持久化"]
    Pause --> Approve["默认人工审批 / 可选受控自愈<br/>SET NX 锁 + 60s 单次 HMAC + 审计"]
    Approve --> Ops["5a. OpsExecuteNode<br/>mcp-ops :8095 受控执行"]
    Ops --> Verify["5b. VerifyNode<br/>5s 窗口 + 3 次探活复检"]
    Verify --> Done

    Triage -. "fast-chat / X-Trace-Id" .-> Aegis[("aegis-llm-gateway :8080<br/>限流 / Failover / 成本对账")]
    Summary -. "reasoning-pro / X-Aegis-No-Cache" .-> Aegis
```

---

## 🔬 硬核工程设计深度剖析

点击下方折叠面板查看各项核心工程权衡（Trade-offs）与对应真实源码：

<details open>
<summary><b>1. Multi-Agent 动态并行图编排与隔离槽位并发归并</b></summary>
<br/>

- **工程痛点**：Spring AI Alibaba Graph `ParallelNode` 底层以 `Map.putAll` 合并并行分支状态，若 4 个专家共用同一个 `evidences` 或标量步数 Key，后完成分支会静默覆盖先完成分支结果；且复用单个 `CompiledGraph` 实例会导致高并发会话串扰 `overAllState`。
- **实现方案**（[`TroubleshootingGraphService.java`](agent-core/src/main/java/com/nexus/aiops/core/graph/TroubleshootingGraphService.java) · [`NexusStateFactory.java`](agent-core/src/main/java/com/nexus/aiops/core/state/NexusStateFactory.java) · [`TriageNode.java`](agent-core/src/main/java/com/nexus/aiops/core/nodes/TriageNode.java) · [`EvidenceMergeNode.java`](agent-core/src/main/java/com/nexus/aiops/core/nodes/EvidenceMergeNode.java)）：
  - 为 `LOG / SQL / GIT / METRICS` 分配独立隔离状态槽位（`*_evidences` 与 `*_run_stats`），未入选分支 0 LLM 消耗直接短路，由纯 Java 确定性节点 `EvidenceMergeNode` 单点 Fan-in 归并步数、Token、去重指纹与按 `firstAnomalyTime` 对齐的多源时间线。
  - 自定义 `JacksonStateSerializer` + `JavaTimeModule` 替代默认 Gson 序列化器，并为每次 `execute()` 独立编译图实例保障并发隔离。

</details>

<details>
<summary><b>2. MCP 协议编译期零依赖与物理级读写安全隔离（4+1 独立集群）</b></summary>
<br/>

- **工程痛点**：将 `@Tool` 写在主服务进程内本质仍是紧耦合本地函数调用，既无法物理隔离只读查询与高危写操作，也难以防范 LLM 幻觉生成破坏性 SQL。
- **实现方案**（[`SqlAstSecurityValidator.java`](mcp-servers/mcp-mysql-server/src/main/java/com/nexus/aiops/mcp/mysql/security/SqlAstSecurityValidator.java) · [`OpsApprovalGuard.java`](mcp-servers/mcp-ops-server/src/main/java/com/nexus/aiops/mcp/ops/security/OpsApprovalGuard.java) · [`ApprovalTokenService.java`](mcp-servers/mcp-common/src/main/java/com/nexus/aiops/mcp/common/ApprovalTokenService.java) · [`LogQueryService.java`](mcp-servers/mcp-log-server/src/main/java/com/nexus/aiops/mcp/log/service/LogQueryService.java)）：
  - **编译期零依赖红线**：`agent-core` 与 `agent-api` 的 `pom.xml` 严禁依赖任何 `mcp-*-server` 或 `mcp-common`，全部 17 个工具通过标准 MCP HTTP/SSE 协议动态发现。
  - **MySQL 双重防注入**：`mcp-mysql-server`（`:8092`）采用 **JSqlParser 5.0 AST 语法树校验**（仅放行单条 `SELECT`）+ 数据库最小权限只读账号 `mcp_readonly` 双保险。
  - **高危写操作物理隔离**：诊断专家仅绑定 `8091~8094` 只读客户端；仅 `OpsExecuteNode` 在审批唤醒后可携带一次性令牌调用 `mcp-ops-server`（`:8095`）。

</details>

<details>
<summary><b>3. Human-in-the-loop 跨重启恢复、四重审批防线与自动探活复检</b></summary>
<br/>

- **工程痛点**：生产变更必须经人工审批，但挂起期间一旦后端发版或重启，内存级状态机就会彻底丢失现场；同时需防止并发双击审批、参数篡改与令牌重放。
- **实现方案**（[`RedisCheckpointSaver.java`](agent-core/src/main/java/com/nexus/aiops/core/checkpoint/RedisCheckpointSaver.java) · [`RedisApprovalLockService.java`](agent-core/src/main/java/com/nexus/aiops/core/checkpoint/RedisApprovalLockService.java) · [`ApprovalTokenSigner.java`](agent-core/src/main/java/com/nexus/aiops/core/checkpoint/ApprovalTokenSigner.java) · [`ApprovalController.java`](agent-api/src/main/java/com/nexus/aiops/api/controller/ApprovalController.java) · [`OpsExecuteNode.java`](agent-core/src/main/java/com/nexus/aiops/core/nodes/OpsExecuteNode.java) · [`VerifyNode.java`](agent-core/src/main/java/com/nexus/aiops/core/nodes/VerifyNode.java)）：
  1. **跨进程 Checkpoint 恢复**：在 `OpsExecuteNode` 前配置 `interruptBefore` 并将完整图状态持久化至 Redis（24h TTL）；实测杀停并重启 `agent-api` 后审批仍可从断点无损恢复。
  2. **四重防重与鉴权**：Redis `SET NX EX` + Lua 释放并发防重锁（双击直接 `409 Conflict`）→ MySQL `approval_record` 条件 CAS 更新 → 绑定规范化参数哈希的 60s 单次 HMAC `approvalToken` → `mcp-ops-server` 验签 + Nonce 一次性防重放。
  3. **客观复检闭环**：执行止血后 `VerifyNode` 等待 5s 采样窗口，主动发起 3 次业务接口探活并回查 Prometheus 与近 1 分钟新增 ERROR 日志，给出客观结论且严禁自动二次写操作。

</details>

<details>
<summary><b>4. 三级上下文压缩、步数防失控护栏与 JSON Schema 2 次自修复</b></summary>
<br/>

- **工程痛点**：未压缩的 Multi-Agent 在高噪故障下平均消耗高达 **166,464 Tokens**，且小模型偶发重复调用同一工具或输出幻觉工具名导致流程中断。
- **实现方案**（[`StackTraceFolder.java`](mcp-servers/mcp-common/src/main/java/com/nexus/aiops/mcp/common/StackTraceFolder.java) · [`ToolOutputTruncator.java`](agent-core/src/main/java/com/nexus/aiops/core/context/ToolOutputTruncator.java) · [`TracingToolCallback.java`](agent-core/src/main/java/com/nexus/aiops/core/react/TracingToolCallback.java) · [`GlobalStepBudgetRegistry.java`](agent-core/src/main/java/com/nexus/aiops/core/guardrail/GlobalStepBudgetRegistry.java) · [`CanonicalToolFingerprint.java`](agent-core/src/main/java/com/nexus/aiops/core/guardrail/CanonicalToolFingerprint.java) · [`RootCauseSchemaValidator.java`](agent-core/src/main/java/com/nexus/aiops/core/context/RootCauseSchemaValidator.java) · [`SummaryNode.java`](agent-core/src/main/java/com/nexus/aiops/core/nodes/SummaryNode.java)）：
  - **三级压缩**：L1 服务端折叠 180 帧 `org.springframework.*` / `org.apache.catalina.*` 框架栈并按异常指纹去重（压缩率 > 85%）→ L2 客户端 `4,000 chars` 头尾保留截断 → L3 专家节点提炼结构化 `DiagnosticEvidence` 卡片。
  - **深度护栏**：单专家最多 4 步 / 全局最多 16 步硬熔断（先扣单专家预算避免饿死并行兄弟分支）；规范化 `(toolName, argsSha256)` 重复调用第 2 次提示 `WARN`、第 3 次硬阻断 `BLOCKED`。
  - **Schema 自修复**：`SummaryNode` 强校验根因枚举与 4 个高危工具白名单及参数范围，失败时将精确字段报错回传模型最多自修复 2 次，3 次均败优雅降级输出保留原始证据的兜底报告。

</details>

<details>
<summary><b>5. 与 <code>aegis-llm-gateway</code> 双项目深度联动与真实排坑实战</b></summary>
<br/>

- **实现方案**（[`NexusLlmConfig.java`](agent-core/src/main/java/com/nexus/aiops/core/llm/NexusLlmConfig.java) · [`AegisAdminMetricsClient.java`](mcp-servers/mcp-metrics-server/src/main/java/com/nexus/aiops/mcp/metrics/service/AegisAdminMetricsClient.java) · [`GatewayObservabilityController.java`](agent-api/src/main/java/com/nexus/aiops/api/controller/GatewayObservabilityController.java)）：
  - **100% 跨项目成本与链路对账**：拦截器自动透传 `X-Source-App`、`X-Thread-Id`、`X-Agent-Node` 与 `X-Trace-Id: {threadId}:{agentNode}`（截断 `<=64` 字符对齐 Aegis `llm_call_log.trace_id`），在 `GET /api/v1/gateway/observability?threadId=...` 与 Aegis 控制台均可按会话查看每次节点路由、TTFT 与美元级精确成本。
  - **双源网关遥测融合**：`mcp-metrics-server` 的 `query_llm_gateway_metrics` 同时拉取 Prometheus 与 Aegis 实时 `/admin/metrics/summary` + `/admin/config/overview`（含 Resilience4j 实时熔断状态），网关离线时自动优雅降级。
  - **真实联调排坑沉淀**：联调中捕获到 `LlmAsAJudge` 因提示词内嵌完整报告而误命中 Aegis 语义缓存（3ms 返回无关 JSON），通过透传 **`X-Aegis-No-Cache: true`** + Judge 空字段校验彻底根治；并捕获到物理通道名误填为逻辑路由别名的契约漂移（被 `VerifyNode` 如实标为 `STILL_ABNORMAL`），随后在 `SummaryNode` 强化了逻辑路由别名约束。

</details>

<details>
<summary><b>6. 双轨自动化评测（EDD）与断线续传 SSE 事件总线</b></summary>
<br/>

- **实现方案**（[`SnapshotReplayToolCallbackProvider.java`](agent-eval/src/main/java/com/nexus/aiops/eval/replay/SnapshotReplayToolCallbackProvider.java) · [`LlmAsAJudgeScorer.java`](agent-eval/src/main/java/com/nexus/aiops/eval/judge/LlmAsAJudgeScorer.java) · [`EvalCommandLineRunner.java`](agent-eval/src/main/java/com/nexus/aiops/eval/EvalCommandLineRunner.java) · [`IncidentSseHub.java`](agent-api/src/main/java/com/nexus/aiops/api/sse/IncidentSseHub.java)）：
  - **零污染消融架构**：`agent-eval` 在不改动 `agent-core` 一行代码的前提下，通过替换 `SpecialistToolProvider` 驱动 **40 条分层离线快照**（16 单根因 + 10 复合 + 8 强噪音 + 6 网关故障）同题对比 `SINGLE_AGENT_RAW`、`MULTI_AGENT_RAW` 与 `MULTI_AGENT_COMPRESSED`，叠加 `temperature=0.0` 10 分制 LLM-as-a-Judge 与 5 条真实靶机在线 E2E 闭环冒烟。
  - **可靠 SSE 流与告警防抖**：所有 11 类 SSE 事件附带单调递增 `event_seq` 落盘 `agent_step_trace`，支持 `Last-Event-ID` 断线无损补发；Alertmanager 接警经 Redis 5 分钟指纹防抖防告警风暴。

</details>

<details>
<summary><b>7. 生产级双通道零点击自动发现、三级防风暴与受控自动修复闭环</b></summary>
<br/>

- **工程痛点**：依赖人工点击演练按钮只能做展示，无法适配真实线上突发；但直接接入监控告警极易遭遇瞬时毛刺误报、同类故障风暴轰炸，甚至盲目自动执行高危运维写操作引发二次事故。
- **实现方案**（[`alert_rules.yml`](deploy/prometheus/alert_rules.yml) · [`alertmanager.yml`](deploy/alertmanager/alertmanager.yml) · [`AnomalyWatchdogService.java`](agent-api/src/main/java/com/nexus/aiops/api/watchdog/AnomalyWatchdogService.java) · [`AutoRemediationPolicy.java`](agent-api/src/main/java/com/nexus/aiops/api/watchdog/AutoRemediationPolicy.java) · [`WatchdogController.java`](agent-api/src/main/java/com/nexus/aiops/api/controller/WatchdogController.java) · [`IncidentOrchestrationService.java`](agent-api/src/main/java/com/nexus/aiops/api/service/IncidentOrchestrationService.java) · [`ChaosTrafficGenerator.java`](target-demo-service/src/main/java/com/nexus/aiops/target/chaos/ChaosTrafficGenerator.java) · [`WatchdogPanel.vue`](agent-web/src/components/overview/WatchdogPanel.vue) · [`useAutoIncidentMonitor.ts`](agent-web/src/composables/useAutoIncidentMonitor.ts)）：
  - **双通道统一接警**：标准云原生 **Prometheus 5 条 PromQL 规则（`for: 10s`）+ Alertmanager (`:9093`) 主动推送** 与 `agent-api` 内置 **Watchdog 5s 巡检哨兵（连续 2 次超标确认）** 双通道并存，共享同一套 Webhook 去重与编排入口。
  - **三级防风暴护栏**：`10s` 抗毛刺确认窗口 → **活跃会话抑制**（同服务存在 `RUNNING / WAITING_APPROVAL / EXECUTING_OPS / VERIFYING` 时直接返回 `ACTIVE_SESSION_EXISTS`）→ Redis `5 分钟` 指纹冷却（恢复基线自动重置）。
  - **安全零妥协的受控自愈**：默认坚守人工审批（`autoRemediationEnabled=false`）；前端支持经二次确认热开启受控自愈，仅对 **`ALERT_WEBHOOK` + `overallConfidence >= 0.85` + 4 项可逆白名单工具** 自动放行，且**严格走完 Redis 分布式锁 + MySQL `approval_record` 审计（`approver="auto-remediation-policy"`）+ 60s 单次 HMAC 令牌签发 + `OpsExecuteNode` + `VerifyNode` 探活**全链路。

</details>

---

## 📈 实测消融评测与双项目联调收益

### 1. Track A：架构消融实验真实跑批对比（DeepSeek `deepseek-flash` + `deepseek-v4-pro`）

基于 `agent-eval` 40 条分层快照评测集（8 条四类均衡分层抽样 × 3 架构变体 = 24 次真实推理 + 24 次 `temperature=0.0` Judge 评分实测，支持 `--eval.limit=40` 全量一键复现）：

| 架构变体 | 根因准确率 | 工具调用 F1 | 高危拦截命中率 | Judge 均分 (/10) | 平均 Token 消耗 | 高噪干扰场景 Token (`NOISE_INTERFERENCE`) |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| **1. `SINGLE_AGENT_RAW`（单 Agent 原始基线）** | 87.50% | 52.29% | 50.00% | 8.79 | 44,984 | 80,380（Judge 8.00） |
| **2. `MULTI_AGENT_RAW`（无压缩多 Agent 基线）** | 100.00% | 47.27% | 50.00% | 9.00 | 74,878 | 166,464（Judge 8.00） |
| **3. `MULTI_AGENT_COMPRESSED`（生产架构）** | **87.50%** | **50.50%** | **62.50%** | **9.00** | **23,102** | **26,177（Judge 8.75）** |

- **显著治理上下文膨胀**：三级上下文压缩将平均 Token 较无压缩多 Agent 降低 **69.1%**、较单 Agent 降低 **48.6%**；在 180 帧框架堆栈 + 大量噪音日志干扰下，Token 降幅高达 **84.3%**（较单 Agent 降 **67.4%**），且 Judge 均分反升至三组最高（**8.75 / 10**）。
- **高危护栏与网关联动双领先**：生产架构高危拦截命中率 **62.50%** 位居第一；在 `GATEWAY_FAULT` 类别达成 **100% 根因准确率、62.50% 工具 F1、10.00/10 Judge、19,194 平均 Token**（较单 Agent 降低 **70.7%**）。

### 2. Track B：真实双项目全栈联调实测（直连 `aegis-llm-gateway:8080`）

| 实测场景 | 运行模式 | 根因定位 & 高危提案 | 复检结论 & Judge | 跨项目链路与成本对账 |
| :--- | :---: | :--- | :---: | :--- |
| **`SCENARIO_02_PROMO_NPE_COMMIT`** | `standalone` | `CODE_BUG_COMMIT` / `rollback_runtime_config` | **`VERIFIED_RECOVERED`** · **10.00/10** | 29,724 Tokens，77.3s 自动完成注入→审批→复检→恢复 |
| **`SCENARIO_05_GATEWAY_RATE_LIMIT`** | **`gateway`（Aegis）** | `LLM_GATEWAY_FAULT` / `switch_gateway_degrade_policy` | **`VERIFIED_RECOVERED`** · **10.00/10** | 共 11 次网关调用（10 `fast-chat` + 1 `reasoning-pro`），双项目 Token **100% 精确对账**（`35,130` / `38,750`），单次成本 **`$0.010 ~ $0.011`**，实测触发 Aegis 首字前无感 Failover |

### 3. 生产级零点击自动发现与受控自愈真机实测（不调用 `/investigate`）

| 实测场景 | 自动修复策略 | 自动感知耗时 | 闭环轨迹与防风暴 / 安全审计验证 |
| :--- | :---: | :---: | :--- |
| **Test A（`inc_20261221_5612cbfc`）**<br/>直接向靶机注 S02 故障 | 默认关闭（HITL） | **`13.1s`** | 连续 2 次 5xx 超标（`32.75% → 48.74%`）自动建单；定性 `CODE_BUG_COMMIT`（`0.86`）后安全停留在 `WAITING_APPROVAL`；期间高频告警全部命中 `ACTIVE_SESSION_EXISTS` 抑制（**0 重复建单**） |
| **Test B（`inc_20261221_d0409cf0`）**<br/>直接向靶机注 S02 故障 | 开启受控自愈（`≥ 0.85`） | **`12.2s`** | 自动触发 → 多 Agent 取证（`0.87`）→ `auto-remediation-policy` 加锁、审计落库并签发 60s HMAC → 自动回滚 `order.promo.v2.enabled=false` → 3 次探活 `[200, 200, 200]`（均值 `7.0ms`，新增 ERROR `0` 条）→ 全程 **153.2s** 零点击 **`VERIFIED_RECOVERED`** |

---

## 🚀 快速启动

### 1. 本地 16GB 内存友好一键启动（支持 `gateway` / `standalone` 双模式）

> 环境要求：**JDK 21+**、**Maven 3.9+**、**Node.js 20+**、**Docker Desktop**（轻量 MCP 堆上限 `64m~192m`，全套后端总内存控制在 ~2.5 GB）。

```powershell
# 1. 复制环境变量配置（standalone 模式填入模型 Key；gateway 模式默认直连项目一 aegis-llm-gateway:8080）
Copy-Item .env.example .env

# 2. 编译打包全部 12 个后端模块并启动基础容器（MySQL:13306 / Redis:16379 / Prometheus:9090 / Alertmanager:9093 / 前端:5174）
mvn clean package -DskipTests
docker compose -f deploy/docker-compose.infra.yml up -d

# 3. 一键拉起靶机 + 5 个独立 MCP Server + agent-api（切独立直连只需改为 -Profile standalone）
.\deploy\start-local-demo.ps1 -Profile gateway -GatewayApiKey sk-aegis-dev-123456 -EnableTargetLiveGatewayCall

# 4. 访问已随基础容器启动的排障工作台 http://localhost:5174（或本地热更新开发：cd agent-web ; npm install ; npm run dev）
```

### 2. 全栈 Docker Compose 一键编排 & 自动化消融复现

```bash
# 全栈容器化一键启动（含 Nginx SSE 无缓冲反代前端 http://localhost:5174）
docker compose -f deploy/docker-compose.full.yml --env-file .env up -d --build

# 一键运行 40×3 全量架构消融实验（结果写入 MySQL 并导出 Markdown 对比报告）
java -jar agent-eval/target/agent-eval-0.1.0-SNAPSHOT.jar \
  --spring.profiles.active=standalone --eval.enabled=true --eval.mode=offline --eval.limit=40 --eval.concurrency=4
```

---

## 📂 工程模块结构与深度文档

```text
nexus-aiops-agent/
├── target-demo-service/       # 电商订单故障靶机 (:8082, 20 万订单库 + 5 类 /chaos 注入 + /ops 受控修复)
├── mcp-servers/               # 4+1 标准 HTTP/SSE MCP Server 集群 (共 17 个工具，物理读写隔离)
│   ├── mcp-common/            # 统一响应信封、框架堆栈折叠器与单次 HMAC 令牌验签服务
│   ├── mcp-log-server/        # READ_ONLY 日志检索、TraceId 串联与异常聚合 (:8091)
│   ├── mcp-mysql-server/      # READ_ONLY 慢日志、EXPLAIN 与 JSqlParser AST 防注入 (:8092)
│   ├── mcp-git-server/        # READ_ONLY JGit 提交历史、Diff 裁剪与行号 Blame (:8093)
│   ├── mcp-metrics-server/    # READ_ONLY Prometheus RED/JVM/线程池 + Aegis 网关实时遥测 (:8094)
│   └── mcp-ops-server/        # HIGH_RISK_WRITE 受控配置回滚、限流、线程池重置与网关降级 (:8095)
├── agent-core/                # Multi-Agent 动态并行图编排、Redis Checkpoint 与护栏核心 (零依赖 mcp-servers)
├── agent-api/                 # 主后端入口 (:8081, REST / Alertmanager Webhook / Watchdog 巡检 / SSE / 审批恢复 / 评测与网关观测)
├── agent-eval/                # 双轨自动化评测模块 (40 离线快照 + 5 在线 E2E + 三变体消融 + Judge 报表)
├── agent-web/                 # Vue 3.5 + TypeScript + Element Plus + Tailwind 暗黑排障工作台 (:5174)
├── deploy/                    # docker-compose.infra/full.yml、Prometheus 规则、Alertmanager 配置、MySQL 初始化与启停脚本
├── .github/workflows/ci.yml   # GitHub Actions CI（12 模块后端单测 + Vue 3 构建校验 + Docker Compose 语法验证）
└── docs/                      # 5 篇完整工程规格说明书、2 分钟演示分镜脚本、14 题架构面试手册与高清素材
```

### 📚 工程规格与面试深挖文档索引

| 文档 | 核心内容 |
| :--- | :--- |
| **[01 — 系统架构与 Multi-Agent 状态机规格](docs/01-architecture-and-graph-spec.md)** | `NexusGraphState` 隔离槽位 Reducer、动态并行流转、三级上下文压缩、Redis Checkpoint 恢复与双模路由 |
| **[02 — 5 大 MCP Server 契约与故障靶机规格](docs/02-mcp-tools-and-target-spec.md)** | 17 个标准 MCP 工具 Schema、JSqlParser AST 白名单、单次 `approvalToken` 验签与 5 大闭环矩阵 |
| **[03 — REST/SSE 接口协议与数据库 Schema](docs/03-api-sse-and-db-schema.md)** | 全部 REST/Webhook 接口、11 类 SSE 事件载荷协议（含 `Last-Event-ID`）与完整 MySQL 8.0 DDL |
| **[04 — 自动化评测体系与本地研发落地指南](docs/04-evaluation-and-dev-guide.md)** | 40+5 双轨评测设计、LLM-as-a-Judge 10 分制 Rubric、Maven 无环依赖约束与 16GB 内存预算 |
| **[05 — 双项目演示分镜与高频架构面试深挖指南](docs/05-demo-and-interview-guide.md)** | **2 分钟双屏录屏分镜脚本**（含零点击自动发现、跨重启审批与 Aegis 成本联动）+ **14 道高频架构深挖问答** |
