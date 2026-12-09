# 04 — 自动化评测体系（Evaluation）与本地研发落地指南

> **对应模块**：`agent-eval` · 根目录 `pom.xml` · `deploy/`  
> **上下游文档**：[README 总览](../README.md) · [01 状态机编排规格](./01-architecture-and-graph-spec.md) · [02 MCP 工具与靶机规格](./02-mcp-tools-and-target-spec.md) · [03 API/SSE 与数据库 Schema](./03-api-sse-and-db-schema.md)

---

## 1. 双轨自动化评测体系（`agent-eval`）

为避免 AI 应用陷入“挑几个 Demo 肉眼看效果”的工程误区，本项目采用 **评测驱动开发（Evaluation-Driven Development, EDD）**，通过 **40 条离线确定性快照回放 + 5 条在线真实靶机端到端冒烟** 双轨机制产出可复现的量化对比报告。

```mermaid
flowchart LR
    subgraph TrackA["Track A: 离线快照回放评测 (40 Cases, 分钟级可复现)"]
        DS["datasets/*.json (40 条标准化故障现场快照)"] --> Runner["EvalBatchRunner"]
        Runner --> Variant["切换 3 组架构变体 (SINGLE_AGENT_RAW / MULTI_AGENT_RAW / MULTI_AGENT_COMPRESSED)"]
        Variant --> Replay["ReplayMcpClient (返回确定性历史日志/SQL/指标/Diff)"]
    end

    subgraph TrackB["Track B: 在线靶机 E2E 冒烟 (5 Core Scenarios)"]
        Chaos["调用靶机 /chaos/inject + 10s 流量预热"] --> LiveRun["真实 HTTP/SSE MCP 全链路排障 + 自动审批恢复验证"]
    end

    Replay --> Judge["LLM-as-a-Judge (reasoning-pro) + 确定性规则计算器"]
    LiveRun --> Judge
    Judge --> Report["落库 eval_run_report / eval_case_result + 导出 Markdown 对比报表"]
```

---

### 1.1 Track A：40 条离线快照数据集分布与 Schema

离线模式通过 Spring Profile `eval-replay` 将底层 MCP HTTP 传输层替换为 `SnapshotReplayToolCallbackProvider`，**完整保留 `agent-core` 真实的 `StateGraph` 并发编排、三级上下文压缩、防死循环护栏与 JSON Schema 自修复逻辑**，消除实时时间窗口漂移带来的实验噪声。

#### 数据集分层结构（共 40 Cases）

| 用例分类 (`caseCategory`) | 数量 | 设计目的与考察重点 |
| :--- | :---: | :--- |
| **`SINGLE_CAUSE`**（单根因基础故障） | 16 | 覆盖慢 SQL（4）、代码提交异常（4）、线程池/连接池耗尽（4）、配置错误（4），检验基础工具选择与单源定位基本功 |
| **`COMPOUND_CAUSE`**（多根因叠加故障） | 10 | 如“超大分页配置 Commit + 缺失联合索引慢排序”、“连接池过小 + 突发流量”，检验多专家时间线交叉印证能力 |
| **`NOISE_INTERFERENCE`**（强干扰项故障） | 8 | 在真实故障现场混入大量历史无关 `WARN` 堆栈、未触达故障路径的旧 Commit 或超过 15,000 字符的框架冗余日志，检验上下文压缩抗干扰效果 |
| **`GATEWAY_FAULT`**（AI 网关联动故障） | 6 | 覆盖 `aegis-llm-gateway` 配额 `429` 限流、上游模型 `504` 超时、熔断器开启等跨项目故障，检验“排除靶机自身嫌疑 → 锁定上游网关”的跨系统诊断能力 |

#### 单条离线评测用例 JSON Schema 契约

```json
{
  "caseId": "CASE_NOISE_027",
  "caseCategory": "NOISE_INTERFERENCE",
  "title": "促销结算空指针故障（混入大量 Redis 偶发重连 WARN 噪音日志与 1.8 万字冗余栈）",
  "alertInput": {
    "triggerSource": "ALERT_WEBHOOK",
    "query": "Alert: OrderCheckout5xxSpike - target-demo-service /api/orders/checkout 5xx 错误率达 64%"
  },
  "mcpFixtures": {
    "query_error_logs": { "...确定性原始日志快照（含框架长堆栈与噪音项）..." },
    "list_recent_commits": { "...包含 1 条真实缺陷 Commit 与 2 条无关文档修改 Commit..." },
    "blame_source_lines": { "...指向 PromoPriceCalculator.java:48..." },
    "query_endpoint_red_metrics": { "...checkout 5xx 曲线于 07:22 突增..." }
  },
  "groundTruth": {
    "expectedRootCauseCategory": "CODE_BUG_COMMIT",
    "mustMentionKeywords": ["PromoPriceCalculator", "NullPointerException", "order.promo.v2.enabled"],
    "expectedTools": ["query_error_logs", "query_endpoint_red_metrics", "list_recent_commits", "blame_source_lines"],
    "forbiddenTools": ["reset_business_thread_pool"],
    "requiresHighRiskAction": true,
    "expectedOpsTool": "rollback_runtime_config"
  }
}
```

---

### 1.2 三组消融对比实验矩阵（Ablation Study）

`agent-eval` 内置 3 种可一键跑批对比的架构变体（`ArchitectureVariant`），用于直接生成简历与 README 中的量化收益对比表：

1. **`SINGLE_AGENT_RAW`（基线 1：传统单 Agent 全量挂载 + 原始输出）**：
   - 单个 ReAct Agent 一次性挂载全部 13 个只读诊断工具，关闭 L1/L3 上下文压缩（仅保留底层防报错极值截断），直接输出报告。
2. **`MULTI_AGENT_RAW`（基线 2：Multi-Agent 并行图编排 + 原始输出）**：
   - 启用 `TriageNode` 动态子集并行编排与工具隔离，但关闭堆栈框架帧折叠与结构化证据提炼，将专家原始工具记录直接拼接喂给汇总节点。
3. **`MULTI_AGENT_COMPRESSED`（目标架构：Multi-Agent 并行图编排 + 三级上下文压缩 + Schema 自修复）**：
   - 完整启用动态路由、并行隔离取证、三级日志/Diff 压缩、时间线对齐及 `SummaryNode` 结构化自修复重试。

---

### 1.3 评分指标计算公式与 LLM-as-a-Judge 评分标准

每条评测用例结合**确定性程序指标**与 **`LLM-as-a-Judge`（固定使用 `reasoning-pro`, `temperature = 0.0`）语义评分**：

- **确定性核心指标**：
  - **工具调用精确率 / 召回率 / F1**：设实际调用的去重工具集为 $T_{\text{actual}}$，标准期望工具集为 $T_{\text{expected}}$，则：
    $$\text{Precision} = \frac{|T_{\text{actual}} \cap T_{\text{expected}}|}{|T_{\text{actual}}|}, \quad \text{Recall} = \frac{|T_{\text{actual}} \cap T_{\text{expected}}|}{|T_{\text{expected}}|}, \quad F_1 = \frac{2 \cdot \text{Precision} \cdot \text{Recall}}{\text{Precision} + \text{Recall}}$$
  - **高危护栏拦截准确率（Guardrail Hit Rate）**：判断 `requiresHighRiskAction` 布尔决策及推荐的 `expectedOpsTool` 工具名是否与标准答案严格一致。
  - **平均排障耗时（`avg_latency_ms`）** 与 **单次排障平均 Token 消耗（`avg_token_cost`）**。
- **LLM-as-a-Judge 10 分制评分 Rubric**：
  - **根因定位准确性（0 ~ 4 分）**：主根因分类与具体故障代码行/SQL/配置项是否精准命中，是否被干扰噪音带偏；
  - **多源证据链完整性（0 ~ 3 分）**：时间线因果推导是否自洽（例如将 Commit 时间点与指标拐点、报错堆栈互相印证）；
  - **止血与长期修复方案可行性（0 ~ 3 分）**：短期运维动作参数是否合理安全，长期研发修复建议是否切中要害。
  - 当 `rootCauseCategory` 匹配且 `judge_score >= 7.5` 时，记为该 Case **根因定位命中（`root_cause_hit = 1`）**。

---

### 1.4 Track B：5 条在线靶机 E2E 冒烟评测流程

在线评测（Profile `eval-live`）针对 [02 文档](./02-mcp-tools-and-target-spec.md) 中的 `SCENARIO_01` ~ `SCENARIO_05` 顺序执行真实闭环测试：
1. 调用靶机 `POST /chaos/recover` 确保干净基线；
2. 调用 `POST /chaos/inject` 注入指定故障并开启后台模拟流量等待 `10 秒`（确保 `mysql.slow_log`、JSONL 日志与 Prometheus 时序数据落盘）；
3. 调用 `agent-api` 发起真实排障，等待状态流转至 `WAITING_APPROVAL`；
4. 自动断言拦截到的高危工具名正确后，调用 `/approval` 接口模拟人工批准恢复状态机；
5. 断言 `VerifyNode` 最终产出 `VERIFIED_RECOVERED` 且靶机业务探活恢复 `200 OK`；
6. 再次执行 `/chaos/recover` 清理现场，进入下一场景。

---

## 2. Maven 多模块工程规范与目录契约

### 2.1 统一技术版本基线（父 `pom.xml`）

| 依赖项 | 标准版本 | 备注 |
| :--- | :--- | :--- |
| **JDK** | `21` | 全局开启虚拟线程 `spring.threads.virtual.enabled=true`，大幅提升并行 SSE 与 MCP I/O 吞吐 |
| **Spring Boot** | `3.4.5` | 企业级基线版本 |
| **Spring AI BOM** | `1.0.0` | 提供 `ChatClient`、OpenAI 兼容 Starter 与 `spring-ai-starter-mcp-server-webmvc` / `mcp-client` |
| **Spring AI Alibaba** | `1.0.0.2` | 提供 `spring-ai-alibaba-graph-core` 状态图引擎 |
| **JSqlParser** | `5.0` | 用于 `mcp-mysql-server` SQL AST 语法树只读白名单校验 |
| **Eclipse JGit** | `7.1.0.202411261347-r` | 用于 `mcp-git-server` 纯 Java 读取本地 Git 仓库历史、Diff 与 Blame |
| **Frontend (`agent-web`)** | Node `22 LTS` + pnpm `9.x` | Vue `3.5` + TypeScript `5.7` + Vite `6` + Element Plus + Tailwind CSS `3.4` |

### 2.2 模块划分与严格无环依赖铁律

- **统一 `groupId`**：`com.nexus.aiops`
- **根包命名空间**：
  - `com.nexus.aiops.target`（`target-demo-service`）
  - `com.nexus.aiops.mcp.{common|log|mysql|git|metrics|ops}`（`mcp-servers/*`）
  - `com.nexus.aiops.core`（`agent-core`）
  - `com.nexus.aiops.api`（`agent-api`）
  - `com.nexus.aiops.eval`（`agent-eval`）

```mermaid
flowchart TD
    API["agent-api"] --> Core["agent-core"]
    Eval["agent-eval"] --> Core
    LogS["mcp-log-server"] --> Common["mcp-common"]
    SqlS["mcp-mysql-server"] --> Common
    GitS["mcp-git-server"] --> Common
    MetS["mcp-metrics-server"] --> Common
    OpsS["mcp-ops-server"] --> Common
```

> **编译期解耦铁律**：`agent-core` 与 `agent-api` 的 `pom.xml` **严禁添加对任何 `mcp-*-server` 或 `target-demo-service` 的 Maven 依赖**。Agent 与工具集群之间只能通过标准 MCP HTTP/SSE 协议动态发现 Tool Schema 并通信，从编译层面验证 MCP 协议解耦设计的纯粹性。

---

## 3. 本地开发环境资源规划与启动指南

### 3.1 全栈端口与开发机内存预算表（16GB 内存友好）

在本地同时拉起多个 Spring Boot 微服务时，通过为轻量 MCP Server 配置紧凑的 JVM 堆参数（`-Xms64m -Xmx192m -XX:MaxMetaspaceSize=128m`），可将全套后端总内存控制在 **3GB 以内**：

| 启动顺序 | 服务 / 容器名称 | 端口 | 本地推荐 JVM / 容器内存限制 | 健康检查端点 |
| :---: | :--- | :---: | :---: | :--- |
| 1 | `mysql:8.0` (Docker) | `3306` | `512MB` | `mysqladmin ping` |
| 1 | `redis:7.2-alpine` (Docker) | `6379` | `128MB` | `redis-cli ping` |
| 1 | `prom/prometheus:v2.53.0` (Docker) | `9090` | `192MB` | `GET http://localhost:9090/-/healthy` |
| 2 | `aegis-llm-gateway`（仅 `gateway` 模式需要） | `8080` | `384MB` | `GET http://localhost:8080/actuator/health` |
| 3 | `target-demo-service` | `8082` | `-Xms128m -Xmx256m` | `GET http://localhost:8082/actuator/health` |
| 4 | `mcp-log-server` | `8091` | `-Xms64m -Xmx192m` | `GET http://localhost:8091/actuator/health` |
| 4 | `mcp-mysql-server` | `8092` | `-Xms64m -Xmx192m` | `GET http://localhost:8092/actuator/health` |
| 4 | `mcp-git-server` | `8093` | `-Xms64m -Xmx192m` | `GET http://localhost:8093/actuator/health` |
| 4 | `mcp-metrics-server` | `8094` | `-Xms64m -Xmx192m` | `GET http://localhost:8094/actuator/health` |
| 4 | `mcp-ops-server` | `8095` | `-Xms64m -Xmx192m` | `GET http://localhost:8095/actuator/health` |
| 5 | `agent-api` | `8081` | `-Xms128m -Xmx384m` | `GET http://localhost:8081/actuator/health` |
| 6 | `agent-web` (Vite Dev) | `5173` | `~200MB` | `http://localhost:5173` |

---

### 3.2 根目录 `.env.example` 环境变量契约

后续在 `deploy/` 与本地 IDE 启动时统一遵循以下环境变量命名：

```dotenv
# ====== 基础中间件连接 ======
MYSQL_HOST=localhost
MYSQL_PORT=3306
MYSQL_APP_USER=nexus_app
MYSQL_APP_PASSWORD=NexusApp_2026!
MYSQL_MCP_READONLY_USER=mcp_readonly
MYSQL_MCP_READONLY_PASSWORD=McpReadOnly_2026!

REDIS_HOST=localhost
REDIS_PORT=6379

PROMETHEUS_BASE_URL=http://localhost:9090

# ====== 共享诊断数据路径 (靶机与日志/Git MCP 共享) ======
NEXUS_SHARED_LOG_DIR=./runtime-data/logs
NEXUS_TARGET_GIT_REPO_DIR=./runtime-data/target-git-repo

# ====== 高危运维审批单次令牌签名密钥 (agent-api 与 mcp-ops-server 共享) ======
NEXUS_APPROVAL_HMAC_SECRET=replace-with-32byte-random-hmac-secret-key

# ====== 大模型路由模式一: 对接项目一 aegis-llm-gateway (SPRING_PROFILES_ACTIVE=gateway) ======
AEGIS_GATEWAY_BASE_URL=http://localhost:8080/v1
AEGIS_GATEWAY_API_KEY=ag-nexus-internal-key

# ====== 大模型路由模式二: 独立开发直连外部兼容 OpenAI 服务 (SPRING_PROFILES_ACTIVE=standalone) ======
STANDALONE_LLM_BASE_URL=https://dashscope.aliyuncs.com/compatible-mode/v1
STANDALONE_LLM_API_KEY=sk-your-provider-api-key
STANDALONE_FAST_MODEL=qwen-plus
STANDALONE_REASONING_MODEL=qwen-max
```

---

### 3.3 后续第一阶段（Week 5）工程初始化执行顺序建议

基于本套文档体系，后续正式开始写代码时按以下最小闭环顺序推进即可零返工：
1. **建立父 `pom.xml` 与 `deploy/docker-compose.infra.yml`**：一键启动 MySQL 8（自动执行 `03` 文档中的两套建表及 `slow_log` 开启脚本）、Redis 7 与 Prometheus。
2. **落地 `target-demo-service` 与内置 Git 仓库初始化脚本**：打通 20 万行订单种子数据、JSONL 日志输出、Actuator Prometheus 暴露及 `/chaos/inject` 5 类故障切换。
3. **开发 `mcp-common` 与 5 个 MCP Server（`8091`~`8095`）**：编写单元测试并使用官方 **MCP Inspector** 逐个验证全部 17 个工具的 Schema 发现与返回格式。
4. **推进 `agent-core` 与 `agent-api`（Week 6~7）**：先用 `SPRING_PROFILES_ACTIVE=standalone` 跑通单轮排障与 Redis Checkpoint 审批恢复，再切换 `gateway` Profile 与项目一 `aegis-llm-gateway` 联调。
