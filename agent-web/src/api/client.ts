import type {
  ApiResponse,
  ApprovalRequest,
  ApprovalResponse,
  ChaosStatus,
  DemoChaosInjectRequest,
  DemoChaosInjectResponse,
  IncidentPagedResponse,
  IncidentSessionDetail,
  InvestigateRequest,
  InvestigationStartResponse
} from '@/types/incident'
import type { EvalReportDetail, EvalReportPagedResponse } from '@/types/eval'
import type {
  WatchdogCheckResult,
  WatchdogConfigUpdateRequest,
  WatchdogResetResult,
  WatchdogStatus
} from '@/types/watchdog'

export class ApiRequestError extends Error {
  readonly status: number
  readonly code: number

  constructor(status: number, code: number, message: string) {
    super(message)
    this.name = 'ApiRequestError'
    this.status = status
    this.code = code
  }
}

export function getApiBaseUrl(): string {
  const raw = import.meta.env.VITE_API_BASE_URL
  if (!raw) return ''
  return raw.endsWith('/') ? raw.slice(0, -1) : raw
}

export function buildApiUrl(path: string): string {
  const base = getApiBaseUrl()
  const normalizedPath = path.startsWith('/') ? path : `/${path}`
  return `${base}${normalizedPath}`
}

async function requestJson<T>(path: string, init?: RequestInit): Promise<T> {
  const url = buildApiUrl(path)
  const response = await fetch(url, {
    ...init,
    headers: {
      Accept: 'application/json',
      ...(init?.body ? { 'Content-Type': 'application/json' } : {}),
      ...(init?.headers ?? {})
    }
  })

  let parsed: ApiResponse<T> | null = null
  const text = await response.text()
  if (text) {
    try {
      parsed = JSON.parse(text) as ApiResponse<T>
    } catch {
      // Non-JSON response fallback
    }
  }

  if (!response.ok) {
    const code = parsed?.code ?? response.status
    const message = parsed?.message || response.statusText || `HTTP ${response.status}`
    throw new ApiRequestError(response.status, code, message)
  }

  if (!parsed) {
    throw new ApiRequestError(response.status, response.status, 'Empty response from server')
  }

  if (parsed.code >= 400) {
    throw new ApiRequestError(response.status, parsed.code, parsed.message || 'Request failed')
  }

  return parsed.data
}

export const apiClient = {
  injectChaos(req: DemoChaosInjectRequest): Promise<DemoChaosInjectResponse> {
    return requestJson<DemoChaosInjectResponse>('/api/v1/demo/chaos/inject', {
      method: 'POST',
      body: JSON.stringify(req)
    })
  },

  recoverChaos(): Promise<ChaosStatus> {
    return requestJson<ChaosStatus>('/api/v1/demo/chaos/recover', {
      method: 'POST'
    })
  },

  getChaosStatus(): Promise<ChaosStatus> {
    return requestJson<ChaosStatus>('/api/v1/demo/chaos/status', {
      method: 'GET'
    })
  },

  startInvestigation(req: InvestigateRequest): Promise<InvestigationStartResponse> {
    return requestJson<InvestigationStartResponse>('/api/v1/incidents/investigate', {
      method: 'POST',
      body: JSON.stringify(req)
    })
  },

  listIncidents(params: {
    status?: string
    triggerSource?: string
    category?: string
    page?: number
    size?: number
  }): Promise<IncidentPagedResponse> {
    const query = new URLSearchParams()
    if (params.status) query.set('status', params.status)
    if (params.triggerSource) query.set('triggerSource', params.triggerSource)
    if (params.category) query.set('category', params.category)
    query.set('page', String(params.page ?? 0))
    query.set('size', String(params.size ?? 20))
    return requestJson<IncidentPagedResponse>(`/api/v1/incidents?${query.toString()}`, {
      method: 'GET'
    })
  },

  getIncidentDetail(threadId: string): Promise<IncidentSessionDetail> {
    return requestJson<IncidentSessionDetail>(`/api/v1/incidents/${encodeURIComponent(threadId)}`, {
      method: 'GET'
    })
  },

  submitApproval(threadId: string, req: ApprovalRequest): Promise<ApprovalResponse> {
    return requestJson<ApprovalResponse>(
      `/api/v1/incidents/${encodeURIComponent(threadId)}/approval`,
      {
        method: 'POST',
        body: JSON.stringify(req)
      }
    )
  },

  listEvalReports(params: {
    variant?: string
    evalMode?: string
    page?: number
    size?: number
  }): Promise<EvalReportPagedResponse> {
    const query = new URLSearchParams()
    if (params.variant) query.set('variant', params.variant)
    if (params.evalMode) query.set('evalMode', params.evalMode)
    query.set('page', String(params.page ?? 0))
    query.set('size', String(params.size ?? 20))
    return requestJson<EvalReportPagedResponse>(`/api/v1/eval/reports?${query.toString()}`, {
      method: 'GET'
    })
  },

  getEvalReportDetail(runBatchId: string): Promise<EvalReportDetail> {
    return requestJson<EvalReportDetail>(
      `/api/v1/eval/reports/${encodeURIComponent(runBatchId)}`,
      {
        method: 'GET'
      }
    )
  },

  getWatchdogStatus(): Promise<WatchdogStatus> {
    return requestJson<WatchdogStatus>('/api/v1/watchdog/status', {
      method: 'GET'
    })
  },

  updateWatchdogConfig(req: WatchdogConfigUpdateRequest): Promise<WatchdogStatus> {
    return requestJson<WatchdogStatus>('/api/v1/watchdog/config', {
      method: 'PUT',
      body: JSON.stringify(req)
    })
  },

  triggerWatchdogCheck(): Promise<WatchdogCheckResult> {
    return requestJson<WatchdogCheckResult>('/api/v1/watchdog/check-now', {
      method: 'POST'
    })
  },

  resetWatchdogCooldown(): Promise<WatchdogResetResult> {
    return requestJson<WatchdogResetResult>('/api/v1/watchdog/reset-cooldown', {
      method: 'POST'
    })
  }
}
