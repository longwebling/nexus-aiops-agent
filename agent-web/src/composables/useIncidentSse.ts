import { computed, onUnmounted, reactive, ref } from 'vue'
import { apiClient, buildApiUrl } from '@/api/client'
import type {
  ApprovalDecidedPayload,
  ApprovalRequiredPayload,
  EvidenceSource,
  IncidentSessionDetail,
  RootCauseReport,
  SessionStatus,
  SpecialistBranchState,
  SpecialistNodeName,
  SseEventType,
  SseFrame,
  StepTraceRow,
  TimelineEvent,
  ToolCallItem,
  TriageDecision,
  VerificationResult
} from '@/types/incident'

export type SseConnectionState =
  | 'IDLE'
  | 'CONNECTING'
  | 'CONNECTED'
  | 'DISCONNECTED'
  | 'RECONNECTING'
  | 'COMPLETED'
  | 'ERROR'

const SPECIALIST_META: Array<{
  nodeName: SpecialistNodeName
  source: EvidenceSource
  label: string
  mcpServer: string
}> = [
  {
    nodeName: 'LogAgentNode',
    source: 'LOG',
    label: '日志排障专家',
    mcpServer: 'mcp-log-server'
  },
  {
    nodeName: 'SqlAgentNode',
    source: 'SQL',
    label: '数据库 SQL 专家',
    mcpServer: 'mcp-mysql-server'
  },
  {
    nodeName: 'GitAgentNode',
    source: 'GIT',
    label: '代码与配置变更专家',
    mcpServer: 'mcp-git-server'
  },
  {
    nodeName: 'MetricsAgentNode',
    source: 'METRICS',
    label: '指标与网关监控专家',
    mcpServer: 'mcp-metrics-server'
  }
]

function createInitialBranches(): Record<SpecialistNodeName, SpecialistBranchState> {
  return {
    LogAgentNode: { ...SPECIALIST_META[0], status: 'IDLE', toolCalls: [] },
    SqlAgentNode: { ...SPECIALIST_META[1], status: 'IDLE', toolCalls: [] },
    GitAgentNode: { ...SPECIALIST_META[2], status: 'IDLE', toolCalls: [] },
    MetricsAgentNode: { ...SPECIALIST_META[3], status: 'IDLE', toolCalls: [] }
  }
}

function isSpecialistNode(name: string): name is SpecialistNodeName {
  return (
    name === 'LogAgentNode' ||
    name === 'SqlAgentNode' ||
    name === 'GitAgentNode' ||
    name === 'MetricsAgentNode'
  )
}

export function useIncidentSse() {
  const threadId = ref<string>('')
  const sessionTitle = ref<string>('')
  const targetService = ref<string>('target-demo-service')
  const triggerSource = ref<string>('')
  const sessionStatus = ref<SessionStatus | string>('RUNNING')
  const connectionState = ref<SseConnectionState>('IDLE')
  const connectionError = ref<string>('')
  const lastEventSeq = ref<number>(0)
  const reconnectCount = ref<number>(0)
  const deduplicatedSkipped = ref<number>(0)

  const frames = ref<SseFrame[]>([])
  const triageDecision = ref<TriageDecision | null>(null)
  const branches = reactive<Record<SpecialistNodeName, SpecialistBranchState>>(
    createInitialBranches()
  )
  const evidenceMerged = ref<{
    evidenceCount: number
    anomalySources: string[]
    alignedTimelinePreview: TimelineEvent[]
  } | null>(null)

  const approvalRequired = ref<ApprovalRequiredPayload | null>(null)
  const approvalDecided = ref<ApprovalDecidedPayload | null>(null)
  const verificationResult = ref<VerificationResult | null>(null)
  const rootCauseReport = ref<RootCauseReport | null>(null)
  const totalSteps = ref<number>(0)
  const totalTokens = ref<number>(0)
  const totalLatencyMs = ref<number>(0)
  const failureInfo = ref<{
    errorCode?: string
    errorMessage?: string
    failedAtNode?: string
  } | null>(null)

  const seenSeqs = new Set<number>()
  let abortController: AbortController | null = null
  let retryTimer: ReturnType<typeof setTimeout> | null = null
  let manualDisconnectFlag = false
  let activeConnectGeneration = 0

  const isTerminal = computed(
    () =>
      sessionStatus.value === 'COMPLETED' ||
      sessionStatus.value === 'FAILED' ||
      connectionState.value === 'COMPLETED'
  )

  const branchList = computed(() =>
    SPECIALIST_META.map((meta) => branches[meta.nodeName])
  )

  function clearRetryTimer() {
    if (retryTimer !== null) {
      clearTimeout(retryTimer)
      retryTimer = null
    }
  }

  function resetState(newThreadId = '', title = '') {
    clearRetryTimer()
    if (abortController) {
      abortController.abort()
      abortController = null
    }
    manualDisconnectFlag = false
    seenSeqs.clear()

    threadId.value = newThreadId
    sessionTitle.value = title
    targetService.value = 'target-demo-service'
    triggerSource.value = ''
    sessionStatus.value = 'RUNNING'
    connectionState.value = newThreadId ? 'CONNECTING' : 'IDLE'
    connectionError.value = ''
    lastEventSeq.value = 0
    reconnectCount.value = 0
    deduplicatedSkipped.value = 0

    frames.value = []
    triageDecision.value = null
    const fresh = createInitialBranches()
    for (const key of Object.keys(fresh) as SpecialistNodeName[]) {
      branches[key] = fresh[key]
    }
    evidenceMerged.value = null
    approvalRequired.value = null
    approvalDecided.value = null
    verificationResult.value = null
    rootCauseReport.value = null
    totalSteps.value = 0
    totalTokens.value = 0
    totalLatencyMs.value = 0
    failureInfo.value = null
  }

  function applyFrame(frame: SseFrame) {
    const seq = Number(frame.eventSeq)
    if (!Number.isFinite(seq) || seq <= 0) {
      return
    }
    if (seenSeqs.has(seq)) {
      deduplicatedSkipped.value += 1
      return
    }
    seenSeqs.add(seq)
    if (seq > lastEventSeq.value) {
      lastEventSeq.value = seq
    }

    frames.value.push(frame)
    frames.value.sort((a, b) => a.eventSeq - b.eventSeq)

    const p = frame.payload ?? {}
    switch (frame.eventType) {
      case 'SESSION_STARTED': {
        if (typeof p.title === 'string' && p.title) sessionTitle.value = p.title
        if (typeof p.triggerSource === 'string') triggerSource.value = p.triggerSource
        if (typeof p.targetService === 'string') targetService.value = p.targetService
        if (sessionStatus.value === 'IDLE') sessionStatus.value = 'RUNNING'
        break
      }

      case 'TRIAGE_COMPLETED': {
        const activeAgents = Array.isArray(p.activeAgents)
          ? (p.activeAgents as EvidenceSource[])
          : []
        const suspectEndpoints = Array.isArray(p.suspectEndpoints)
          ? (p.suspectEndpoints as string[])
          : []
        if (activeAgents.length > 0 || typeof p.hypothesis === 'string') {
          triageDecision.value = {
            severity: String(p.severity || 'P1'),
            targetService: String(p.targetService || targetService.value || 'target-demo-service'),
            suspectEndpoints,
            activeAgents,
            hypothesis: String(p.hypothesis || p.summary || ''),
            latencyMs: typeof p.latencyMs === 'number' ? p.latencyMs : undefined
          }
          targetService.value = triageDecision.value.targetService
          for (const meta of SPECIALIST_META) {
            const b = branches[meta.nodeName]
            if (activeAgents.length > 0 && !activeAgents.includes(meta.source) && b.status === 'IDLE') {
              b.status = 'SKIPPED'
            }
          }
        }
        break
      }

      case 'AGENT_NODE_STARTED': {
        const agentName = String(p.agentName || frame.agentName || '')
        if (isSpecialistNode(agentName)) {
          const b = branches[agentName]
          if (b.status === 'IDLE' || b.status === 'SKIPPED') {
            b.status = 'RUNNING'
          }
          if (typeof p.assignedMcpServer === 'string' && p.assignedMcpServer) {
            b.mcpServer = p.assignedMcpServer
          }
        }
        break
      }

      case 'MCP_TOOL_CALLED': {
        const agentName = String(p.agentName || frame.agentName || '')
        if (isSpecialistNode(agentName)) {
          const b = branches[agentName]
          b.status = 'RUNNING'
          const stepIndex = Number(p.stepIndex ?? 0)
          const toolName = String(p.toolName || 'unknown_tool')
          const callId = `${agentName}:${stepIndex}:${toolName}`
          const existing = b.toolCalls.find((c) => c.id === callId)
          if (!existing) {
            const item: ToolCallItem = {
              id: callId,
              stepIndex,
              agentName,
              mcpServer: String(p.mcpServer || b.mcpServer),
              toolName,
              toolArgs:
                p.toolArgs && typeof p.toolArgs === 'object'
                  ? (p.toolArgs as Record<string, unknown>)
                  : {},
              status: 'RUNNING',
              truncated: false,
              summary: '正在执行 MCP 工具调用...',
              latencyMs: null,
              calledAt: frame.timestamp
            }
            b.toolCalls.push(item)
            b.toolCalls.sort((a, c) => a.stepIndex - c.stepIndex)
          }
        }
        break
      }

      case 'MCP_TOOL_RESULT': {
        const agentName = String(p.agentName || frame.agentName || '')
        if (isSpecialistNode(agentName)) {
          const b = branches[agentName]
          const stepIndex = Number(p.stepIndex ?? 0)
          const toolName = String(p.toolName || 'unknown_tool')
          const callId = `${agentName}:${stepIndex}:${toolName}`
          const rawStatus =
            typeof p.status === 'string'
              ? p.status
              : p.success === false
                ? 'FAILED'
                : 'SUCCESS'
          const existing = b.toolCalls.find((c) => c.id === callId)
          if (existing) {
            existing.status = rawStatus
            existing.truncated = Boolean(p.truncated)
            existing.summary = String(p.summary ?? '')
            existing.latencyMs = typeof p.latencyMs === 'number' ? p.latencyMs : existing.latencyMs
            existing.completedAt = frame.timestamp
            if (p.toolArgs && typeof p.toolArgs === 'object' && Object.keys(existing.toolArgs).length === 0) {
              existing.toolArgs = p.toolArgs as Record<string, unknown>
            }
          } else {
            b.toolCalls.push({
              id: callId,
              stepIndex,
              agentName,
              mcpServer: String(p.mcpServer || b.mcpServer),
              toolName,
              toolArgs:
                p.toolArgs && typeof p.toolArgs === 'object'
                  ? (p.toolArgs as Record<string, unknown>)
                  : {},
              status: rawStatus,
              truncated: Boolean(p.truncated),
              summary: String(p.summary ?? ''),
              latencyMs: typeof p.latencyMs === 'number' ? p.latencyMs : null,
              completedAt: frame.timestamp
            })
            b.toolCalls.sort((a, c) => a.stepIndex - c.stepIndex)
          }
        }
        break
      }

      case 'EVIDENCE_MERGED': {
        for (const meta of SPECIALIST_META) {
          const b = branches[meta.nodeName]
          if (b.status === 'RUNNING') {
            b.status = 'COMPLETED'
          }
        }
        if (
          frame.agentName === 'EvidenceMergeNode' ||
          p.evidenceCount !== undefined ||
          Array.isArray(p.alignedTimelinePreview)
        ) {
          const prev = evidenceMerged.value
          evidenceMerged.value = {
            evidenceCount:
              p.evidenceCount !== undefined
                ? Number(p.evidenceCount)
                : (prev?.evidenceCount ?? 0),
            anomalySources: Array.isArray(p.anomalySources)
              ? (p.anomalySources as string[])
              : (prev?.anomalySources ?? []),
            alignedTimelinePreview: Array.isArray(p.alignedTimelinePreview)
              ? (p.alignedTimelinePreview as TimelineEvent[])
              : (prev?.alignedTimelinePreview ?? [])
          }
        }
        break
      }

      case 'APPROVAL_REQUIRED': {
        sessionStatus.value = 'WAITING_APPROVAL'
        const preliminary = (p.preliminaryReport as RootCauseReport | null | undefined) ?? null
        if (preliminary && !rootCauseReport.value) {
          rootCauseReport.value = preliminary
        }
        approvalRequired.value = {
          approvalId: typeof p.approvalId === 'number' ? p.approvalId : undefined,
          riskLevel: String(p.riskLevel || 'HIGH_RISK_WRITE'),
          mcpServer: String(p.mcpServer || 'mcp-ops-server'),
          toolName: String(p.toolName || preliminary?.proposedAction?.toolName || ''),
          proposedParams:
            (p.proposedParams as Record<string, unknown> | undefined) ??
            preliminary?.proposedAction?.toolArgs ??
            {},
          impactSummary: String(
            p.impactSummary || preliminary?.proposedAction?.impactSummary || ''
          ),
          preliminaryReport: preliminary
        }
        break
      }

      case 'APPROVAL_DECIDED': {
        const decision = String(p.decision || '')
        approvalDecided.value = {
          approvalId: typeof p.approvalId === 'number' ? p.approvalId : undefined,
          decision,
          approver: String(p.approver || ''),
          finalParams: (p.finalParams as Record<string, unknown> | null) ?? null,
          comment: typeof p.comment === 'string' ? p.comment : undefined
        }
        if (decision === 'APPROVED') {
          sessionStatus.value = 'EXECUTING_OPS'
        }
        break
      }

      case 'REMEDIATION_VERIFIED': {
        sessionStatus.value = 'VERIFYING'
        verificationResult.value = {
          opsExecuted: typeof p.opsExecuted === 'boolean' ? p.opsExecuted : undefined,
          verdict: String(p.verdict || 'SKIPPED'),
          probeHttpStatuses: Array.isArray(p.probeHttpStatuses)
            ? (p.probeHttpStatuses as number[])
            : [],
          probeLatenciesMs: Array.isArray(p.probeLatenciesMs)
            ? (p.probeLatenciesMs as number[])
            : [],
          beforeMetrics: (p.beforeMetrics as Record<string, unknown>) ?? {},
          afterMetrics: (p.afterMetrics as Record<string, unknown>) ?? {},
          newErrorLogCount:
            typeof p.newErrorLogCount === 'number' ? p.newErrorLogCount : undefined,
          summary: typeof p.summary === 'string' ? p.summary : undefined,
          verifiedAt: typeof p.verifiedAt === 'string' ? p.verifiedAt : frame.timestamp
        }
        break
      }

      case 'REPORT_COMPLETED': {
        for (const meta of SPECIALIST_META) {
          const b = branches[meta.nodeName]
          if (b.status === 'RUNNING') {
            b.status = 'COMPLETED'
          }
        }
        sessionStatus.value = String(p.finalStatus || 'COMPLETED')
        if (p.rootCauseReport && typeof p.rootCauseReport === 'object') {
          rootCauseReport.value = p.rootCauseReport as RootCauseReport
        }
        if (p.verificationResult && typeof p.verificationResult === 'object') {
          const vr = p.verificationResult as VerificationResult
          verificationResult.value = {
            ...(verificationResult.value ?? {}),
            ...vr
          }
        }
        if (typeof p.totalSteps === 'number') totalSteps.value = p.totalSteps
        if (typeof p.totalTokens === 'number') totalTokens.value = p.totalTokens
        if (typeof p.totalLatencyMs === 'number') totalLatencyMs.value = p.totalLatencyMs
        connectionState.value = 'COMPLETED'
        break
      }

      case 'SESSION_FAILED': {
        sessionStatus.value = 'FAILED'
        failureInfo.value = {
          errorCode: typeof p.errorCode === 'string' ? p.errorCode : 'SESSION_FAILED',
          errorMessage:
            typeof p.errorMessage === 'string'
              ? p.errorMessage
              : typeof p.summary === 'string'
                ? p.summary
                : '排障会话执行失败',
          failedAtNode: typeof p.failedAtNode === 'string' ? p.failedAtNode : undefined
        }
        connectionState.value = 'ERROR'
        break
      }
    }
  }

  function hydrateApprovalsAndAuthoritativeFields(detail: IncidentSessionDetail) {
    sessionStatus.value = detail.status
    if (detail.triage_decision) {
      triageDecision.value = detail.triage_decision
      const active = detail.triage_decision.activeAgents ?? []
      for (const meta of SPECIALIST_META) {
        if (active.length > 0 && !active.includes(meta.source)) {
          branches[meta.nodeName].status = 'SKIPPED'
        }
      }
    }
    if (detail.root_cause_report) {
      rootCauseReport.value = detail.root_cause_report
    }
    if (detail.verification_detail) {
      verificationResult.value = detail.verification_detail
    }
    totalSteps.value = detail.total_steps || totalSteps.value
    totalTokens.value = detail.total_tokens || totalTokens.value
    totalLatencyMs.value = detail.total_latency_ms || totalLatencyMs.value
    if (detail.error_message) {
      failureInfo.value = {
        errorCode: 'SESSION_FAILED',
        errorMessage: detail.error_message
      }
    }

    if (Array.isArray(detail.approvalRecords) && detail.approvalRecords.length > 0) {
      const latest = detail.approvalRecords[detail.approvalRecords.length - 1]
      const prev = approvalRequired.value
      const hasOriginalParams =
        latest.original_params && Object.keys(latest.original_params).length > 0
      approvalRequired.value = {
        approvalId: latest.id ?? prev?.approvalId,
        riskLevel: latest.risk_level || prev?.riskLevel || 'HIGH_RISK_WRITE',
        mcpServer: latest.mcp_server || prev?.mcpServer || 'mcp-ops-server',
        toolName: latest.action_type || prev?.toolName || '',
        proposedParams: hasOriginalParams
          ? (latest.original_params as Record<string, unknown>)
          : (prev?.proposedParams ?? {}),
        impactSummary: latest.impact_summary || prev?.impactSummary || '',
        preliminaryReport: detail.root_cause_report ?? prev?.preliminaryReport ?? null
      }
      if (latest.decision === 'APPROVED' || latest.decision === 'REJECTED') {
        approvalDecided.value = {
          approvalId: latest.id,
          decision: latest.decision,
          approver: latest.approver || '',
          finalParams: latest.final_params,
          comment: latest.approval_comment || undefined
        }
      }
    }
  }

  function hydrateFromDetail(detail: IncidentSessionDetail) {
    resetState(detail.thread_id, detail.title)
    sessionTitle.value = detail.title
    targetService.value = detail.target_service || 'target-demo-service'
    triggerSource.value = detail.trigger_source

    if (Array.isArray(detail.stepTraces)) {
      for (const row of detail.stepTraces) {
        const synthetic = traceRowToSseFrame(detail.thread_id, row)
        if (synthetic) {
          applyFrame(synthetic)
        }
      }
    }

    // Re-assert authoritative DB fields and enrich approval metadata after synthetic trace replay
    hydrateApprovalsAndAuthoritativeFields(detail)

    if (detail.status === 'COMPLETED') {
      connectionState.value = 'COMPLETED'
      for (const meta of SPECIALIST_META) {
        if (branches[meta.nodeName].status === 'RUNNING') {
          branches[meta.nodeName].status = 'COMPLETED'
        }
      }
    } else if (detail.status === 'FAILED') {
      connectionState.value = 'ERROR'
    } else {
      connectionState.value = 'DISCONNECTED'
    }
  }

  function traceRowToSseFrame(tid: string, row: StepTraceRow): SseFrame | null {
    const t = row.trace_type
    const agent = row.agent_name
    let eventType: SseEventType = 'MCP_TOOL_RESULT'
    if (t === 'SESSION_STARTED') eventType = 'SESSION_STARTED'
    else if (t === 'APPROVAL_REQUIRED') eventType = 'APPROVAL_REQUIRED'
    else if (t === 'APPROVAL_DECIDED') eventType = 'APPROVAL_DECIDED'
    else if (t === 'REMEDIATION_VERIFIED') eventType = 'REMEDIATION_VERIFIED'
    else if (t === 'REPORT_COMPLETED' || agent === 'FinalizeNode') eventType = 'REPORT_COMPLETED'
    else if (t === 'SESSION_FAILED') eventType = 'SESSION_FAILED'
    else if (t === 'MCP_TOOL_CALL') {
      eventType = row.tool_result_summary?.startsWith('Calling ')
        ? 'MCP_TOOL_CALLED'
        : 'MCP_TOOL_RESULT'
    } else if (agent === 'TriageNode') eventType = 'TRIAGE_COMPLETED'
    else if (agent === 'EvidenceMergeNode' || agent === 'SummaryNode') eventType = 'EVIDENCE_MERGED'
    else if (isSpecialistNode(agent)) eventType = 'AGENT_NODE_STARTED'

    return {
      eventSeq: row.event_seq,
      threadId: tid,
      eventType,
      agentName: agent,
      timestamp: row.created_at,
      payload: {
        stepIndex: row.step_index,
        agentName: agent,
        mcpServer: row.mcp_server,
        toolName: row.tool_name,
        toolArgs: row.tool_args,
        summary: row.tool_result_summary,
        truncated: Boolean(row.truncated),
        latencyMs: row.latency_ms,
        status: row.status
      }
    }
  }

  function parseSseBlock(block: string): SseFrame | null {
    const lines = block.split(/\r?\n/)
    let eventName = ''
    let eventId = ''
    const dataLines: string[] = []

    for (const line of lines) {
      if (!line || line.startsWith(':')) continue
      const colonIdx = line.indexOf(':')
      const field = colonIdx === -1 ? line : line.slice(0, colonIdx)
      let value = colonIdx === -1 ? '' : line.slice(colonIdx + 1)
      if (value.startsWith(' ')) value = value.slice(1)

      if (field === 'event') eventName = value
      else if (field === 'id') eventId = value
      else if (field === 'data') dataLines.push(value)
    }

    if (dataLines.length === 0) return null
    const rawData = dataLines.join('\n')
    try {
      const parsed = JSON.parse(rawData) as Partial<SseFrame>
      const eventSeq = Number(parsed.eventSeq ?? eventId ?? 0)
      if (!eventSeq) return null
      return {
        eventSeq,
        threadId: parsed.threadId || threadId.value,
        eventType: (parsed.eventType || eventName || 'SESSION_STARTED') as SseEventType,
        agentName: parsed.agentName || 'Orchestrator',
        timestamp: parsed.timestamp || new Date().toISOString(),
        payload: (parsed.payload as Record<string, unknown>) ?? {}
      }
    } catch {
      return null
    }
  }

  async function openStream(targetThreadId: string, isReconnect = false) {
    clearRetryTimer()
    if (abortController) {
      abortController.abort()
      abortController = null
    }
    manualDisconnectFlag = false
    const myGen = ++activeConnectGeneration
    abortController = new AbortController()

    connectionState.value = isReconnect ? 'RECONNECTING' : 'CONNECTING'
    connectionError.value = ''

    const sinceSeq = lastEventSeq.value
    const querySuffix = sinceSeq > 0 ? `?lastEventId=${sinceSeq}` : ''
    const url = buildApiUrl(`/api/v1/incidents/${encodeURIComponent(targetThreadId)}/stream${querySuffix}`)

    const headers: Record<string, string> = {
      Accept: 'text/event-stream',
      'Cache-Control': 'no-cache'
    }
    if (sinceSeq > 0) {
      headers['Last-Event-ID'] = String(sinceSeq)
    }

    try {
      const response = await fetch(url, {
        method: 'GET',
        headers,
        signal: abortController.signal
      })

      if (!response.ok || !response.body) {
        throw new Error(`SSE HTTP ${response.status} ${response.statusText}`)
      }

      if (myGen !== activeConnectGeneration) return
      connectionState.value = 'CONNECTED'

      const reader = response.body.getReader()
      const decoder = new TextDecoder('utf-8')
      let buffer = ''

      while (true) {
        const { value, done } = await reader.read()
        if (done) break
        if (myGen !== activeConnectGeneration) return

        buffer += decoder.decode(value, { stream: true })
        buffer = buffer.replace(/\r\n/g, '\n')

        let delimiterIdx = buffer.indexOf('\n\n')
        while (delimiterIdx !== -1) {
          const block = buffer.slice(0, delimiterIdx)
          buffer = buffer.slice(delimiterIdx + 2)
          if (block.trim().length > 0) {
            const frame = parseSseBlock(block)
            if (frame) {
              applyFrame(frame)
            }
          }
          delimiterIdx = buffer.indexOf('\n\n')
        }
      }

      if (buffer.trim().length > 0) {
        const frame = parseSseBlock(buffer)
        if (frame) applyFrame(frame)
      }

      if (myGen !== activeConnectGeneration) return

      if (sessionStatus.value === 'COMPLETED') {
        connectionState.value = 'COMPLETED'
      } else if (sessionStatus.value === 'FAILED') {
        connectionState.value = 'ERROR'
      } else if (!manualDisconnectFlag) {
        // Stream ended (e.g. 5-min SseEmitter timeout while WAITING_APPROVAL or still RUNNING) -> auto reconnect with Last-Event-ID
        scheduleReconnect(targetThreadId)
      } else {
        connectionState.value = 'DISCONNECTED'
      }
    } catch (err) {
      if (myGen !== activeConnectGeneration) return
      if (err instanceof DOMException && err.name === 'AbortError') {
        if (manualDisconnectFlag) {
          connectionState.value = 'DISCONNECTED'
        }
        return
      }
      connectionError.value = err instanceof Error ? err.message : 'SSE connection failed'
      if (!manualDisconnectFlag && !isTerminal.value) {
        scheduleReconnect(targetThreadId)
      } else {
        connectionState.value = 'ERROR'
      }
    }
  }

  function scheduleReconnect(targetThreadId: string) {
    clearRetryTimer()
    const delayMs = Math.min(8000, 1500 * Math.pow(1.4, Math.min(reconnectCount.value, 4)))
    connectionState.value = 'RECONNECTING'
    retryTimer = setTimeout(() => {
      if (!manualDisconnectFlag && threadId.value === targetThreadId && !isTerminal.value) {
        reconnectCount.value += 1
        void openStream(targetThreadId, true)
      }
    }, delayMs)
  }

  function connect(targetThreadId: string, title = '') {
    resetState(targetThreadId, title)
    void openStream(targetThreadId, false)
  }

  async function attachExisting(targetThreadId: string) {
    const detail = await apiClient.getIncidentDetail(targetThreadId)
    hydrateFromDetail(detail)
    if (detail.status !== 'COMPLETED' && detail.status !== 'FAILED') {
      void openStream(targetThreadId, lastEventSeq.value > 0)
    }
    return detail
  }

  function disconnect() {
    manualDisconnectFlag = true
    clearRetryTimer()
    activeConnectGeneration += 1
    if (abortController) {
      abortController.abort()
      abortController = null
    }
    if (connectionState.value !== 'COMPLETED') {
      connectionState.value = 'DISCONNECTED'
    }
  }

  function reconnect() {
    if (!threadId.value) return
    reconnectCount.value += 1
    void openStream(threadId.value, true)
  }

  async function refreshFromApi() {
    if (!threadId.value) return
    const detail = await apiClient.getIncidentDetail(threadId.value)
    if (Array.isArray(detail.stepTraces)) {
      for (const row of detail.stepTraces) {
        const synthetic = traceRowToSseFrame(detail.thread_id, row)
        if (synthetic) applyFrame(synthetic)
      }
    }
    hydrateApprovalsAndAuthoritativeFields(detail)
    if (detail.status === 'COMPLETED') {
      connectionState.value = 'COMPLETED'
      for (const meta of SPECIALIST_META) {
        if (branches[meta.nodeName].status === 'RUNNING') {
          branches[meta.nodeName].status = 'COMPLETED'
        }
      }
    } else if (detail.status === 'FAILED') {
      connectionState.value = 'ERROR'
    }
  }

  onUnmounted(() => {
    disconnect()
  })

  return {
    threadId,
    sessionTitle,
    targetService,
    triggerSource,
    sessionStatus,
    connectionState,
    connectionError,
    lastEventSeq,
    reconnectCount,
    deduplicatedSkipped,
    frames,
    triageDecision,
    branches,
    branchList,
    evidenceMerged,
    approvalRequired,
    approvalDecided,
    verificationResult,
    rootCauseReport,
    totalSteps,
    totalTokens,
    totalLatencyMs,
    failureInfo,
    isTerminal,
    connect,
    attachExisting,
    disconnect,
    reconnect,
    refreshFromApi,
    resetState
  }
}
