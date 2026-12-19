import type { ApprovalRequiredPayload, IncidentSessionDetail } from '@/types/incident'

export const CONFIG_KEY_OPTIONS = [
  'order.search.useIndexedQuery',
  'order.promo.v2.enabled',
  'order.search.maxPageSize',
  'order.fulfill.downstreamTimeoutMs',
  'order.ai.policyMode',
  'order.ai.fallbackRoute'
] as const

export const NUMERIC_KEYS = new Set([
  'qpsLimit',
  'durationSeconds',
  'newMaxPoolSize',
  'downstreamTimeoutMs'
])

export const BOOLEAN_KEYS = new Set(['purgeQueuedTasks'])

export function coerceParamValue(key: string, val: unknown): unknown {
  if (NUMERIC_KEYS.has(key)) {
    const n = Number(val)
    if (Number.isFinite(n)) return n
    if (key === 'qpsLimit') return 50
    if (key === 'durationSeconds') return 600
    if (key === 'newMaxPoolSize') return 16
    if (key === 'downstreamTimeoutMs') return 1500
  }
  if (BOOLEAN_KEYS.has(key)) {
    if (typeof val === 'boolean') return val
    return String(val).toLowerCase() !== 'false'
  }
  if (val === null || val === undefined) return ''
  if (typeof val === 'object') return JSON.stringify(val)
  return String(val)
}

export function numericBounds(key: string): { min: number; max: number } {
  switch (key) {
    case 'qpsLimit':
      return { min: 1, max: 5000 }
    case 'newMaxPoolSize':
      return { min: 4, max: 128 }
    case 'downstreamTimeoutMs':
      return { min: 100, max: 60000 }
    case 'durationSeconds':
      return { min: 10, max: 86400 }
    default:
      return { min: 0, max: 1000000 }
  }
}

export function paramHint(key: string): string {
  switch (key) {
    case 'qpsLimit':
      return '范围 1 ~ 5000'
    case 'newMaxPoolSize':
      return '范围 4 ~ 128'
    case 'downstreamTimeoutMs':
      return '单位：毫秒'
    case 'durationSeconds':
      return '单位：秒'
    case 'rollbackValue':
      return '如 true / false / 100'
    default:
      return ''
  }
}

export function deriveApprovalPayload(
  detail: IncidentSessionDetail | null
): ApprovalRequiredPayload | null {
  if (!detail) return null
  const pendingRec =
    detail.approvalRecords?.find((r) => r.decision === 'PENDING') ??
    detail.approvalRecords?.[0]
  if (pendingRec) {
    return {
      approvalId: pendingRec.id,
      riskLevel: pendingRec.risk_level,
      mcpServer: pendingRec.mcp_server,
      toolName: pendingRec.action_type,
      proposedParams: pendingRec.original_params ?? {},
      impactSummary: pendingRec.impact_summary,
      preliminaryReport: detail.root_cause_report
    }
  }
  if (detail.root_cause_report?.requiresHighRiskAction && detail.root_cause_report.proposedAction) {
    const act = detail.root_cause_report.proposedAction
    return {
      riskLevel: act.riskLevel,
      mcpServer: act.mcpServer,
      toolName: act.toolName,
      proposedParams: act.toolArgs,
      impactSummary: act.impactSummary,
      preliminaryReport: detail.root_cause_report
    }
  }
  return null
}
