import type {
  ApprovalDecidedPayload,
  ApprovalRequiredPayload,
  RootCauseReport,
  SpecialistBranchState,
  TriageDecision,
  VerificationResult
} from '@/types/incident'

export type StepState = 'done' | 'active' | 'pending' | 'skipped' | 'error'

export interface IncidentStep {
  key: 'triage' | 'evidence' | 'merge' | 'approval' | 'verify' | 'report'
  label: string
  state: StepState
}

export interface StepInputs {
  sessionStatus: string
  triageDecision: TriageDecision | null
  branchList: SpecialistBranchState[]
  evidenceMerged: unknown | null
  approvalRequired: ApprovalRequiredPayload | null
  approvalDecided: ApprovalDecidedPayload | null
  verificationResult: VerificationResult | null
  rootCauseReport: RootCauseReport | null
  isTerminal: boolean
  failureInfo: unknown | null
}

export function computeIncidentSteps(input: StepInputs): IncidentStep[] {
  const failed = input.failureInfo !== null || input.sessionStatus === 'FAILED'

  const triageDone = input.triageDecision !== null

  const activeBranches = input.branchList.filter((b) => b.status !== 'SKIPPED')
  const anyBranchStarted = input.branchList.some((b) => b.status !== 'IDLE')
  const anyBranchRunning = input.branchList.some((b) => b.status === 'RUNNING')
  const allActiveBranchesFinished =
    activeBranches.length > 0 &&
    activeBranches.every((b) => b.status === 'COMPLETED' || b.status === 'FAILED')

  const evidenceDone =
    input.evidenceMerged !== null || (anyBranchStarted && allActiveBranchesFinished)

  const mergeDone = input.evidenceMerged !== null

  const approvalSkipped =
    input.isTerminal &&
    input.sessionStatus === 'COMPLETED' &&
    input.approvalRequired === null &&
    input.approvalDecided === null
  const approvalDone = input.approvalDecided !== null
  const approvalRejected = input.approvalDecided?.decision === 'REJECTED'

  const verifyDone = input.verificationResult !== null
  const verifySkipped =
    !verifyDone &&
    input.isTerminal &&
    input.sessionStatus === 'COMPLETED' &&
    (approvalSkipped || approvalRejected)

  const reportDone = input.rootCauseReport !== null && input.isTerminal

  const steps: IncidentStep[] = [
    {
      key: 'triage',
      label: '分诊',
      state: triageDone ? 'done' : 'active'
    },
    {
      key: 'evidence',
      label: '并行取证',
      state: evidenceDone
        ? 'done'
        : anyBranchRunning || triageDone
          ? 'active'
          : 'pending'
    },
    {
      key: 'merge',
      label: '证据汇聚',
      state: mergeDone ? 'done' : evidenceDone ? 'active' : 'pending'
    },
    {
      key: 'approval',
      label: approvalSkipped ? '无需审批' : '人工审批',
      state: approvalDone
        ? 'done'
        : approvalSkipped
          ? 'skipped'
          : input.approvalRequired !== null && input.approvalDecided === null
            ? 'active'
            : 'pending'
    },
    {
      key: 'verify',
      label: '修复复检',
      state: verifyDone
        ? 'done'
        : verifySkipped
          ? 'skipped'
          : input.sessionStatus === 'EXECUTING_OPS' || input.sessionStatus === 'VERIFYING'
            ? 'active'
            : 'pending'
    },
    {
      key: 'report',
      label: '报告生成',
      state: reportDone
        ? 'done'
        : verifyDone || approvalSkipped || approvalRejected
          ? 'active'
          : 'pending'
    }
  ]

  // Ensure only one step is marked active in normal running flow (latest active wins, earlier active stays done or active)
  if (failed) {
    let errorMarked = false
    for (const step of steps) {
      if (step.state === 'done' || step.state === 'skipped') continue
      if (!errorMarked) {
        step.state = 'error'
        errorMarked = true
      } else {
        step.state = 'pending'
      }
    }
  } else {
    let foundFirstActive = false
    for (const step of steps) {
      if (step.state === 'active') {
        if (!foundFirstActive) {
          foundFirstActive = true
        } else {
          step.state = 'pending'
        }
      }
    }
  }

  return steps
}

export function getActiveStepLabel(steps: IncidentStep[]): string {
  const active = steps.find((s) => s.state === 'active')
  if (active) return active.label
  const err = steps.find((s) => s.state === 'error')
  if (err) return err.label
  return '初始化排障上下文'
}
