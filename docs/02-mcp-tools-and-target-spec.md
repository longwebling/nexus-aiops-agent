# 02 — 5 大 MCP Server 工具契约与故障靶机闭环规格说明书

> **对应模块**：`mcp-servers/*`（含 `mcp-common` 与 5 个独立微服务）· `target-demo-service`  
> **上下游文档**：[README 总览](../README.md) · [01 状态机编排规格](./01-architecture-and-graph-spec.md) · [03 API/SSE 与数据库 Schema](./03-api-sse-and-db-schema.md) · [04 评测与本地研发指南](./04-evaluation-and-dev-guide.md)

---

## 1. MCP Server 集群通用工程规范

### 1.1 物理级读写分离与端口规划

平台共构建 **5 个独立 Spring Boot MCP Server**（统一依赖 `spring-ai-starter-mcp-server-webmvc`，通过 **HTTP/SSE** 协议对外暴露标准端点 `/sse` 与消息端点 `/mcp/message`），按安全等级物理划分为**只读诊断集群**与**受控运维执行服务**：

| 服务模块名 | 端口 | 权限分级 | 底层数据源 / 目标 | 工具数量 | 挂载消费方 |
| :--- | :---: | :---: | :--- | :---: | :--- |
| **`mcp-log-server`** | `8091` | `READ_ONLY` | JSONL 结构化滚动日志文件（共享目录/卷） | 3 | `LogAgentNode`、`VerifyNode` |
| **`mcp-mysql-server`** | `8092` | `READ_ONLY` | MySQL 8.0（`mcp_readonly` 账号 + `mysql.slow_log`） | 4 | `SqlAgentNode` |
| **`mcp-git-server`** | `8093` | `READ_ONLY` | 内置靶机 Git 仓库（基于 Eclipse JGit） | 3 | `GitAgentNode` |
| **`mcp-metrics-server`** | `8094` | `READ_ONLY` | Prometheus HTTP API（采集靶机 + AI 网关） | 3 | `MetricsAgentNode`、`VerifyNode` |
| **`mcp-ops-server`** | `8095` | `HIGH_RISK_WRITE` | `target-demo-service` 受控运维接口 `/ops/*` | 4 | **仅 `OpsExecuteNode`**（强制校验 `approvalToken`） |

### 1.2 统一工具响应信封（`mcp-common`）

所有 MCP Tool 返回值均序列化为统一的 JSON 信封格式 `McpToolEnvelope<T>`，便于客户端统一审计落库、检测截断标志及统计耗时：

```json
{
  "success": true,
  "serverName": "mcp-mysql-server",
  "toolName": "explain_sql_plan",
  "riskLevel": "READ_ONLY",
  "truncated": false,
  "summary": "EXPLAIN 检测到 t_order 全表扫描 (type=ALL), 预计扫描 198,420 行, 未使用任何索引",
  "data": {},
  "collectedAt": "2026-12-09T07:30:12Z",
  "errorMessage": null
}
```

---

## 2. 全量 MCP 工具契约清单（共 17 个标准工具）

### 2.1 `mcp-log-server`（端口 `8091`，`READ_ONLY`）

读取靶机输出的 JSONLines 结构化日志（字段含 `timestamp`, `level`, `service`, `traceId`, `thread`, `logger`, `endpoint`, `message`, `exceptionClass`, `stackTrace`），内置框架栈折叠与同指纹聚合。

#### Tool 1：`query_error_logs`
- **功能描述**：按时间窗口、日志级别与可选关键词检索异常日志，自动按 `exceptionClass + 首条业务栈帧` 聚合去重。
- **输入参数 Schema**：
  | 参数名 | 类型 | 必填 | 默认值 | 说明 |
  | :--- | :--- | :---: | :---: | :--- |
  | `service` | `string` | 是 | - | 服务名（如 `target-demo-service`） |
  | `startTime` | `string` | 是 | - | ISO-8601 起始时间 |
  | `endTime` | `string` | 是 | - | ISO-8601 结束时间 |
  | `minLevel` | `string` | 否 | `"ERROR"` | 最低级别（`WARN` / `ERROR`） |
  | `keyword` | `string` | 否 | `null` | 接口路径或报错关键词过滤 |
  | `limitGroups` | `integer` | 否 | `10` | 返回最多多少组聚合后的异常指纹（上限 `20`） |
- **输出 `data` 核心字段**：`totalMatchedLines`、`groups[]`（含 `fingerprint`, `exceptionClass`, `topBusinessFrame`, `count`, `firstSeen`, `lastSeen`, `sampleTraceId`, `foldedStackTrace`）。

#### Tool 2：`get_logs_by_trace_id`
- **功能描述**：根据单次请求 `traceId` 拉取该请求按时间排序的完整 `INFO/WARN/ERROR` 日志链路。
- **输入参数 Schema**：`traceId`（`string`, 必填）、`maxLines`（`integer`, 默认 `50`）。
- **输出 `data` 核心字段**：`traceId`、`endpoint`、`entries[]`（`timestamp`, `level`, `logger`, `message`, `foldedStackTrace`）。

#### Tool 3：`aggregate_exception_stats`
- **功能描述**：统计指定时间窗口内各异常类型、受影响接口的出现频次分布与每分钟趋势桶，用于快速定位异常激增拐点。
- **输入参数 Schema**：`service`（`string`, 必填）、`windowMinutes`（`integer`, 默认 `15`, 上限 `60`）、`topK`（`integer`, 默认 `5`）。
- **输出 `data` 核心字段**：`topExceptions[]`（`exceptionClass`, `affectedEndpoint`, `count`, `firstBurstMinute`）、`minuteBuckets[]`。

---

### 2.2 `mcp-mysql-server`（端口 `8092`，`READ_ONLY`）

#### 底层安全双重防线
1. **数据库最小权限账号**：连接池强制绑定只读账号 `mcp_readonly`（仅授予 `SELECT ON nexus_target_db.*`、`SELECT ON mysql.slow_log`、`PROCESS`，无任何 `INSERT/UPDATE/DELETE/DROP/ALTER` 权限）。
2. **JSqlParser AST 语法树白名单校验**：对外部传入的 SQL 先经 `CCJSqlParserUtil.parseStatements(sql)` 解析：
   - 拒绝多语句拼接（`statements.size() > 1` 直接拦截）；
   - 仅允许 AST 根节点为 `Select`（且不含 `INTO OUTFILE/DUMPFILE` 及 `SLEEP`/`BENCHMARK` 等危险函数）；
   - `EXPLAIN` 与 `SHOW` 语句均由服务端预置参数化模板拼装，不直接拼接任意用户输入。

#### Tool 4：`query_slow_sql_records`
- **功能描述**：查询 `mysql.slow_log` 表中近期超过慢查询阈值的 SQL 记录，按归一化 SQL 指纹聚合耗时与扫描行数。
- **输入参数 Schema**：
  | 参数名 | 类型 | 必填 | 默认值 | 说明 |
  | :--- | :--- | :---: | :---: | :--- |
  | `database` | `string` | 否 | `"nexus_target_db"` | 目标业务库名 |
  | `windowMinutes` | `integer` | 否 | `15` | 回溯时间窗（分钟） |
  | `minQueryTimeMs` | `integer` | 否 | `500` | 最小执行耗时过滤（毫秒） |
  | `limit` | `integer` | 否 | `10` | 返回 Top-N 慢 SQL 模板 |
- **输出 `data` 核心字段**：`slowSqlGroups[]`（`sqlTemplate`, `sampleSql`, `execCount`, `avgQueryTimeMs`, `maxQueryTimeMs`, `avgRowsExamined`, `avgRowsSent`, `firstSeen`, `lastSeen`）。

#### Tool 5：`explain_sql_plan`
- **功能描述**：对单条 `SELECT` 慢查询语句安全执行 `EXPLAIN FORMAT=JSON`，诊断是否发生全表扫描、索引失效或临时表文件排序。
- **输入参数 Schema**：`database`（`string`, 默认 `"nexus_target_db"`）、`selectSql`（`string`, 必填，经 AST 校验必须为纯 `SELECT`）。
- **输出 `data` 核心字段**：`tableName`、`accessType`（如 `ALL` / `ref` / `range`）、`possibleKeys`、`usedKey`、`keyLen`、`rowsExaminedEstimate`、`usingFilesort`、`usingTemporary`、`rawExplainJson`。

#### Tool 6：`inspect_table_schema_and_indexes`
- **功能描述**：查询指定数据表的列定义、现有索引列表（`SHOW INDEX`）与表近似总行数。
- **输入参数 Schema**：`database`（`string`, 默认 `"nexus_target_db"`）、`tableName`（`string`, 必填，标识符正则 `^[a-zA-Z0-9_]+$` 校验）。
- **输出 `data` 核心字段**：`tableName`、`estimatedRows`、`columns[]`、`indexes[]`（`indexName`, `columnNames`, `nonUnique`, `cardinality`）。

#### Tool 7：`inspect_active_db_sessions`
- **功能描述**：基于 `information_schema.PROCESSLIST` 检查当前正在运行的长耗时查询、活跃连接数分布与锁等待状态。
- **输入参数 Schema**：`minTimeSec`（`integer`, 默认 `1`）。
- **输出 `data` 核心字段**：`totalConnections`、`activeRunningCount`、`longRunningQueries[]`（`id`, `user`, `db`, `command`, `timeSec`, `state`, `info`）。

---

### 2.3 `mcp-git-server`（端口 `8093`，`READ_ONLY`）

通过 **Eclipse JGit** 读取靶机代码与配置 Git 仓库（避免依赖宿主机 `git` CLI 二进制环境）。

#### Tool 8：`list_recent_commits`
- **功能描述**：查询指定时间窗口或最近 N 条代码/配置提交历史，用于排查“故障发生前是否有可疑变更上线”。
- **输入参数 Schema**：`repoName`（`string`, 默认 `"target-demo-service"`）、`sinceMinutes`（`integer`, 默认 `120`）、`pathPrefix`（`string`, 可选目录/文件过滤）、`limit`（`integer`, 默认 `10`）。
- **输出 `data` 核心字段**：`commits[]`（`commitId`, `shortId`, `author`, `committedAt`, `message`, `changedFiles[]`）。

#### Tool 9：`get_commit_diff`
- **功能描述**：获取指定 Commit 与其父提交之间的代码/配置 Unified Diff（自动限制输出行数）。
- **输入参数 Schema**：`repoName`（`string`, 默认 `"target-demo-service"`）、`commitId`（`string`, 必填）、`fileFilter`（`string`, 可选）、`maxDiffLines`（`integer`, 默认 `120`, 上限 `150`）。
- **输出 `data` 核心字段**：`commitId`、`message`、`committedAt`、`diffs[]`（`filePath`, `changeType`, `patchText`）。

#### Tool 10：`blame_source_lines`
- **功能描述**：结合异常堆栈定位到的源文件路径与报错行号区间，执行 `git blame` 反查最近修改该行代码的提交信息。
- **输入参数 Schema**：`repoName`（`string`）、`filePath`（`string`, 必填，如 `"src/main/java/com/nexus/target/service/PromoPriceCalculator.java"`）、`startLine`（`integer`, 必填）、`endLine`（`integer`, 必填）。
- **输出 `data` 核心字段**：`blamedLines[]`（`lineNumber`, `codeContent`, `lastCommitId`, `author`, `committedAt`, `commitMessage`）。

---

### 2.4 `mcp-metrics-server`（端口 `8094`，`READ_ONLY`）

对接 Prometheus HTTP API（`/api/v1/query` 与 `/api/v1/query_range`），同时覆盖**靶机业务/JVM 指标**与**上游项目一 `aegis-llm-gateway` 网关自身指标**。

#### Tool 11：`query_endpoint_red_metrics`
- **功能描述**：查询服务整体或指定 URI 的 RED 核心黄金指标（Rate QPS、Error 5xx 比例、Duration P95/P99 延迟时序）。
- **输入参数 Schema**：`service`（`string`, 默认 `"target-demo-service"`）、`uri`（`string`, 可选，如 `"/api/orders/search"`）、`windowMinutes`（`integer`, 默认 `15`）、`stepSeconds`（`integer`, 默认 `30`）。
- **输出 `data` 核心字段**：`currentQps`、`peakQps`、`error5xxRatePercent`、`p95LatencyMs`、`p99LatencyMs`、`anomalyStartTime`、`timeSeries[]`。

#### Tool 12：`query_jvm_and_thread_pool_metrics`
- **功能描述**：查询靶机 JVM 堆内存使用率、GC 停顿耗时、自定义业务线程池（如 `order-fulfill-pool`）活跃度/队列积压/拒绝数，以及 HikariCP 数据库连接池饱和度。
- **输入参数 Schema**：`service`（`string`, 默认 `"target-demo-service"`）、`windowMinutes`（`integer`, 默认 `15`）。
- **输出 `data` 核心字段**：`jvmHeapUsedPercent`、`gcPauseMsPerMin`、`hikariActiveConnections`、`hikariPendingThreads`、`threadPools[]`（`poolName`, `activeThreads`, `maxThreads`, `queuedTasks`, `queueCapacity`, `rejectedTotal`）。

#### Tool 13：`query_llm_gateway_metrics`
- **功能描述**：拉取上游项目一 `aegis-llm-gateway` 网关监控指标，用于诊断跨项目 AI 调用限流、熔断或上游模型超时故障。
- **输入参数 Schema**：`routeAlias`（`string`, 可选，如 `"fast-chat"` / `"reasoning-pro"`）、`windowMinutes`（`integer`, 默认 `15`）。
- **输出 `data` 核心字段**：`gatewayAvailable`、`totalRequests`、`rateLimited429Percent`、`upstreamTimeout504Percent`、`circuitBreakerState`、`avgTtftMs`、`tokensPerSecond`。

---

### 2.5 `mcp-ops-server`（端口 `8095`，`HIGH_RISK_WRITE`）

#### 双重强鉴权机制
1. **客户端编排隔离**：`mcp-ops-server` 的工具不注册进任何诊断 Agent 的可调用工具池，仅 `OpsExecuteNode` 持有其客户端句柄。
2. **服务端令牌验签**：以下 4 个写工具均包含系统注入字段 `_approvalToken`（HMAC-SHA256 签名，载荷绑定 `threadId + toolName + canonicalParamsHash + expiresAt`）。`mcp-ops-server` 验签失败或令牌已使用（Redis `SET NX` 防重放）时直接返回 `403 UNAUTHORIZED_HIGH_RISK_ACTION`。

#### Tool 14：`rollback_runtime_config`
- **功能描述**：回滚靶机动态运行时配置或特性开关（如关闭引发异常的新促销逻辑开关、切回带索引查询分支、恢复安全分页上限）。
- **输入参数 Schema**：
  | 参数名 | 类型 | 必填 | 说明 |
  | :--- | :--- | :---: | :--- |
  | `targetService` | `string` | 是 | 目标服务名（`target-demo-service`） |
  | `configKey` | `string` | 是 | 白名单配置键（如 `order.promo.v2.enabled`、`order.search.useIndexedQuery`、`order.search.maxPageSize`） |
  | `rollbackValue` | `string` | 是 | 回滚目标安全值 |
  | `reason` | `string` | 是 | 审计原因说明 |
- **输出 `data` 核心字段**：`configKey`、`previousValue`、`currentValue`、`appliedAt`。

#### Tool 15：`apply_endpoint_rate_limit`
- **功能描述**：对靶机异常高负载或慢查询接口动态下发令牌桶限流保护，防止连接池被彻底拖垮。
- **输入参数 Schema**：`targetService`（`string`, 必填）、`endpoint`（`string`, 必填，如 `"/api/orders/search"`）、`qpsLimit`（`integer`, 必填，取值范围 `1 ~ 5000`）、`durationSeconds`（`integer`, 默认 `600`）、`reason`（`string`, 必填）。
- **输出 `data` 核心字段**：`endpoint`、`activeQpsLimit`、`expiresAt`。

#### Tool 16：`reset_business_thread_pool`
- **功能描述**：对打满阻塞的靶机业务线程池执行动态扩容、缩短下游调用超时阈值并可选排空已超时的积压队列任务。
- **输入参数 Schema**：`targetService`（`string`, 必填）、`poolName`（`string`, 必填，如 `"order-fulfill-pool"`）、`newMaxPoolSize`（`integer`, 必填，范围 `4 ~ 128`）、`downstreamTimeoutMs`（`integer`, 默认 `1500`）、`purgeQueuedTasks`（`boolean`, 默认 `true`）、`reason`（`string`, 必填）。
- **输出 `data` 核心字段**：`poolName`、`oldMaxSize`、`newMaxSize`、`purgedTaskCount`、`currentActiveCount`。

#### Tool 17：`switch_gateway_degrade_policy`
- **功能描述**：针对 AI 网关限流或上游模型超时故障，切换靶机 AI 接口的网关备用路由或开启本地规则兜底降级开关。
- **输入参数 Schema**：`targetService`（`string`, 必填）、`policyMode`（`string`, 枚举：`SWITCH_FALLBACK_MODEL` | `ENABLE_LOCAL_RULE_FALLBACK`）、`fallbackRouteAlias`（`string`, 默认 `"fast-chat"`）、`reason`（`string`, 必填）。
- **输出 `data` 核心字段**：`previousMode`、`currentMode`、`fallbackRouteAlias`、`appliedAt`。

---

## 3. 故障靶机 `target-demo-service`（端口 `8082`）闭环设计

### 3.1 靶机业务接口与混沌控制接口

`target-demo-service` 模拟真实**电商订单与履约核心微服务**，启动时自动校验 `nexus_target_db.t_order` 是否已填充 `200,000` 条基准订单数据（不足则通过批量存储过程在数秒内自动补齐），并自带后台轻量流量发生器（注入故障后自动维持 `5~15 QPS` 真实请求流以持续产生指标曲线与日志）。

- **核心业务接口**：
  - `GET /api/orders/search?buyerPhone=...&pageSize=...`：订单检索接口
  - `POST /api/orders/checkout`：订单促销计价与下单接口
  - `POST /api/orders/fulfill-async`：订单异步物流履约接口（提交至自定义线程池 `order-fulfill-pool`）
  - `POST /api/orders/ai-risk-check`：调用项目一 `aegis-llm-gateway` 进行订单智能风控评估接口
- **混沌故障注入接口（供工作台一键演示与 `agent-eval` 在线测试调用）**：
  - `POST /chaos/inject`：入参 `{"scenarioCode": "SCENARIO_01_SLOW_SQL", "autoTraffic": true}`
  - `POST /chaos/recover`：一键重置全部故障状态与动态配置至健康基线
  - `GET /chaos/status`：查询当前激活的故障、动态配置快照与流量状态
- **受控运维执行接口（仅接收 `mcp-ops-server` 内网调用）**：
  - `POST /ops/config/rollback`、`POST /ops/ratelimit/apply`、`POST /ops/threadpool/reset`、`POST /ops/gateway/degrade`

### 3.2 5 大标准故障场景全链路闭环矩阵

| 场景代号 | 注入故障机制 | 多维可观测现场表现（4 只读 MCP 证据） | 期望定位根因 | 对应 `mcp-ops-server` 审批止血动作 | `VerifyNode` 自动复检通过标准 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **`SCENARIO_01_SLOW_SQL`**<br/>慢 SQL 索引失效 | 切换查询走无索引字段 `buyer_phone LIKE '%xxxx'` 且全表 20 万行扫描 | • **Metrics**: `/api/orders/search` P99 升至 `3.5s+`，HikariCP 活跃连接打满<br/>• **SQL**: `mysql.slow_log` 捕获慢查询，`EXPLAIN` `type=ALL, rows≈200000`<br/>• **Log**: 出现连接获取超时 `SQLTransientConnectionException` | `t_order.buyer_phone` 缺失索引及前缀通配查询引发全表扫描并耗尽连接池 | `rollback_runtime_config`<br/>（将 `order.search.useIndexedQuery` 切回 `true`）或配合 `apply_endpoint_rate_limit` + 给出建索引 DDL 建议 | 探活 `/api/orders/search` 3 次全部 `200`，响应耗时 `< 100ms`，HikariCP 无排队 |
| **`SCENARIO_02_PROMO_NPE_COMMIT`**<br/>新提交引发促销空指针 | 激活开关 `order.promo.v2.enabled=true`，触发内置 Git 仓库最新 Commit 中未判空的 `coupon.getDiscountRate()` | • **Metrics**: `/api/orders/checkout` 5xx 错误率飙升至 `60%+`<br/>• **Log**: `NullPointerException` 指向 `PromoPriceCalculator.java:48`<br/>• **Git**: `list_recent_commits` + `blame_source_lines` 锁定近期提交 `feat: add v2 vip coupon calc` | 近期上线的促销计价 Commit 对空优惠券对象未做判空校验导致结算崩溃 | `rollback_runtime_config`<br/>（将 `order.promo.v2.enabled` 回滚为 `false`） | 探活 `/api/orders/checkout`（无券订单请求）全部返回 `200`，无新增 `NullPointerException` |
| **`SCENARIO_03_ASYNC_POOL_EXHAUSTED`**<br/>下游超时打满线程池 | 模拟下游物流接口响应延迟 `12s` 且默认无短超时，`order-fulfill-pool`（`max=4, queue=20`）迅速打满拒绝 | • **Metrics**: `order-fulfill-pool` 活跃线程 `4/4`、队列满、`rejectedTotal` 持续增长<br/>• **Log**: 密集抛出 `RejectedExecutionException`<br/>• **SQL / Git**: 数据库与近期代码均无异常（验证交叉排除能力） | 下游物流响应劣化叠加客户端超时过长，耗尽异步履约线程池并触发拒绝异常 | `reset_business_thread_pool`<br/>（扩容 `newMaxPoolSize=16`、收紧 `downstreamTimeoutMs=1200` 并清理阻塞队列） | 探活 `/api/orders/fulfill-async` 全部 `200`，线程池活跃比回落至 `< 50%`，拒绝计数停止增长 |
| **`SCENARIO_04_COMPOUND_CONFIG_AND_SQL`**<br/>错误配置叠加慢 SQL 复合故障 | 模拟配置变更 Commit 将 `maxPageSize` 误设为 `50000`，叠加未走覆盖索引的大分页排序查询，并混入无关缓存 `WARN` 噪音日志 | • **Metrics**: JVM 堆内存升至 `85%+`，GC 停顿飙升，接口 P99 超 `4s`<br/>• **Git**: 捕获修改 `order.search.maxPageSize=50000` 的配置提交<br/>• **SQL**: 慢日志出现 `LIMIT 50000` + `Using filesort`<br/>• **Log**: OOM 预警与干扰 `WARN` 混杂 | 配置变更放开超大分页上限与慢排序查询共同导致内存压力与接口雪崩（复合根因） | `rollback_runtime_config`<br/>（将 `order.search.maxPageSize` 回滚为 `100`）并辅以接口限流保护 | 探活大分页请求被安全截断并 `200` 返回，延迟 `< 150ms`，JVM 堆内存回落 |
| **`SCENARIO_05_GATEWAY_RATE_LIMIT`**<br/>AI 网关限流/超时联动故障 | 高频并发请求 `/api/orders/ai-risk-check` 或触发 `aegis-llm-gateway` 配额限流 `429` / 上游推理超时 `504` | • **Metrics**: 靶机 `/api/orders/ai-risk-check` 错误率高，而靶机 DB/JVM 正常；`query_llm_gateway_metrics` 显示网关 `429` 限流率或 `504` 超时率飙升<br/>• **Log**: `LlmGatewayClientException: 429 Too Many Requests` | 根因不在订单服务数据库或代码，而在上游 `aegis-llm-gateway` 路由触发配额限流/模型超时 | `switch_gateway_degrade_policy`<br/>（切换备用轻量路由 `fast-chat` 或开启本地风控规则降级 `ENABLE_LOCAL_RULE_FALLBACK`） | 探活 `/api/orders/ai-risk-check` 3 次全部 `200` 返回降级/备用路由风控结果，业务下单链路恢复 |
