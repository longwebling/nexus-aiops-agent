export type FaultScenarioCode =
  | 'SCENARIO_01_SLOW_SQL'
  | 'SCENARIO_02_PROMO_NPE_COMMIT'
  | 'SCENARIO_03_ASYNC_POOL_EXHAUSTED'
  | 'SCENARIO_04_COMPOUND_CONFIG_AND_SQL'
  | 'SCENARIO_05_GATEWAY_RATE_LIMIT'

export type SessionStatus =
  | 'RUNNING'
  | 'WAITING_APPROVAL'
  | 'EXECUTING_OPS'
  | 'VERIFYING'
  | 'COMPLETED'
  | 'FAILED'

export type TriggerSource = 'MANUAL' | 'ALERT_WEBHOOK' | 'EVAL_RUNNER'

export type EvidenceSource = 'LOG' | 'SQL' | 'GIT' | 'METRICS'

export type RootCauseCategory =
  | 'SLOW_SQL'
  | 'CODE_BUG_COMMIT'
  | 'THREAD_POOL_EXHAUSTION'
  | 'BAD_CONFIG'
  | 'LLM_GATEWAY_FAULT'
  | 'COMPOUND_FAULT'
  | 'UNKNOWN'

export type VerificationVerdict =
  | 'SKIPPED'
  | 'VERIFIED_RECOVERED'
  | 'PARTIALLY_RECOVERED'
  | 'STILL_ABNORMAL'

export type ApprovalDecisionStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXPIRED'

export type SseEventType =
  | 'SESSION_STARTED'
  | 'TRIAGE_COMPLETED'
  | 'AGENT_NODE_STARTED'
  | 'MCP_TOOL_CALLED'
  | 'MCP_TOOL_RESULT'
  | 'EVIDENCE_MERGED'
  | 'APPROVAL_REQUIRED'
  | 'APPROVAL_DECIDED'
  | 'REMEDIATION_VERIFIED'
  | 'REPORT_COMPLETED'
  | 'SESSION_FAILED'

export type SpecialistNodeName =
  | 'LogAgentNode'
  | 'SqlAgentNode'
  | 'GitAgentNode'
  | 'MetricsAgentNode'

export interface ApiResponse<T> {
  code: number
  message: string
  data: T
  timestamp: string
}

export interface ThreadPoolStatus {
  poolName: string
  activeThreads: number
  maxThreads: number
  queuedTasks: number
}

export interface RateLimitEntry {
  qpsLimit: number
  expiresAt: string
}

export interface ChaosStatus {
  activeScenarios: string[]
  configs: Record<string, string>
  rateLimits: Record<string, RateLimitEntry>
  autoTrafficEnabled: boolean
  threadPool: ThreadPoolStatus
  checkedAt: string
}

export interface InvestigationStartResponse {
  threadId: string
  status: SessionStatus | string
  streamUrl: string
  createdAt: string
}

export interface DemoChaosInjectRequest {
  scenarioCode: FaultScenarioCode
  autoTraffic: boolean
  autoInvestigate: boolean
}

export interface DemoChaosInjectResponse {
  chaosStatus: ChaosStatus
  investigation?: InvestigationStartResponse
}

export interface InvestigateRequest {
  title?: string
  query: string
  targetService?: string
  lookbackMinutes?: number
}

export interface TimelineEvent {
  timestamp: string
  source: string
  description: string
}

export interface ProposedOpsAction {
  mcpServer: string
  toolName: string
  toolArgs: Record<string, unknown>
  riskLevel: string
  impactSummary: string
}

export interface RootCauseReport {
  rootCauseCategory: RootCauseCategory | string
  summaryTitle: string
  rootCauseDetail: string
  overallConfidence: number
  affectedService: string
  alignedTimeline: TimelineEvent[]
  manualAdviceList: string[]
  requiresHighRiskAction: boolean
  proposedAction: ProposedOpsAction | null
}

export interface TriageDecision {
  severity: string
  targetService: string
  suspectEndpoints: string[]
  activeAgents: EvidenceSource[]
  hypothesis: string
  latencyMs?: number
}

export interface VerificationResult {
  opsExecuted?: boolean
  verdict: VerificationVerdict | string
  probeHttpStatuses?: number[]
  probeLatenciesMs?: number[]
  beforeMetrics?: Record<string, unknown>
  afterMetrics?: Record<string, unknown>
  newErrorLogCount?: number
  summary?: string
  verifiedAt?: string
}

export interface ApprovalRequiredPayload {
  approvalId?: number
  riskLevel: string
  mcpServer: string
  toolName: string
  proposedParams: Record<string, unknown>
  impactSummary: string
  preliminaryReport?: RootCauseReport | null
}

export interface ApprovalDecidedPayload {
  approvalId?: number
  decision: 'APPROVED' | 'REJECTED' | string
  approver: string
  finalParams?: Record<string, unknown> | null
  comment?: string
}

export interface ApprovalRequest {
  approvalId?: number
  decision: 'APPROVED' | 'REJECTED'
  approver: string
  comment?: string
  modifiedParams?: Record<string, unknown>
}

export interface ApprovalResponse {
  threadId: string
  previousStatus: string
  currentStatus: string
  resumedFromCheckpoint: boolean
}

export interface SseFrame {
  eventSeq: number
  threadId: string
  eventType: SseEventType
  agentName: string
  timestamp: string
  payload: Record<string, unknown>
}

export interface ToolCallItem {
  id: string
  stepIndex: number
  agentName: string
  mcpServer: string
  toolName: string
  toolArgs: Record<string, unknown>
  status: 'RUNNING' | 'SUCCESS' | 'DUPLICATE_BLOCKED' | 'VALIDATION_RETRY' | 'FAILED' | string
  truncated: boolean
  summary: string
  latencyMs: number | null
  calledAt?: string
  completedAt?: string
}

export interface SpecialistBranchState {
  nodeName: SpecialistNodeName
  source: EvidenceSource
  label: string
  mcpServer: string
  status: 'IDLE' | 'SKIPPED' | 'RUNNING' | 'COMPLETED' | 'FAILED'
  toolCalls: ToolCallItem[]
}

export interface IncidentSessionSummary {
  id: number
  thread_id: string
  title: string
  trigger_source: TriggerSource | string
  target_service: string
  status: SessionStatus | string
  root_cause_category: RootCauseCategory | string | null
  verification_verdict: VerificationVerdict | string | null
  total_steps: number
  total_tokens: number
  total_latency_ms: number
  created_at: string
  updated_at: string
}

export interface IncidentPagedResponse {
  page: number
  size: number
  total: number
  items: IncidentSessionSummary[]
}

export interface StepTraceRow {
  event_seq: number
  agent_name: string
  step_index: number
  trace_type: string
  model_alias: string | null
  mcp_server: string | null
  tool_name: string | null
  tool_args: Record<string, unknown> | null
  tool_result_summary: string | null
  truncated: number | boolean
  tokens_used: number
  latency_ms: number
  status: string
  created_at: string
}

export interface ApprovalRecordRow {
  id: number
  thread_id: string
  mcp_server: string
  action_type: string
  original_params: Record<string, unknown> | null
  final_params: Record<string, unknown> | null
  risk_level: string
  impact_summary: string
  decision: ApprovalDecisionStatus | string
  approver: string | null
  approval_comment: string | null
  execution_result: Record<string, unknown> | null
  created_at: string
  decided_at: string | null
  executed_at: string | null
}

export interface IncidentSessionDetail extends IncidentSessionSummary {
  alert_fingerprint: string | null
  raw_query: string
  alert_payload: Record<string, unknown> | null
  triage_decision: TriageDecision | null
  root_cause_report: RootCauseReport | null
  verification_detail: VerificationResult | null
  error_message: string | null
  stepTraces: StepTraceRow[]
  approvalRecords?: ApprovalRecordRow[]
}

export interface ScenarioMetadata {
  code: FaultScenarioCode
  shortName: string
  title: string
  endpoint: string
  expectedTool: string
  description: string
}

export const CHAOS_SCENARIOS: ScenarioMetadata[] = [
  {
    code: 'SCENARIO_01_SLOW_SQL',
    shortName: 'S01 慢 SQL',
    title: '慢 SQL 全表扫描 + 连接池打满',
    endpoint: '/api/orders/search',
    expectedTool: 'rollback_runtime_config',
    description: '关闭索引查询分支，buyer_phone 触发 20 万行全表扫描并拖垮 HikariCP'
  },
  {
    code: 'SCENARIO_02_PROMO_NPE_COMMIT',
    shortName: 'S02 促销 NPE',
    title: '新代码提交引发促销空指针 5xx',
    endpoint: '/api/orders/checkout',
    expectedTool: 'rollback_runtime_config',
    description: '启用 order.promo.v2.enabled，无券下单触发 PromoPriceCalculator NPE'
  },
  {
    code: 'SCENARIO_03_ASYNC_POOL_EXHAUSTED',
    shortName: 'S03 线程池打满',
    title: '下游履约超时打满异步线程池',
    endpoint: '/api/orders/fulfill-async',
    expectedTool: 'reset_business_thread_pool',
    description: '下游物流延迟 12s，打满 order-fulfill-pool 队列并抛出 RejectedExecution'
  },
  {
    code: 'SCENARIO_04_COMPOUND_CONFIG_AND_SQL',
    shortName: 'S04 复合故障',
    title: '错误分页配置叠加慢 SQL 复合雪崩',
    endpoint: '/api/orders/search',
    expectedTool: 'rollback_runtime_config',
    description: 'maxPageSize=50000 叠加 filesort 慢 SQL 与缓存 WARN 噪音干扰'
  },
  {
    code: 'SCENARIO_05_GATEWAY_RATE_LIMIT',
    shortName: 'S05 AI 网关限流',
    title: 'Aegis LLM 网关 429/504 联动故障',
    endpoint: '/api/orders/ai-risk-check',
    expectedTool: 'switch_gateway_degrade_policy',
    description: '上游 AI 网关限流/超时引发风控接口失败，需切换备用路由或本地规则降级'
  }
]
