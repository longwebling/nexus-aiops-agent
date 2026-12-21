# Nexus AIOps Agent — 基于 MCP 与 Multi-Agent 的研发/运维智能排障平台

> 面向真实线上故障排查场景的工业级多智能体协同平台：通过标准 **MCP（Model Context Protocol, HTTP/SSE）** 协议实现 **4 大只读诊断源 + 1 个受控运维执行服务** 的物理级读写分离，基于 **Spring AI Alibaba Graph** 状态机实现动态并行根因定位，并以 **Human-in-the-loop（Redis Checkpoint 断点审批 + 自动探活复检）** 守住生产变更安全底线。
>
> **上下游双模联动**：平台默认通过 `gateway` 模式将所有大模型推理统一接入上游项目一 [`aegis-llm-gateway`](../aegis-llm-gateway/README.md)（路由与取证走轻量模型 `fast-chat`，跨源根因归纳走强推理模型 `reasoning-pro`，并采集网关自身 Prometheus 指标纳入排障视野）；同时提供 `standalone` 模式支持直连任意兼容 OpenAI 协议的模型服务（通义千问 / DeepSeek 等），保障单项目独立开发与离线评测。

---

## 工程设计规格文档导航（`docs/`）

本项目采用**“门面总览 + 分层工程契约”**文档架构，编码前的所有模块边界、状态结构、工具 Schema、接口协议与完整建表 DDL 均已定稿：

| 文档编号与链接 | 对应核心模块 | 核心契约内容 |
| :--- | :--- | :--- |
| **[01 — 系统架构与 Multi-Agent 状态机规格](./docs/01-architecture-and-graph-spec.md)** | `agent-core` | 运行时拓扑、`NexusGraphState` 与并发安全 Reducer、动态子集并行流转、三级上下文压缩、防死循环护栏、Redis Checkpoint 跨重启恢复、`gateway`/`standalone` 双模路由 |
| **[02 — 5 大 MCP Server 契约与故障靶机规格](./docs/02-mcp-tools-and-target-spec.md)** | `mcp-servers/*`<br/>`target-demo-service` | 4 个只读诊断 MCP + 第 5 个高危 `mcp-ops-server` 共 **17 个标准工具**入参/出参 Schema、SQL AST 白名单与单次 `approvalToken` 验签、电商订单靶机 **5 大故障闭环矩阵** |
| **[03 — REST/SSE 接口协议与数据库 Schema](./docs/03-api-sse-and-db-schema.md)** | `agent-api`<br/>`agent-web` | 手动排障与 Alertmanager 自动接警 API、**11 类 SSE 流式事件**载荷规范（支持 `Last-Event-ID` 断点补发）、平台库（5 张表）与靶机库完整 **MySQL 8.0 DDL** |
| **[04 — 自动化评测体系与本地研发落地指南](./docs/04-evaluation-and-dev-guide.md)** | `agent-eval`<br/>`deploy/` | **40 条离线快照回放 + 5 条在线 E2E 冒烟**双轨评测、三组消融实验矩阵、LLM-as-a-Judge 评分标准、Maven 无环依赖约束、16GB 开发机轻量内存参数与启动指南 |
| **[05 — 双项目演示分镜与高频架构面试深挖指南](./docs/05-demo-and-interview-guide.md)** | 全栈联调<br/>面试交付 | **2 分钟左右分屏演示分镜脚本**（含跨重启审批与 Aegis 成本联动）+ **12 道高频架构深挖问答**（含真实联调踩坑与实测数据支撑） |

---

## 一、 项目背景与核心痛点

当线上出现接口超时、报错率飙升或慢查询告警时，研发与运维面临 4 大典型痛点：

1. **排障上下文极度割裂**：排查一个故障往往需要在日志系统、MySQL 慢查询、Git 提交记录、Prometheus 监控大盘甚至上游 AI 网关之间来回切换，平均定位耗时（MTTR）长。
2. **传统单 Agent 能力退化**：把所有排障指令和十几个诊断/运维工具塞进单个 Prompt，极易出现万字堆栈撑爆上下文、工具乱调、被历史噪音日志带偏甚至陷入死循环。
3. **工具集成碎片化且读写混杂**：每个数据源手写一套本地 Function Calling 代码，耦合度高、难以跨团队复用，且缺乏物理层面的只读诊断与高危写操作隔离。
4. **生产变更安全风险极高**：直接放任大模型执行回滚配置、下发限流、重置线程池等写操作存在巨大风险，缺乏“只读自动放行 → 高危挂起审批 → 单次受控执行 → 自动指标复检”的闭环护栏。

---

## 二、 系统核心架构与 Multi-Agent 编排流

平台采用 **Spring AI Alibaba Graph** 编排多智能体协同状态机，支持 **工作台手动提问 / 一键故障注入** 与 **Prometheus Alertmanager Webhook 自动接警** 双入口：

```mermaid
flowchart TD
    Alert["排障触发入口: 工作台手动提问 / Alertmanager Webhook 自动接警"] --> Triage["1. TriageNode (走 fast-chat 小模型): 解析时间窗与服务名, 动态勾选 1~4 个专家分支"]
    Triage --> Parallel{"动态子集并行分发 (Dynamic Fan-out)"}

    Parallel -->|"激活 LOG"| LogA["LogAgentNode -> mcp-log-server (8091, READ_ONLY)"]
    Parallel -->|"激活 SQL"| SqlA["SqlAgentNode -> mcp-mysql-server (8092, READ_ONLY)"]
    Parallel -->|"激活 GIT"| GitA["GitAgentNode -> mcp-git-server (8093, READ_ONLY)"]
    Parallel -->|"激活 METRICS"| MetA["MetricsAgentNode -> mcp-metrics-server (8094, READ_ONLY)"]

    LogA --> Merge["2. EvidenceMergeNode: 三级上下文压缩 + 多源异常时间线对齐"]
    SqlA --> Merge
    GitA --> Merge
    MetA --> Merge

    Merge --> Summary["3. SummaryNode (走 reasoning-pro 强模型 + JSON Schema 自修复): 输出根因报告与止血提案"]
    Summary --> Check{"是否建议执行高危写操作?"}

    Check -- "仅只读诊断建议 (READ_ONLY)" --> Final["6. FinalizeNode: 审计归档 + SSE 推送最终排障报告"]
    Check -- "包含高危写操作 (HIGH_RISK_WRITE)" --> Interrupt["4. Graph Interrupt 挂起: 完整状态持久化至 Redis Checkpoint"]

    Interrupt --> Human{"运维人员在前端工作台审批 (支持参数微调)"}
    Human -- "拒绝 (REJECTED)" --> Final
    Human -- "批准 (APPROVED)" --> Exec["5a. OpsExecuteNode: 签发单次 approvalToken 调用 mcp-ops-server (8095)"]
    Exec --> Verify["5b. VerifyNode: 等待 5s 采样窗口 -> 靶机业务探活 + 指标/日志自动复检"]
    Verify --> Final
```

---

## 三、 技术栈选型与服务端口矩阵

### 3.1 技术选型基线

| 层次 | 确定技术选型 | 工程选型考量 |
| :--- | :--- | :--- |
| **后端核心框架** | **JDK 21**（开启虚拟线程）+ **Spring Boot 3.4.5** + **Spring AI 1.0.0** | 全 Java 企业级技术栈，虚拟线程天然契合并行 MCP HTTP/SSE I/O 密集型编排 |
| **工具协议层** | **Spring AI MCP（HTTP/SSE WebMVC）** | 5 个 MCP Server 独立进程部署，实现工具动态发现、物理级读写隔离与零侵入扩展 |
| **多智能体编排** | **Spring AI Alibaba Graph 1.0.x** | 原生支持动态并行分支（Fan-out/Fan-in）、自定义 Reducer、Checkpoint 持久化与 `Interrupt` 人工中断恢复 |
| **诊断数据源与存储** | **MySQL 8.0** + **Redis 7.2** + **Prometheus v2.53** + **JGit** + **JSONL 滚动日志** | 轻量高真组合：开启 `mysql.slow_log` 表输出免文件耦合，用轻量 Prometheus 支持真实时序查询，免去笨重的 Elasticsearch |
| **大模型路由底座** | **`aegis-llm-gateway`**（`gateway` 模式）/ OpenAI 兼容直连（`standalone` 模式） | 按节点分级路由（`fast-chat` + `reasoning-pro`），透传 `X-Thread-Id` 与 `X-Agent-Node` 实现端到端 Token 成本追踪 |
| **自动化评测** | **`agent-eval`**（40 条离线快照回放 + 5 条在线 E2E + **LLM-as-a-Judge**） | 离线快照消除时间窗抖动保障消融实验 100% 可复现，在线冒烟验证全栈真实闭环 |
| **排障工作台前端** | **Vue 3.5 + TypeScript + Vite 6 + Element Plus + Tailwind CSS** | 实时渲染并行专家步骤流、MCP 工具入参/出参抽屉、高危审批卡片与复检对比报告 |

### 3.2 服务端口分配矩阵

| 服务 / 组件名称 | 默认端口 | 权限 / 角色说明 |
| :--- | :---: | :--- |
| `aegis-llm-gateway`（上游项目一） | `8080` / `5173` | OpenAI 兼容统一模型网关（`:8080`）+ 实时可观测控制台（`:5173`）+ `/admin/metrics/*` 遥测 |
| **`agent-api`**（内嵌 `agent-core`） | `8081` | 排障平台主后端（REST API、Alertmanager Webhook、SSE 实时流、审批恢复、评测与网关观测接口） |
| **`target-demo-service`** | `8082` | 电商订单履约故障靶机（20 万行订单表、5 类混沌故障注入 `/chaos/*`、受控修复 `/ops/*`） |
| **`mcp-log-server`** | `8091` | `READ_ONLY` — JSONL 结构化日志检索、TraceId 串联与框架堆栈折叠（3 Tools） |
| **`mcp-mysql-server`** | `8092` | `READ_ONLY` — `mcp_readonly` 只读账号 + JSqlParser AST 校验 + 慢日志/`EXPLAIN`（4 Tools） |
| **`mcp-git-server`** | `8093` | `READ_ONLY` — 基于 Eclipse JGit 的近期 Commit 检索、Diff 裁剪与源码行号 Blame（3 Tools） |
| **`mcp-metrics-server`** | `8094` | `READ_ONLY` — 查询 Prometheus 中靶机 RED/JVM/线程池指标及 `aegis-llm-gateway` 实时遥测（3 Tools） |
| **`mcp-ops-server`** | `8095` | `HIGH_RISK_WRITE` — 动态配置回滚、接口限流、线程池重置、网关降级（4 Tools，强制单次令牌验签） |
| **`agent-web`** | `5174` | Vue 3 可视化排障与一键故障演练工作台（自动避让项目一控制台 `5173`） |
| MySQL / Redis / Prometheus | `13306` / `16379` / `9090` | 本项目独立基础设施容器组（自动避让项目一 `3306` / `6379`） |

---

## 四、 核心功能与 5 大闭环故障演练矩阵

### 4.1 核心功能清单

| 模块 | 优先级 | 功能描述 |
| :--- | :---: | :--- |
| **电商订单故障靶机** | P0 | `target-demo-service` 内置 20 万行订单数据与自动背景流量，提供 4 类单机/复合故障 + 1 类 AI 网关联动故障的一键注入与受控修复接口 |
| **4+1 标准 MCP 集群** | P0 | 基于 Spring AI MCP HTTP/SSE 独立封装 4 个只读诊断服务与 1 个高危运维服务（共 **17 个标准工具**），客户端动态注册发现 |
| **动态并行图编排** | P0 | `TriageNode` 动态勾选 1~4 个专家并行取证，`EvidenceMergeNode` 时间线对齐，`SummaryNode` 交叉归纳，全流程 11 类 SSE 事件实时推送 |
| **AI 网关双模分级路由** | P0 | `TriageNode` 与取证循环调用 `fast-chat`，`SummaryNode` 与评测裁判调用 `reasoning-pro`，支持 `gateway` 与 `standalone` 一键切换 |
| **Human-in-the-loop 闭环** | P1 | 高危动作触发 Graph `Interrupt` 并将 `NexusGraphState` 存入 Redis Checkpoint；人工批准（支持微调参数）后签发单次 `approvalToken` 执行并自动进入 `VerifyNode` 探活复检 |
| **三级上下文压缩与防失控** | P1 | 服务端框架栈折叠去重 → 客户端 `4000 chars` 硬截断 → 汇总前结构化 `DiagnosticEvidence` 提炼；单专家 4 步/全局 16 步上限 + 重复工具指纹阻断 + JSON Schema 2 次自修复 |
| **双轨自动化评测体系** | P1 | 40 条离线快照回放对比 `单 Agent` vs `Multi-Agent` 及 `上下文压缩前后` 的准确率、工具 F1、耗时与 Token 成本，配 5 条真实靶机端到端冒烟 |

### 4.2 5 大标准故障演练闭环场景

详见 [02 — MCP 工具契约与故障靶机规格](./docs/02-mcp-tools-and-target-spec.md)：
1. **`SCENARIO_01_SLOW_SQL`（慢 SQL 索引失效）**：无索引字段模糊查询引发 20 万行全表扫描（`type=ALL`）并打满 HikariCP 连接池 → 审批回滚至索引查询开关 / 接口限流 → 复检 P99 回落 `< 100ms`。
2. **`SCENARIO_02_PROMO_NPE_COMMIT`（近期错误代码提交）**：新上线促销计价 Commit 未判空引发 `/checkout` 500 激增 → 日志行号 + JGit `blame` 精准锁定责任提交 → 审批关闭 `order.promo.v2.enabled` 开关 → 复检 5xx 归零。
3. **`SCENARIO_03_ASYNC_POOL_EXHAUSTED`（下游超时拖垮线程池）**：物流接口慢响应打满 `order-fulfill-pool` 触发 `RejectedExecutionException` → 排除 DB/Git 嫌疑后审批动态扩容线程池并收紧下游超时阈值 → 复检拒绝计数归零。
4. **`SCENARIO_04_COMPOUND_CONFIG_AND_SQL`（错误配置叠加慢排序复合故障）**：超大分页配置提交叠加 `Using filesort` 慢查询（混入无关 `WARN` 噪音日志）→ 多源时间线对齐定位复合根因 → 审批回滚 `maxPageSize=100` → 复检内存与延迟恢复。
5. **`SCENARIO_05_GATEWAY_RATE_LIMIT`（AI 网关限流/超时跨项目故障）**：订单智能风控接口报错，靶机 DB/JVM 均正常 → 拉取 `aegis-llm-gateway` Prometheus 指标锁定网关 `429`/`504` → 审批切换备用模型路由或开启本地风控规则降级 → 复检下单恢复。

---

## 五、 5 大核心技术难点设计摘要

1. **MCP 协议物理级读写分离与双重安全校验**（详见 [02 文档 §1~§2](./docs/02-mcp-tools-and-target-spec.md)）
   - `agent-core` 在编译期零依赖任何 MCP Server 实现模块；诊断节点与 `SummaryNode` 绝不挂载 `mcp-ops-server` 可执行回调，且 `mcp-ops-server` 强制校验绑定参数哈希的一次性 HMAC `approvalToken`；`mcp-mysql-server` 采用 `mcp_readonly` 最小权限账号 + **JSqlParser AST 白名单**双重防注入。
2. **Multi-Agent 动态子集并行与无冲突状态合并**（详见 [01 文档 §2~§3](./docs/01-architecture-and-graph-spec.md)）
   - 各专家节点仅写入 `NexusGraphState` 中专属隔离证据槽位（`AppendStrategy`），步数与 Token 通过 `SumStrategy` 原子累加，彻底避免 Fan-out 并发写覆盖，并在 `EvidenceMergeNode` 基于 `firstAnomalyTime` 自动对齐跨源事件时间轴。
3. **Human-in-the-loop 跨重启恢复与单次受控复检**（详见 [01 文档 §5](./docs/01-architecture-and-graph-spec.md)）
   - 审批挂起时将完整状态序列化存入 Redis（`nexus:graph:ckpt:{threadId}`）并配合分布式审批防重锁，**即使挂起期间 `agent-api` 服务重启亦可无损恢复执行**；执行后强制经过 `VerifyNode` 等待 `5s` 采集窗口完成业务探活与指标对比，且严禁自动触发二次写操作防失控。
4. **三级上下文工程与结构化自修复**（详见 [01 文档 §4](./docs/01-architecture-and-graph-spec.md)）
   - 通过“服务端堆栈框架帧折叠与同指纹聚合 → 客户端 `4000 chars` 头尾保留截断 → 汇总前结构化 `DiagnosticEvidence` 提炼”三级流水线大幅压缩无效 Token；配合 `(toolName, argsSha256)` 重复调用阻断与 `SummaryNode` 最多 2 次 JSON Schema 校验报错回传自修复，保障高可靠结构化输出。
5. **双轨评测驱动优化（Evaluation-Driven Development）**（详见 [04 文档 §1](./docs/04-evaluation-and-dev-guide.md)）
   - 以 `ReplayMcpClient` 驱动 40 条涵盖单根因、复合根因、强噪音干扰与网关联动的离线快照集，零抖动量化对比 `SINGLE_AGENT_RAW`、`MULTI_AGENT_RAW` 与 `MULTI_AGENT_COMPRESSED` 三组消融实验，辅以 5 条真实靶机 E2E 冒烟验证。

---

## 六、 工程目录结构规划（Maven 多模块）

```text
nexus-aiops-agent/
├── README.md                                  # 项目架构总览、端口矩阵与研发路线图
├── docs/                                      # 工程级技术规格说明书 (编码契约基准)
│   ├── 01-architecture-and-graph-spec.md      # 状态机编排、GraphState、护栏与双模网关设计
│   ├── 02-mcp-tools-and-target-spec.md        # 5 大 MCP (17 工具) Schema 与故障靶机闭环设计
│   ├── 03-api-sse-and-db-schema.md            # REST API、11 类 SSE 协议与完整 MySQL 8.0 DDL
│   ├── 04-evaluation-and-dev-guide.md         # 双轨自动化评测方案、依赖规范与本地启动指南
│   └── 05-demo-and-interview-guide.md         # 2 分钟双项目演示分镜脚本与 12 道高频架构深挖问答
├── pom.xml                                    # 父 POM (JDK 21 / Spring Boot 3.4.5 / Spring AI 1.0.0)
├── deploy/                                    # 容器编排与初始化资产
│   ├── docker-compose.infra.yml               # 本地开发基础设施 (MySQL 8 + Redis 7 + Prometheus)
│   ├── docker-compose.full.yml                # 双项目全栈一键演示编排 (联调 aegis-llm-gateway)
│   ├── Dockerfile.java                        # 轻量化 JRE 21 微服务统一容器镜像
│   ├── start-local-demo.ps1 / stop-local-demo.ps1 # 本地 16GB 友好一键启停脚本 (gateway/standalone)
│   ├── mysql/init/                            # nexus_aiops_db (5 表) + nexus_target_db + slow_log 初始化脚本
│   ├── prometheus/prometheus.yml              # 5s 粒度抓取靶机与 AI 网关 Actuator 指标配置
│   └── git-fixtures/                          # 靶机内置模拟 Git 仓库历史与故障 Commit 种子脚本
├── target-demo-service/                       # 电商订单故障靶机微服务 (Port 8082)
├── mcp-servers/                               # 标准化 HTTP/SSE MCP Server 集群
│   ├── mcp-common/                            # 统一响应信封 McpToolEnvelope、堆栈折叠器与令牌验签工具
│   ├── mcp-log-server/                        # 日志检索 MCP (Port 8091, READ_ONLY)
│   ├── mcp-mysql-server/                      # 数据库诊断 MCP (Port 8092, READ_ONLY, AST 校验)
│   ├── mcp-git-server/                        # 代码变更追踪 MCP (Port 8093, READ_ONLY, JGit)
│   ├── mcp-metrics-server/                    # 时序指标诊断 MCP (Port 8094, READ_ONLY, Prometheus)
│   └── mcp-ops-server/                        # 受控高危运维 MCP (Port 8095, HIGH_RISK_WRITE, 令牌鉴权)
├── agent-core/                                # Multi-Agent 编排核心 (编译期零依赖 mcp-servers 实现)
│   ├── state/                                 # NexusGraphState、并发安全 Reducer 与 Redis Checkpoint 存储
│   ├── nodes/                                 # Triage / 4 专家节点 / EvidenceMerge / Summary / OpsExecute / Verify
│   ├── guardrail/                             # 步数熔断、重复调用指纹阻断、单次审批令牌签发
│   ├── context/                               # 工具输出截断、时间线对齐与 JSON Schema 自修复重试
│   └── llm/                                   # gateway / standalone 双模分级路由客户端与追踪 Header 注入
├── agent-api/                                 # 对外主服务入口 (Port 8081: REST + Webhook + SSE + 审批恢复)
├── agent-eval/                                # 双轨自动化评测模块 (40 离线快照 + 5 在线 E2E + Judge 报表)
└── agent-web/                                 # Vue 3 + TS + Element Plus + Tailwind 排障工作台 (Port 5173)
```

---

## 七、 核心数据库表概览（5 + 2 张表）

完整字段类型、联合索引与只读账号授权脚本见 [03 — REST/SSE 接口协议与数据库 Schema](./docs/03-api-sse-and-db-schema.md)：

- **平台核心库 `nexus_aiops_db`（5 张表）**：
  1. **`incident_session`（排障主会话表）**：记录触发来源、告警指纹、`triage_decision`、会话状态机（`RUNNING` / `WAITING_APPROVAL` / `EXECUTING_OPS` / `VERIFYING` / `COMPLETED` / `FAILED`）、结构化根因报告、`verification_verdict`、总耗时与总 Token。
  2. **`agent_step_trace`（节点与工具调用审计轨迹表）**：记录递增 `event_seq`（支撑 SSE `Last-Event-ID` 断点续传）、执行节点、模型别名、MCP 工具入参/摘要、截断标志及单步耗时。
  3. **`approval_record`（高危运维审批工单表）**：记录 AI 原始建议参数 `original_params`、人工微调后参数 `final_params`、风险说明、审批决策（`PENDING` / `APPROVED` / `REJECTED` / `EXPIRED`）与执行回执。
  4. **`eval_run_report`（自动化评测批次汇总表）**：记录对比架构变体、根因准确率、工具调用 Precision/Recall/F1、高危拦截率、Judge 均分、平均耗时与平均 Token 成本。
  5. **`eval_case_result`（评测单条用例得分明细表）**：记录每条 Case 的预测根因、工具集合命中明细与 Judge 评语，支撑细粒度 Badcase 归因。
- **故障靶机库 `nexus_target_db`（2 张表）**：
  - `t_order`（20 万行订单主表，刻意区分有索引列 `user_id` 与无索引列 `buyer_phone`）与 `t_order_item`，配合 `mysql.slow_log` 表级慢日志输出与 `mcp_readonly` 最小权限账号。

---

## 八、 Week 5 ~ Week 10 研发推进清单（Checklist）

### Week 5：基础设施、电商订单靶机与 4+1 MCP Server 集群
- [x] 初始化 Maven 多模块父工程与 `deploy/docker-compose.infra.yml`（一键就绪 MySQL 8 `slow_log`、Redis 7 与 Prometheus）
- [x] 完成 `target-demo-service`（20 万订单种子数据、JSONL 结构化日志、内置 Git 缺陷提交仓库、5 类 `/chaos/*` 故障注入与 `/ops/*` 受控恢复接口）
- [x] 完成 `mcp-common`、4 个只读诊断 MCP（`8091`~`8094`）及高危 `mcp-ops-server`（`8095`），通过 MCP Inspector 与集成测试验证全部 **17 个工具**动态发现与安全拦截

### Week 6：Multi-Agent 动态并行图编排与双模网关对接
- [x] 实现 `NexusGraphState`、隔离槽位并发合并 Reducer 与 `Triage → 动态 1~4 路专家并行 → EvidenceMerge → Summary` 核心工作流
- [x] 打通 `agent-api` 的手动提问、Alertmanager Webhook 防抖接警及 11 类 SSE 实时事件流推送（含 `Last-Event-ID` 续传）
- [x] 完成 `standalone` 直连模式与 `gateway`（对接项目一 `aegis-llm-gateway` `fast-chat` / `reasoning-pro` + 追踪 Header 透传）双模式联调

### Week 7：Human-in-the-loop 闭环复检、上下文工程与前端工作台
- [x] 实现高危动作 Graph `Interrupt` + Redis Checkpoint 持久化 + 分布式审批锁 + 单次 HMAC `approvalToken` 签发 + `OpsExecuteNode` & `VerifyNode` 自动探活复检
- [x] 落地三级上下文压缩、单专家 4 步/全局 16 步熔断、重复调用指纹阻断与 `SummaryNode` JSON Schema 2 次自修复重试
- [x] 构建 `agent-web`（Vue 3 + Element Plus + Tailwind CSS）：支持一键故障演练、并行排查步骤流可视化、参数可编辑审批弹窗与闭环对比报告

### Week 8：双轨自动化评测与消融实验迭代
- [x] 构造 40 条覆盖单根因、复合故障、强噪音干扰与网关联动的离线快照评测集
- [x] 完成 `agent-eval` 离线回放与 5 条在线靶机 E2E 冒烟跑批，产出 `单/多 Agent` 与 `上下文压缩前后` 量化消融对比报告

### Week 9 ~ Week 10：双项目全栈联调、演示交付与面试收尾
- [x] 编写 `deploy/docker-compose.full.yml` 与 `deploy/start-local-demo.ps1` 一键拉起全栈环境，直连 `aegis-llm-gateway:8080` 验证跨项目故障（`SCENARIO_05`）、`X-Trace-Id` 链路聚合、成本精准对账与网关实时遥测
- [x] 将真实 DeepSeek 消融对比表与双项目实测数据回填至 README，沉淀 2 分钟端到端演示分镜脚本与 12 道高频架构深挖问答（[05 文档](./docs/05-demo-and-interview-guide.md)；演示视频可按分镜脚本直接录屏嵌入）

---

## 九、 真实量化评测与双项目联调实测数据

### 9.1 Track A：架构消融实验真实跑批对比（DeepSeek `deepseek-flash` + `deepseek-v4-pro`）

基于 `agent-eval` 40 条分层离线快照评测集（以下为 8 条四类均衡分层抽样 × 3 变体 = 24 次真实推理 + 24 次 `temperature=0.0` Judge 评分实测数据，支持 `--eval.limit=40` 一键全量复现）：

| 架构变体 | 根因准确率 | 工具调用 F1 | 高危拦截命中率 | Judge 均分 (/10) | 平均 Token 消耗 | 高噪场景平均 Token (`NOISE_INTERFERENCE`) |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| `SINGLE_AGENT_RAW`（单 Agent 原始基线） | 87.50% | 52.29% | 50.00% | 8.79 | 44,984 | 80,380（Judge 8.00） |
| `MULTI_AGENT_RAW`（无压缩多 Agent 基线） | 100.00% | 47.27% | 50.00% | 9.00 | 74,878 | 166,464（Judge 8.00） |
| **`MULTI_AGENT_COMPRESSED`（生产架构）** | **87.50%** | **50.50%** | **62.50%** | **9.00** | **23,102** | **26,177（Judge 8.75）** |

- **显著抑制多 Agent 上下文膨胀**：三级上下文压缩将平均单次排障 Token 较无压缩多 Agent 降低 **69.1%**、较传统单 Agent 降低 **48.6%**；在 180 帧冗余框架堆栈 + 大量噪音日志干扰下，Token 降幅高达 **84.3%**（较单 Agent 降 **67.4%**），同时 Judge 评分反升至最高（`8.75 / 10`）。
- **网关联动与高危护栏领先**：`MULTI_AGENT_COMPRESSED` 高危拦截命中率达三组最高（**62.50%**），在 `GATEWAY_FAULT` 类别达成 **100% 准确率、62.50% 工具 F1、10.00/10 Judge、19,194 平均 Token**（较单 Agent 降低 **70.7%**）。

### 9.2 Track B：真实双项目全栈联调实测（直连 `aegis-llm-gateway:8080`）

| 实测场景 | 运行模式 | 根因定位 & 护栏 | 复检结论 & Judge | 跨项目观测与成本对账 |
| :--- | :---: | :--- | :--- | :--- |
| **`SCENARIO_02_PROMO_NPE_COMMIT`** | `standalone` | `CODE_BUG_COMMIT` / `rollback_runtime_config` (命中) | **`VERIFIED_RECOVERED`** / **10.00/10** | 29,724 Tokens，77.3s 自动完成注入→排障→审批→复检→恢复 |
| **`SCENARIO_05_GATEWAY_RATE_LIMIT`** | **`gateway`（直连 Aegis）** | `LLM_GATEWAY_FAULT` / `switch_gateway_degrade_policy` (命中) | **`VERIFIED_RECOVERED`**（首轮） / **10.00/10**（加 `X-Aegis-No-Cache` 后） | 共 11 次网关调用（10 `fast-chat` + 1 `reasoning-pro`），双项目 Token **100% 精确对账**（`35,130` / `38,750`），单次排障成本 **`$0.009982 ~ $0.011229`**，实测触发 Aegis 首字前无感 Failover |

### 9.3 一键启动与全量评测复现命令

```powershell
# 1. 打包全量后端（12 模块）
mvn clean package -DskipTests

# 2. 启动基础设施容器 (MySQL:13306 / Redis:16379 / Prometheus:9090)
docker compose -f deploy/docker-compose.infra.yml up -d

# 3a. 本地一键启动全套后端（gateway 模式直连项目一 aegis-llm-gateway:8080）
.\deploy\start-local-demo.ps1 -Profile gateway -GatewayApiKey sk-aegis-dev-123456 -EnableTargetLiveGatewayCall

# 3b. 或 Docker Compose 全栈一键拉起（含 agent-web:5174）
docker compose -f deploy/docker-compose.full.yml --env-file .env up -d --build

# 4. 一键运行 40×3 全量架构消融评测（写入 MySQL 并导出 Markdown 报告）
java -jar agent-eval/target/agent-eval-0.1.0-SNAPSHOT.jar --spring.profiles.active=standalone --eval.enabled=true --eval.mode=offline --eval.limit=40 --eval.concurrency=4
```

---

## 十、 验收标准（简历与演示交付标准）

- [x] **并行精准定位**：向靶机一键注入故障后，系统动态并行调用多个只读 MCP 工具，输出时间线对齐的结构化根因报告。
- [x] **跨重启审批与复检闭环**：触发高危止血提案时自动挂起并落盘 Redis Checkpoint；**实测杀停并重启 `agent-api` 后**点击批准，仍无损恢复完成 `mcp-ops-server` 单次 HMAC 令牌受控执行并经 `VerifyNode` 探活确认恢复。
- [x] **双项目可观测联动**：注入 `SCENARIO_05_GATEWAY_RATE_LIMIT` 时结合 Prometheus 与 `aegis-llm-gateway` 实时遥测锁定网关限流并执行降级；通过 `X-Trace-Id: {threadId}:{agentNode}` 与 `GET /api/v1/gateway/observability?threadId=...` 实现双项目分级路由链路、TTFT 与 Token 成本 100% 精确对账。
- [x] **可复现量化评测收益**：拥有 40 条离线评测集与三组架构消融实测跑批数据（Token 降幅 48.6%~84.3%、高危拦截与 Judge 全面领先），可直接支撑简历量化成果与技术深挖。
