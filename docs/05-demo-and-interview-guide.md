# 05 — 双项目 2 分钟端到端演示分镜与高频架构面试深挖指南

> **适用场景**：简历演示视频录制（GitHub / 作品集）、技术一面/二面项目深挖与系统设计白板讲解  
> **关联文档**：[README 总览](../README.md) · [01 状态机编排规格](./01-architecture-and-graph-spec.md) · [02 MCP 工具与靶机规格](./02-mcp-tools-and-target-spec.md) · [03 API/SSE 与数据库 Schema](./03-api-sse-and-db-schema.md) · [04 自动化评测与本地指南](./04-evaluation-and-dev-guide.md)

---

## 一、 2 分钟双项目端到端演示分镜脚本（推荐录屏节奏）

### 录屏前准备（双屏 / 左右分屏）
1. 启动项目一 `aegis-llm-gateway`（`:8080` + 监控面板 `http://localhost:5173`）；
2. 启动本项目基础容器与全套后端：
   ```powershell
   docker compose -f deploy/docker-compose.infra.yml up -d
   .\deploy\start-local-demo.ps1 -Profile gateway -GatewayApiKey sk-aegis-dev-123456 -EnableTargetLiveGatewayCall
   ```
3. 启动排障工作台前端：`cd agent-web ; npm run dev`（打开 `http://localhost:5174`）；
4. 浏览器左侧放 **`Nexus AIOps Workbench (5174)`**，右侧放 **`Aegis LLM Gateway Console (5173)`**。

### 120 秒分镜脚本

| 时间段 | 画面聚焦 | 演示动作与解说核心卖点 |
| :--- | :--- | :--- |
| **0:00 ~ 0:25** | 左侧 `OverviewPage`（巡检哨兵面板 + 故障演练栏） | 在演练选项中关闭「注入后立即排障」（或终端直接 `POST :8082/chaos/inject` 模拟真实线上故障），注入 **`SCENARIO_02_PROMO_NPE_COMMIT`**（或 **`SCENARIO_05_GATEWAY_RATE_LIMIT`**）。松开鼠标等待 10–15 秒，展示「异常自动巡检哨兵」从 `正常 (0/2) → 观察中 (1/2) → 告警中 (2/2)` 并自动在右上角弹出告警通知，点击一键跳转进入实时排障页（证明系统具备真实生产级零点击自动感知能力）。 |
| **0:25 ~ 0:50** | 左侧 `IncidentDetailPage`（6 步进度条 + 并行专家卡片） | 实时展示 SSE 事件流：`TriageNode`（`fast-chat`）动态勾选专家分支（未选中专家 0 成本短路）→ `LogAgentNode` / `GitAgentNode` / `MetricsAgentNode` **虚拟线程真并行调用独立 HTTP/SSE MCP Server** → `EvidenceMergeNode` 按时间戳对齐多源证据链。 |
| **0:50 ~ 1:15** | 左侧高危审批卡片 + 终端模拟杀停重启 | `SummaryNode`（`reasoning-pro`）输出结构化根因报告并提出高危止血提案（如 `rollback_runtime_config` / `switch_gateway_degrade_policy`），状态机在 `OpsExecuteNode` 前 **Interrupt 挂起**（此时即使故障持续报警也被活跃会话风暴抑制，0 重复建单）。现场停止并重启 `agent-api` 进程，刷新页面会话状态仍稳态停留在 `WAITING_APPROVAL`（证明 Redis Checkpoint 持久化生效）。 |
| **1:15 ~ 1:40** | 左侧参数可编辑审批弹窗 + 复检对比 Tab | 打开审批抽屉可微调高危动作参数，点击批准：后端经 Redis `SET NX` 防重锁 + 单次 HMAC `approvalToken` 校验后，从 Redis Checkpoint 唤醒 `OpsExecuteNode → VerifyNode`，等待 5 秒后自动发起 3 次业务探活与日志/指标复检，输出 **`VERIFIED_RECOVERED`** 闭环报告（亦可在加时环节打开「受控自动修复」开关，展示 `auto-remediation-policy` 全程零点击自动止血恢复）。 |
| **1:40 ~ 2:00** | 右侧 `Aegis Console (5173)` 审计流 + 左侧 `EvalReportListPage` | 切到右侧 Aegis 控制台按本次 `threadId` 过滤，展示全部 11 次分级路由明细（`Triage/专家 → fast-chat`、`Summary → reasoning-pro`）、TTFT、单次排障精准成本（`$0.01` 级）及首字前无感 Failover；最后切回左侧评测页展示三组消融实验量化收益（高噪场景 Token 降幅 **84.3%**）。 |

---

## 二、 高频架构深挖面试问答（14 题，附源码与实测依据）

### Q1. 为什么选择 Multi-Agent 并行状态图（StateGraph），而不是把所有工具塞给一个单 Agent？
- **核心痛点**：单 Agent 同时挂载 13~17 个工具时，工具 Schema Prompt 膨胀严重，工具选择容易幻觉与相互污染；串行 ReAct 排查日志 + SQL + Git + 指标耗时叠加，且原始长日志直接撑爆上下文窗口。
- **工程解法**：基于 Spring AI Alibaba `StateGraph` 实现 `TriageNode → 动态 1~4 路并行专家 → EvidenceMergeNode → SummaryNode`（`TroubleshootingGraphService.java`）。通过 `SpecialistToolProvider` 为每个专家物理隔离只读 MCP 工具集，并利用 JDK 21 虚拟线程并发取证；高危写工具所在 `mcp-ops-server`（`:8095`）甚至在网络与客户端层与诊断节点完全隔离。
- **量化实测**：真实 DeepSeek 消融实验表明，相比无压缩 Multi-Agent 基线，配合三级上下文压缩的生产架构平均 Token 下降 **69.1%**；相比传统单 Agent，平均 Token 下降 **48.6%**，高噪场景下降 **67.4%** 且 Judge 均分与高危拦截率全面领先。

### Q2. 既然用了 Multi-Agent，为什么还要专门做「三级上下文压缩」？
- **反直觉实测数据**：如果只是盲目拆成多 Agent 而不做上下文治理（`MULTI_AGENT_RAW`），4 路专家把原始堆栈/慢 SQL/Diff 原样喂给汇总节点，平均 Token 反而从单 Agent 的 **44,984** 暴涨至 **74,878**（高噪场景高达 **166,464**）！
- **三级压缩机制**：
  - **L1（MCP 源头折叠去重）**：`mcp-log-server` 将 180 帧 `org.springframework.*`/`org.apache.catalina.*` 框架堆栈折叠为 `... [N framework frames omitted]` 并按异常指纹聚合（单条高噪日志压缩率 > 85%）；
  - **L2（客户端调用层硬截断）**：`TracingToolCallback` + `ToolOutputTruncator` 对单次工具返回实施 `4,000 chars` 硬截断并保留头尾关键信息；
  - **L3（专家结构化卡片压缩）**：每个专家在 ReAct 结束时将数万字原始观测提炼为固定 Schema 的 `DiagnosticEvidence` 卡片（`headline + keyFindings + <=1500 chars rawSnippetSummary`），再由纯 Java 确定性节点 `EvidenceMergeNode` 按时间线汇聚给 `SummaryNode`。

### Q3. Spring AI Alibaba Graph 并行 Fan-out 时遇到过什么真实坑？如何解决的？
- **真实框架坑**：在单元测试 `NexusGraphOrchestrationTest` 中捕获到 `ParallelNode` 底层采用 `Map.putAll` 合并各分支返回的状态 Map，如果 4 个并行专家共用同一个 `evidences` Key 或共用同一个 `globalStepCount` 标量 Key，后完成的分支会静默覆盖先完成分支的数据。
- **工程解法**：在 `GraphStateKeys` 与 `NexusStateFactory` 中为 4 个专家设计**物理隔离的状态槽位**（`log_evidences` / `sql_evidences` / `git_evidences` / `metrics_evidences` 以及各自的 `*_run_stats`），由下游 `EvidenceMergeNode` 单点 Fan-in 统一确定性归并计数、去重指纹与时间线；同时通过自定义 `JacksonStateSerializer` + `JavaTimeModule` 替换默认的 Gson 序列化器，消除 JDK 21 `Instant` 序列化报错，并在每次 `execute()` 时编译独立 `CompiledGraph` 实例防止高并发请求共享 `overAllState`。

### Q4. Human-in-the-loop 审批挂起如何做到「服务重启不丢现场」与「防重复并发执行」？
- **跨重启状态恢复**：在 `TroubleshootingGraphService` 编译图时通过 `CompileConfig.interruptBefore("OpsExecuteNode")` 挂载 `RedisCheckpointSaver`（序列化状态存入 Redis 并配置 24h TTL）。当 `agent-api` 被杀停重启后，用户点击批准，`ApprovalController` 校验 Checkpoint 存在后，重新编译隔离图并将 Redis 快照 `input()` 回填 `overAllState`，再调用 `resume()` 从 `OpsExecuteNode` 断点无缝继续执行（已在 Week 7 实测通过杀停重启排练）。
- **四重防重与鉴权防线**：
  1. **分布式防重锁**：`RedisApprovalLockService` 使用 `SET NX EX` + Lua 脚本校验 `requestId` 安全释放，并发双击审批直接返回 `409 Conflict`；
  2. **数据库乐观 CAS**：`approval_record` 条件更新 `WHERE id = ? AND decision = 'PENDING'`；
  3. **单次 HMAC 令牌防篡改与防重放**：`ApprovalTokenSigner` 将 `(threadId, toolName, canonicalParamsSha256, nonce, expiresAt)` 用 HMAC-SHA256 签发 60s 短效令牌，`mcp-ops-server` 端验签 + 校验参数哈希一致 + Redis/内存 `nonce` 一次性消费，杜绝越权调用或篡改审批参数；
  4. **自动复检闭环**：执行完高危操作后 `VerifyNode` 等待采样窗口、主动发起 3 次业务探活并回查 Prometheus 指标与近 1 分钟新增 ERROR 日志，客观判定 `VERIFIED_RECOVERED` / `PARTIALLY_RECOVERED` / `STILL_ABNORMAL`。

### Q5. 如何防止 Agent 陷入死循环、工具乱调或 JSON 格式幻觉？
- **步数双重熔断**：`GlobalStepBudgetRegistry` + `AgentRunGuardrailState` 强制限制**单专家最多 4 步、单次会话全局最多 16 步**；`TracingToolCallback` 先扣单专家预算再扣全局预算，防止单个失控专家饿死并行兄弟分支。
- **规范化指纹防复读**：`CanonicalToolFingerprint` 对工具入参 JSON 做键名递归排序后求 SHA-256，对同一 `(toolName, argsSha256)` 第 2 次调用返回 `WARN` 提示、第 3 次触发 `BLOCKED` 硬阻断并立即跳出循环进入无工具总结。
- **Schema 强校验 + 2 次自修复**：`SummaryNode` 内置 `RootCauseSchemaValidator`（校验枚举值、置信度范围、`mcp-ops-server` 4 工具白名单及参数完整性），校验失败时将具体字段错误回传给推理模型最多自修复重试 2 次；若 3 次均失败则降级输出保留原始多源证据的安全兜底报告，永不崩溃。

### Q6. 为什么强调 `agent-core` 与 `mcp-*-server` 必须做到「编译期零依赖」？
- 很多 Demo 所谓的 MCP 只是把 `@Tool` 写在同一个 Spring Boot 进程里调用本地 Java Bean，这本质上是单体函数调用而非协议解耦。
- 本项目在 `pom.xml` 上强制执行红线：`agent-core` 与 `agent-api` 仅依赖 `spring-ai-starter-mcp-client`，不引入任何 `mcp-*-server` 或 `mcp-common` 模块；5 个 MCP Server 独立进程部署在 `8091`~`8095`，通过标准 MCP HTTP/SSE 协议动态发现全部 17 个工具 Schema。这带来真实生产价值：权限物理隔离（MySQL 只读账号 `mcp_readonly` + JSqlParser AST 白名单防注入；写操作仅存在于 `8095`）、独立扩缩容与故障隔离。

### Q7. `mcp-mysql-server` 如何从根本上杜绝 LLM 幻觉生成删库/改表 SQL？
- **双保险纵深防御**：
  1. **应用层 AST 语法树校验**：`mcp-mysql-server` 使用 **JSqlParser 5.0** 解析 SQL AST，只放行单条 `SELECT` 语句（拒绝多语句分号拼接、`INSERT`/`UPDATE`/`DELETE`/`DROP`/`ALTER`/`INTO OUTFILE` 等一切写操作），并对未带 `LIMIT` 的查询强制限制执行计划分析；
  2. **数据库层最小权限隔离**：连接靶机库 `nexus_target_db` 使用独立只读账号 `mcp_readonly`，MySQL 仅授予 `SELECT, SHOW VIEW`、`SELECT ON mysql.slow_log` 和 `PROCESS` 权限，即便应用层被绕过，数据库引擎层也无法执行任何 DML/DDL。

### Q8. 跨项目联调 `aegis-llm-gateway` 时踩过哪些真实生产坑？（高频加分题！）
本项目与项目一 `aegis-llm-gateway` 真机联调时真实捕获并修复了 **3 个极具含金量的分布式协作问题**：
1. **语义缓存跨任务误命中**：`SummaryNode` 与 `LlmAsAJudge` 同用 `reasoning-pro`（`messages.size()==2`、`temperature<=0.2`），Judge 提示词中嵌入了完整根因报告，与 `SummaryNode` 语义向量余弦相似度超过 `0.85`，导致 Aegis 网关 3ms 命中语义缓存返回了无关 JSON！**解法**：在 `NexusLlmConfig` 拦截器显式透传网关原生头 **`X-Aegis-No-Cache: true`**，同时在 `LlmAsAJudgeScorer` 增加无效空字段过滤校验。
2. **跨项目全链路与成本精准对账**：通过 `NexusLlmConfig` 将 `IncidentTraceContext` 拼接为 `X-Trace-Id: {threadId}:{agentNode}`（截断 `<= 64` 字符适配 Aegis `llm_call_log.trace_id VARCHAR(64)`），在 `SCENARIO_05` 实测中 `agent-api` 记录的 `total_tokens=38,750` 与 Aegis 网关聚合的 11 次调用 `totalTokens=38,750`（`$0.011229`）达成 **100.00% 精确对账**。
3. **逻辑路由别名 vs 物理通道名契约漂移**：`mcp-metrics-server` 融合 Aegis 实时 `/admin/config/overview` 遥测后，`SummaryNode` 一度把物理通道名 `deepseek-flash-primary` 当成降级目标路由，被真实靶机调用网关报 `404 MODEL_ROUTE_NOT_FOUND` 且被 `VerifyNode` 如实判定 `STILL_ABNORMAL`；随即在 `SummaryNode` Prompt 中明确约束 `fallbackRouteAlias` 必须为逻辑路由别名（`fast-chat` / `mock-chat`），并验证了网关首字前无感 Failover 与 `VerifyNode` 探活的真实有效性。

### Q9. 自动化评测体系（EDD）是怎么设计的？如何证明不是“刷分”？
- **双轨架构**：
  - **Track A（40 条离线确定性快照回放）**：覆盖 16 单根因 + 10 复合故障 + 8 强噪音干扰（含 160~180 帧冗余框架栈）+ 6 网关故障。通过 `SnapshotReplayToolCallbackProvider` 零侵入替换 MCP 传输层，保留 100% 真实 `StateGraph` 编排、三级压缩、护栏与自修复，同题同快照横向对比 `SINGLE_AGENT_RAW` / `MULTI_AGENT_RAW` / `MULTI_AGENT_COMPRESSED` 三套架构。
  - **Track B（5 条真实靶机在线 E2E）**：自动完成 `recover → inject → warmup → investigate → WAITING_APPROVAL → approve → VerifyNode → finally 必 recover` 全链路闭环验证。
- **主客观结合指标**：确定性计算 Tool Precision/Recall/F1、禁用工具越权、高危拦截命中率、延迟与 Token，叠加 `temperature=0.0` 的 10 分制 LLM-as-a-Judge 评分，且必须同时满足 `rootCauseCategory` 精确匹配 **AND** `judgeScore >= 7.5` 才算根因命中。

### Q10. SSE 实时流如何保障前端断线重连不丢步骤？
- `agent-api` 为每次排障会话维护单调递增 `event_seq`，所有 11 类事件同步落库 `agent_step_trace` 并经 `IncidentSseHub` 广播（每帧携带 `id: {seq}`）。
- 前端重连或刷新页面时，通过 HTTP 头 `Last-Event-ID`（或 `?lastEventId=`）回传已收到的最大序号，后端直接从 MySQL `agent_step_trace WHERE event_seq > ?` 补发缺失事件，再无缝衔接实时推送流；Nginx 反代配置中显式关闭 `proxy_buffering off` 与 `proxy_cache off` 避免 SSE 帧被缓冲卡顿。

### Q11. Alertmanager 告警风暴打过来怎么办？
- 本项目构建了**三级防风暴护栏**：
  1. **10s 抗毛刺确认窗口**：Prometheus 5 条规则统一配置 `for: 10s`，内置 `AnomalyWatchdogService` 要求每 5s 采样**连续 2 次超标**（任一周期回落立即清零计数），避免瞬时尖峰误报；
  2. **活跃会话风暴抑制**：`IncidentOrchestrationService` 在接警入口查询 `incident_session`，若同一 `target_service` 已存在 `RUNNING / WAITING_APPROVAL / EXECUTING_OPS / VERIFYING` 活跃会话，直接返回 `suppressed=true (ACTIVE_SESSION_EXISTS)` 与已有 `threadId`，避免同一故障触发多套规则同时建单；
  3. **Redis 5 分钟指纹防抖冷却**：`RedisAlertDedupStore` 基于 `fingerprint`（或 `SHA-256(alertname|service|uri)`）执行 `SET NX EX 300s`，防止故障修复窗口期内重复拉起 Multi-Agent 浪费大模型配额（恢复基线或调用 `/api/v1/watchdog/reset-cooldown` 时自动清理）。

### Q12. 本地 16GB 内存如何同时跑起 MySQL + Redis + Prometheus + 网关 + 靶机 + 5 MCP + API + 前端？
- 全栈开启 JDK 21 虚拟线程（`spring.threads.virtual.enabled=true`），消除传统 Tomcat/Jetty 大线程池栈内存开销；
- 为 5 个轻量无状态 MCP Server 配置紧凑堆上限（`-Xms64m -Xmx192m -XX:MaxMetaspaceSize=128m`），靶机 `-Xmx256m`，`agent-api` `-Xmx384m`，整套后端总内存控制在 **~2.5 GB 以内**；并提供 `deploy/start-local-demo.ps1` 与 `deploy/docker-compose.full.yml` 一键启停。

### Q13. 生产级自动发现为什么要做「Prometheus Alertmanager + 内置 Watchdog」双通道？真机实测踩过什么坑？
- **双通道架构权衡**：
  - **Channel 1（Prometheus `alert_rules.yml` + Alertmanager `:9093` 主动推送）** 是云原生标准生产接警方式，解耦监控平台与 AIOps 引擎；
  - **Channel 2（`agent-api` 内置 `AnomalyWatchdogService` 5s 哨兵）** 为工作台提供 5 项核心指标实时卡片、连续超标计数与热启停控制面，即便外部 Alertmanager 未部署也能独立完成零点击自动监测，双通道最终收敛到同一个 `handleAlertmanagerWebhook` 防风暴入口。
- **真机实测排坑（高频加分案例）**：在首次跑零点击 E2E 时发现注入 `SCENARIO_02` 后 Prometheus `TargetHigh5xxErrorRate` 连续 90s 为 `0.0%`；抓取 `/actuator/prometheus` 定位到原 `ChaosTrafficGenerator` 直接在 JVM 进程内调用 `OrderBusinessService`，绕过了 Spring WebMVC 导致 `http_server_requests_seconds_*` 未产生记录。将其重构为向本机 `/api/orders/*` 发送真实回环 HTTP 请求（携带 `X-Trace-Id`）后，不仅真实驱动了 Prometheus 曲线，还让 `TraceContextFilter` 动态限流在演练流量下同步生效；随后实测 `13.1s` 自动触发排障。

### Q14. 开启「受控自动修复」后，如何既实现无人值守自愈，又不破坏高危变更的安全底线？
- **默认人工门禁**：`nexus.watchdog.auto-remediation-enabled` 默认 `false`，线上基线永远是 Human-in-the-loop；前端开启开关必须经过二次安全确认弹窗。
- **四重准入门槛（`AutoRemediationPolicy`）**：开启后仅当同时满足 ① `triggerSource == ALERT_WEBHOOK`（手动排查绝不自动放行）② `requiresHighRiskAction == true` ③ `overallConfidence >= 0.85` ④ `proposedAction.toolName` 属于 4 项可逆止血工具白名单（`rollback_runtime_config` / `apply_endpoint_rate_limit` / `reset_business_thread_pool` / `switch_gateway_degrade_policy`）才允许自动放行。
- **严禁绕过任何加密安全链路**：自动放行路径与人工审批**100% 复用同一套防线**——依然抢占 Redis `SET NX` 分布式锁、CAS 写入 MySQL `approval_record`（`approver="auto-remediation-policy"` 留痕可审计）、签发绑定规范化参数哈希的 60s 单次 HMAC `approvalToken`、经 `OpsExecuteNode → mcp-ops-server:8095` 验签执行并由 `VerifyNode` 3 次业务探活验证（真机实测 `inc_20261221_d0409cf0` 153.2s 全自动完成 `VERIFIED_RECOVERED`）。
