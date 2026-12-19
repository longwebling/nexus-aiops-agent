export type Tone = 'neutral' | 'brand' | 'success' | 'warning' | 'danger'

export interface LabelMeta {
  text: string
  tone: Tone
}

export function sessionStatusLabel(status?: string | null): LabelMeta {
  switch (status) {
    case 'RUNNING':
      return { text: '排查中', tone: 'brand' }
    case 'WAITING_APPROVAL':
      return { text: '待审批', tone: 'warning' }
    case 'EXECUTING_OPS':
      return { text: '执行修复中', tone: 'brand' }
    case 'VERIFYING':
      return { text: '复检中', tone: 'brand' }
    case 'COMPLETED':
      return { text: '已完成', tone: 'success' }
    case 'FAILED':
      return { text: '失败', tone: 'danger' }
    default:
      return { text: status || '未知状态', tone: 'neutral' }
  }
}

export function verdictLabel(verdict?: string | null): LabelMeta {
  switch (verdict) {
    case 'VERIFIED_RECOVERED':
      return { text: '已恢复', tone: 'success' }
    case 'PARTIALLY_RECOVERED':
      return { text: '部分恢复', tone: 'warning' }
    case 'STILL_ABNORMAL':
      return { text: '仍异常', tone: 'danger' }
    case 'SKIPPED':
      return { text: '未执行修复', tone: 'neutral' }
    case null:
    case undefined:
    case '':
      return { text: '待复检', tone: 'neutral' }
    default:
      return { text: verdict, tone: 'neutral' }
  }
}

export function categoryLabel(category?: string | null): LabelMeta {
  switch (category) {
    case 'SLOW_SQL':
      return { text: '慢 SQL', tone: 'neutral' }
    case 'CODE_BUG_COMMIT':
      return { text: '代码缺陷', tone: 'neutral' }
    case 'THREAD_POOL_EXHAUSTION':
      return { text: '线程池耗尽', tone: 'neutral' }
    case 'BAD_CONFIG':
      return { text: '错误配置', tone: 'neutral' }
    case 'LLM_GATEWAY_FAULT':
      return { text: 'AI 网关故障', tone: 'neutral' }
    case 'COMPOUND_FAULT':
      return { text: '复合故障', tone: 'neutral' }
    case 'UNKNOWN':
      return { text: '未知根因', tone: 'neutral' }
    case null:
    case undefined:
    case '':
      return { text: '待归因', tone: 'neutral' }
    default:
      return { text: category, tone: 'neutral' }
  }
}

export function triggerSourceLabel(source?: string | null): LabelMeta {
  switch (source) {
    case 'MANUAL':
      return { text: '手动发起', tone: 'neutral' }
    case 'ALERT_WEBHOOK':
      return { text: '告警触发', tone: 'neutral' }
    case 'EVAL_RUNNER':
      return { text: '自动评测', tone: 'neutral' }
    default:
      return { text: source || '—', tone: 'neutral' }
  }
}

export function decisionLabel(decision?: string | null): LabelMeta {
  switch (decision) {
    case 'PENDING':
      return { text: '待审批', tone: 'warning' }
    case 'APPROVED':
      return { text: '已批准', tone: 'success' }
    case 'REJECTED':
      return { text: '已拒绝', tone: 'danger' }
    case 'EXPIRED':
      return { text: '已过期', tone: 'neutral' }
    default:
      return { text: decision || '—', tone: 'neutral' }
  }
}

export function riskLabel(riskLevel?: string | null): LabelMeta {
  const upper = (riskLevel ?? '').toUpperCase()
  if (upper.includes('HIGH')) return { text: '高风险', tone: 'danger' }
  if (upper.includes('MEDIUM')) return { text: '中风险', tone: 'warning' }
  return { text: '低风险', tone: 'neutral' }
}

export function branchStatusLabel(status?: string | null): LabelMeta {
  switch (status) {
    case 'IDLE':
      return { text: '待命', tone: 'neutral' }
    case 'SKIPPED':
      return { text: '未启用', tone: 'neutral' }
    case 'RUNNING':
      return { text: '取证中', tone: 'brand' }
    case 'COMPLETED':
      return { text: '已完成', tone: 'success' }
    case 'FAILED':
      return { text: '异常', tone: 'danger' }
    default:
      return { text: status || '待命', tone: 'neutral' }
  }
}

export function toolStatusLabel(status?: string | null): LabelMeta {
  switch (status) {
    case 'RUNNING':
      return { text: '执行中', tone: 'brand' }
    case 'SUCCESS':
      return { text: '成功', tone: 'success' }
    case 'DUPLICATE_BLOCKED':
      return { text: '重复拦截', tone: 'warning' }
    case 'VALIDATION_RETRY':
      return { text: '参数重试', tone: 'warning' }
    case 'FAILED':
      return { text: '失败', tone: 'danger' }
    default:
      return { text: status || '—', tone: 'neutral' }
  }
}

export function severityLabel(severity?: string | null): LabelMeta {
  switch ((severity ?? '').toUpperCase()) {
    case 'P0':
      return { text: 'P0 紧急', tone: 'danger' }
    case 'P1':
      return { text: 'P1 严重', tone: 'warning' }
    default:
      return { text: severity || '普通', tone: 'neutral' }
  }
}

export function sourceLabel(source?: string | null): LabelMeta {
  switch ((source ?? '').toUpperCase()) {
    case 'LOG':
    case 'LOGS':
      return { text: '日志', tone: 'neutral' }
    case 'SQL':
    case 'MYSQL':
    case 'DB':
      return { text: '数据库', tone: 'neutral' }
    case 'GIT':
    case 'CODE':
      return { text: '代码变更', tone: 'neutral' }
    case 'METRICS':
    case 'METRIC':
      return { text: '指标', tone: 'neutral' }
    default:
      return { text: source || '未知', tone: 'neutral' }
  }
}

export function eventTypeLabel(eventType?: string | null): LabelMeta {
  switch (eventType) {
    case 'SESSION_STARTED':
      return { text: '会话开始', tone: 'neutral' }
    case 'TRIAGE_COMPLETED':
      return { text: '分诊完成', tone: 'brand' }
    case 'AGENT_NODE_STARTED':
      return { text: '节点启动', tone: 'neutral' }
    case 'MCP_TOOL_CALLED':
      return { text: '调用工具', tone: 'neutral' }
    case 'MCP_TOOL_RESULT':
      return { text: '工具返回', tone: 'neutral' }
    case 'EVIDENCE_MERGED':
      return { text: '证据汇聚', tone: 'brand' }
    case 'APPROVAL_REQUIRED':
      return { text: '请求审批', tone: 'warning' }
    case 'APPROVAL_DECIDED':
      return { text: '审批完成', tone: 'success' }
    case 'REMEDIATION_VERIFIED':
      return { text: '修复复检', tone: 'success' }
    case 'REPORT_COMPLETED':
      return { text: '报告生成', tone: 'success' }
    case 'SESSION_FAILED':
      return { text: '会话失败', tone: 'danger' }
    default:
      return { text: eventType || '未知事件', tone: 'neutral' }
  }
}

export function connectionLabel(state?: string | null): LabelMeta {
  switch (state) {
    case 'IDLE':
      return { text: '未连接', tone: 'neutral' }
    case 'CONNECTING':
      return { text: '连接中', tone: 'brand' }
    case 'CONNECTED':
      return { text: '实时同步中', tone: 'success' }
    case 'DISCONNECTED':
      return { text: '已断开', tone: 'warning' }
    case 'RECONNECTING':
      return { text: '重连中', tone: 'warning' }
    case 'COMPLETED':
      return { text: '已结束', tone: 'neutral' }
    case 'ERROR':
      return { text: '连接异常', tone: 'danger' }
    default:
      return { text: state || '未知', tone: 'neutral' }
  }
}

export function opsActionLabel(toolName?: string | null): string {
  if (!toolName) return '运维修复操作'
  if (toolName === 'rollback_runtime_config') return '回滚运行时配置'
  if (toolName === 'reset_business_thread_pool') return '重置业务线程池'
  if (toolName === 'switch_gateway_degrade_policy') return '切换网关降级策略'
  if (toolName === 'apply_rate_limit' || toolName.toLowerCase().includes('rate_limit')) {
    return '接口限流'
  }
  return toolName
}

export function opsParamLabel(key: string): string {
  switch (key) {
    case 'configKey':
      return '配置项'
    case 'rollbackValue':
      return '回滚值'
    case 'qpsLimit':
      return 'QPS 上限'
    case 'durationSeconds':
      return '持续时间（秒）'
    case 'newMaxPoolSize':
      return '最大线程数'
    case 'downstreamTimeoutMs':
      return '下游超时（毫秒）'
    case 'purgeQueuedTasks':
      return '清空排队任务'
    case 'policyMode':
      return '降级策略'
    case 'fallbackRouteAlias':
      return '备用路由'
    case 'targetService':
      return '目标服务'
    case 'reason':
      return '操作原因'
    default:
      return key
  }
}

export function describeOpsAction(
  toolName?: string | null,
  params?: Record<string, unknown> | null
): string {
  const base = opsActionLabel(toolName)
  if (!params || typeof params !== 'object') return base

  const p = params
  if (p.configKey !== undefined && p.rollbackValue !== undefined) {
    return `${base} ${String(p.configKey)} → ${String(p.rollbackValue)}`
  }
  const highlights: string[] = []
  if (p.newMaxPoolSize !== undefined) {
    highlights.push(`最大线程数 → ${String(p.newMaxPoolSize)}`)
  }
  if (p.policyMode !== undefined) {
    const modeText =
      p.policyMode === 'SWITCH_FALLBACK_MODEL'
        ? '切换备用路由'
        : p.policyMode === 'ENABLE_LOCAL_RULE_FALLBACK'
          ? '开启本地规则兜底'
          : String(p.policyMode)
    highlights.push(modeText)
  }
  if (p.qpsLimit !== undefined) {
    highlights.push(`QPS 上限 → ${String(p.qpsLimit)}`)
  }
  if (highlights.length === 0) {
    for (const [k, v] of Object.entries(p)) {
      if (k === 'targetService' || k === 'reason') continue
      if (v !== undefined && v !== null && v !== '') {
        highlights.push(`${opsParamLabel(k)} → ${String(v)}`)
      }
      if (highlights.length >= 2) break
    }
  }
  return highlights.length > 0 ? `${base}：${highlights.slice(0, 2).join('，')}` : base
}

export const SESSION_STATUS_OPTIONS = [
  { value: 'RUNNING', label: '排查中' },
  { value: 'WAITING_APPROVAL', label: '待审批' },
  { value: 'EXECUTING_OPS', label: '执行修复中' },
  { value: 'VERIFYING', label: '复检中' },
  { value: 'COMPLETED', label: '已完成' },
  { value: 'FAILED', label: '失败' }
] as const

export const TRIGGER_SOURCE_OPTIONS = [
  { value: 'MANUAL', label: '手动发起' },
  { value: 'ALERT_WEBHOOK', label: '告警触发' },
  { value: 'EVAL_RUNNER', label: '自动评测' }
] as const

export const CATEGORY_OPTIONS = [
  { value: 'SLOW_SQL', label: '慢 SQL' },
  { value: 'CODE_BUG_COMMIT', label: '代码缺陷' },
  { value: 'THREAD_POOL_EXHAUSTION', label: '线程池耗尽' },
  { value: 'BAD_CONFIG', label: '错误配置' },
  { value: 'LLM_GATEWAY_FAULT', label: 'AI 网关故障' },
  { value: 'COMPOUND_FAULT', label: '复合故障' },
  { value: 'UNKNOWN', label: '未知根因' }
] as const
