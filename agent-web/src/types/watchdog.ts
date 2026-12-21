export type WatchdogRuleStatus = 'OK' | 'PENDING' | 'FIRING' | 'NO_DATA'

export interface WatchdogRuleSnapshot {
  alertName: string
  displayName: string
  severity: string
  status: WatchdogRuleStatus | string
  currentValue: number
  threshold: number
  unit: string
  consecutiveBreaches: number
  requiredBreaches: number
  detail: string
}

export interface WatchdogTriggerRecord {
  alertName: string
  severity: string
  summary: string
  threadId: string
  triggeredAt: string
}

export interface WatchdogStatus {
  enabled: boolean
  autoRemediationEnabled: boolean
  autoRemediationMinConfidence: number
  autoRemediationAllowedTools: string[]
  pollIntervalMs: number
  consecutiveBreachesRequired: number
  targetService: string
  prometheusBaseUrl: string
  prometheusReachable: boolean
  lastCheckedAt: string | null
  lastTriggeredThreadId: string | null
  lastTriggeredAlertName: string | null
  lastTriggeredAt: string | null
  rules: WatchdogRuleSnapshot[]
  recentTriggers: WatchdogTriggerRecord[]
}

export interface WatchdogConfigUpdateRequest {
  enabled?: boolean
  autoRemediationEnabled?: boolean
  autoRemediationMinConfidence?: number
}

export interface WatchdogCheckResult {
  checkedAt: string
  prometheusReachable: boolean
  firingCount: number
  dispatchResult: Record<string, unknown>
  rules: WatchdogRuleSnapshot[]
}

export interface WatchdogResetResult {
  clearedCooldownKeys: number
  status: WatchdogStatus
}
