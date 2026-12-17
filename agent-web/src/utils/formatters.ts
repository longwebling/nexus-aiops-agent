export function formatTimestamp(value?: string | null): string {
  if (!value) return '—'
  const d = new Date(value)
  if (Number.isNaN(d.getTime())) return value
  return d.toLocaleString('zh-CN', {
    hour12: false,
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit'
  })
}

export function formatTimeOnly(value?: string | null): string {
  if (!value) return '—'
  const d = new Date(value)
  if (Number.isNaN(d.getTime())) return value
  return d.toLocaleTimeString('zh-CN', { hour12: false })
}

export function formatDurationMs(ms?: number | null): string {
  if (ms === null || ms === undefined || Number.isNaN(ms)) return '—'
  if (ms < 1000) return `${Math.round(ms)} ms`
  return `${(ms / 1000).toFixed(2)} s`
}

export function formatJson(val: unknown): string {
  if (val === null || val === undefined) return '{}'
  if (typeof val === 'string') {
    try {
      return JSON.stringify(JSON.parse(val), null, 2)
    } catch {
      return val
    }
  }
  try {
    return JSON.stringify(val, null, 2)
  } catch {
    return String(val)
  }
}

export function sessionStatusTagType(
  status?: string | null
): 'primary' | 'success' | 'warning' | 'danger' | 'info' {
  switch (status) {
    case 'RUNNING':
      return 'primary'
    case 'WAITING_APPROVAL':
      return 'warning'
    case 'EXECUTING_OPS':
    case 'VERIFYING':
      return 'primary'
    case 'COMPLETED':
      return 'success'
    case 'FAILED':
      return 'danger'
    default:
      return 'info'
  }
}

export function verdictTagType(
  verdict?: string | null
): 'primary' | 'success' | 'warning' | 'danger' | 'info' {
  switch (verdict) {
    case 'VERIFIED_RECOVERED':
      return 'success'
    case 'PARTIALLY_RECOVERED':
      return 'warning'
    case 'STILL_ABNORMAL':
      return 'danger'
    case 'SKIPPED':
    default:
      return 'info'
  }
}

export function categoryLabel(category?: string | null): string {
  switch (category) {
    case 'SLOW_SQL':
      return 'SLOW_SQL · 慢 SQL'
    case 'CODE_BUG_COMMIT':
      return 'CODE_BUG_COMMIT · 代码缺陷'
    case 'THREAD_POOL_EXHAUSTION':
      return 'THREAD_POOL_EXHAUSTION · 线程池耗尽'
    case 'BAD_CONFIG':
      return 'BAD_CONFIG · 错误配置'
    case 'LLM_GATEWAY_FAULT':
      return 'LLM_GATEWAY_FAULT · AI 网关故障'
    case 'COMPOUND_FAULT':
      return 'COMPOUND_FAULT · 复合故障'
    case 'UNKNOWN':
      return 'UNKNOWN · 未知根因'
    default:
      return category || '待归因'
  }
}
