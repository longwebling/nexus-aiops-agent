<template>
  <!-- Load Error State -->
  <AppCard v-if="fatalError">
    <EmptyState
      :icon="IconFail"
      title="会话不存在或加载失败"
      :description="fatalError"
    >
      <template #actions>
        <el-button plain @click="router.push('/incidents')">返回列表</el-button>
        <el-button type="primary" @click="reloadCurrent">重试</el-button>
      </template>
    </EmptyState>
  </AppCard>

  <div v-else class="space-y-6">
    <!-- Page Header -->
    <PageHeader
      :title="pageTitle"
      :breadcrumbs="[
        { label: '排障会话', to: '/incidents' },
        { label: pageTitle }
      ]"
    >
      <template #badge>
        <StatusBadge :label="sessionStatusLabel(effectiveStatus)" />
      </template>

      <template #meta>
        <CopyableId v-if="currentThreadId" :value="currentThreadId" :truncate="20" />
        <span class="text-fg-subtle">·</span>
        <span class="font-mono text-xs">{{ effectiveTargetService }}</span>
        <template v-if="effectiveTriggerSource">
          <span class="text-fg-subtle">·</span>
          <span>{{ triggerSourceLabel(effectiveTriggerSource).text }}</span>
        </template>
        <template v-if="detail?.created_at">
          <span class="text-fg-subtle">·</span>
          <span class="font-mono text-xs tabular-nums">{{ formatTimestamp(detail.created_at) }}</span>
        </template>
        <template v-if="effectiveLatencyMs > 0">
          <span class="text-fg-subtle">·</span>
          <span class="tabular-nums">总耗时 {{ formatDurationMs(effectiveLatencyMs) }}</span>
        </template>
      </template>

      <template #actions>
        <el-button plain :loading="refreshing" @click="handleManualRefresh">
          <span class="inline-flex items-center gap-1.5">
            <IconRefresh v-if="!refreshing" :size="15" :stroke-width="1.75" />
            <span>刷新</span>
          </span>
        </el-button>
      </template>
    </PageHeader>

    <!-- 6-Step Progress Stepper -->
    <ProgressStepper :steps="steps" />

    <!-- Conclusion Zone (4 Mutually Exclusive States in Priority Order) -->

    <!-- A. Failed -->
    <section
      v-if="conclusionState === 'failed'"
      class="rounded-lg border border-line border-l-4 border-l-danger bg-surface p-6"
    >
      <div class="flex items-start justify-between gap-4">
        <div class="min-w-0 flex-1">
          <div class="flex items-center gap-2.5">
            <IconFail :size="20" :stroke-width="1.75" class="shrink-0 text-danger" />
            <h2 class="m-0 text-base font-semibold text-fg">排查未能完成</h2>
          </div>

          <p class="mt-3 mb-0 text-sm leading-6 text-fg-muted">
            {{ failureMessage }}
          </p>

          <div
            v-if="sse.failureInfo.value?.failedAtNode || sse.failureInfo.value?.errorCode"
            class="mt-2 font-mono text-xs text-fg-subtle"
          >
            <span v-if="sse.failureInfo.value?.failedAtNode">
              节点：{{ sse.failureInfo.value.failedAtNode }}
            </span>
            <span
              v-if="sse.failureInfo.value?.failedAtNode && sse.failureInfo.value?.errorCode"
              class="mx-2"
            >
              ·
            </span>
            <span v-if="sse.failureInfo.value?.errorCode">
              错误码：{{ sse.failureInfo.value.errorCode }}
            </span>
          </div>
        </div>

        <el-button
          type="primary"
          plain
          class="shrink-0"
          @click="retryDialogOpen = true"
        >
          重新发起排查
        </el-button>
      </div>
    </section>

    <!-- B. Waiting Approval -->
    <ApprovalBanner
      v-else-if="conclusionState === 'approval' && effectiveApprovalRequired"
      :approval-required="effectiveApprovalRequired"
      :submitting="approvalSubmit.submitting.value"
      :pending-decision="approvalSubmit.pendingDecision.value"
      :submit-error="approvalSubmit.submitError.value"
      :submit-error-title="approvalSubmit.submitErrorTitle.value"
      @approve-direct="handleApproveDirect"
      @open-params="paramsDrawerOpen = true"
      @reject="handleReject"
      @clear-error="approvalSubmit.clearError"
    />

    <!-- C. Root Cause Conclusion Card -->
    <ConclusionCard
      v-else-if="conclusionState === 'conclusion' && sse.rootCauseReport.value"
      :root-cause-report="sse.rootCauseReport.value"
      :verification-result="sse.verificationResult.value"
      :approval-required="effectiveApprovalRequired"
      :approval-decided="sse.approvalDecided.value"
      :decided-at="latestApprovalDecidedAt"
      :total-steps="effectiveTotalSteps"
      :total-tokens="effectiveTotalTokens"
      :total-latency-ms="effectiveLatencyMs"
      @view-report="switchTab('report')"
    />

    <!-- D. Running Placeholder -->
    <AppCard v-else padding="lg">
      <div class="flex min-h-[168px] flex-col items-center justify-center text-center">
        <IconRunning :size="24" :stroke-width="1.75" class="animate-spin text-brand" />
        <div class="mt-4 text-base font-semibold text-fg">
          AI 正在排查：{{ activeStepLabel }}
        </div>
        <p class="mt-2 mb-0 max-w-2xl text-[13px] leading-6 text-fg-muted">
          {{
            sse.triageDecision.value?.hypothesis
              ? `初步假设：${sse.triageDecision.value.hypothesis}`
              : '正在分析告警并规划并行取证路径…'
          }}
        </p>
      </div>
    </AppCard>

    <!-- Detail Tabs -->
    <el-tabs v-model="activeTab" @tab-change="onTabChange">
      <el-tab-pane label="根因报告" name="report">
        <RootCauseTab :root-cause-report="sse.rootCauseReport.value" />
      </el-tab-pane>

      <el-tab-pane label="修复验证" name="verify">
        <VerificationTab
          :verification-result="sse.verificationResult.value"
          :approval-decided="sse.approvalDecided.value"
          :session-status="effectiveStatus"
        />
      </el-tab-pane>

      <el-tab-pane label="排障过程" name="process">
        <ProcessTab
          :connection-state="sse.connectionState.value"
          :connection-error="sse.connectionError.value"
          :last-event-seq="sse.lastEventSeq.value"
          :reconnect-count="sse.reconnectCount.value"
          :deduplicated-skipped="sse.deduplicatedSkipped.value"
          :is-terminal="sse.isTerminal.value"
          :triage-decision="sse.triageDecision.value"
          :branch-list="sse.branchList.value"
          :evidence-merged="sse.evidenceMerged.value"
          :frames="sse.frames.value"
          @disconnect="sse.disconnect"
          @reconnect="sse.reconnect"
        />
      </el-tab-pane>

      <el-tab-pane label="审计轨迹" name="audit">
        <AuditTab :detail="detail" :loading="detailLoading" />
      </el-tab-pane>
    </el-tabs>

    <!-- Approval Parameter Editor Drawer -->
    <ApprovalParamsDrawer
      v-model="paramsDrawerOpen"
      :approval-required="effectiveApprovalRequired"
      :submitting="approvalSubmit.submitting.value"
      :submit-error="approvalSubmit.submitError.value"
      :submit-error-title="approvalSubmit.submitErrorTitle.value"
      @submit="handleApproveWithParams"
      @clear-error="approvalSubmit.clearError"
    />

    <!-- Retry Investigation Dialog -->
    <NewInvestigationDialog
      v-model="retryDialogOpen"
      :initial-query="detail?.raw_query || ''"
      :initial-title="detail?.title || ''"
      :initial-target-service="effectiveTargetService"
      @started="handleRetryStarted"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppCard from '@/components/base/AppCard.vue'
import CopyableId from '@/components/base/CopyableId.vue'
import EmptyState from '@/components/base/EmptyState.vue'
import PageHeader from '@/components/base/PageHeader.vue'
import StatusBadge from '@/components/base/StatusBadge.vue'
import ApprovalBanner from '@/components/incident/ApprovalBanner.vue'
import ApprovalParamsDrawer from '@/components/incident/ApprovalParamsDrawer.vue'
import AuditTab from '@/components/incident/AuditTab.vue'
import ConclusionCard from '@/components/incident/ConclusionCard.vue'
import ProcessTab from '@/components/incident/ProcessTab.vue'
import ProgressStepper from '@/components/incident/ProgressStepper.vue'
import RootCauseTab from '@/components/incident/RootCauseTab.vue'
import VerificationTab from '@/components/incident/VerificationTab.vue'
import NewInvestigationDialog from '@/components/shared/NewInvestigationDialog.vue'
import { apiClient } from '@/api/client'
import { getSavedApprover, useApprovalSubmit } from '@/composables/useApprovalSubmit'
import { useChaosStatus } from '@/composables/useChaosStatus'
import { useIncidentSse } from '@/composables/useIncidentSse'
import { usePendingApprovals } from '@/composables/usePendingApprovals'
import { IconFail, IconRefresh, IconRunning } from '@/design/icons'
import { sessionStatusLabel, triggerSourceLabel } from '@/design/labels'
import type { ApprovalResponse, IncidentSessionDetail } from '@/types/incident'
import { deriveApprovalPayload } from '@/utils/approval'
import { formatDurationMs, formatTimestamp } from '@/utils/formatters'
import { computeIncidentSteps, getActiveStepLabel } from '@/utils/incidentSteps'

type DetailTabName = 'report' | 'verify' | 'process' | 'audit'
const VALID_TABS: DetailTabName[] = ['report', 'verify', 'process', 'audit']

const route = useRoute()
const router = useRouter()

const sse = useIncidentSse()
const approvalSubmit = useApprovalSubmit()
const { refresh: refreshPending } = usePendingApprovals()
const { refresh: refreshChaos } = useChaosStatus()

const detail = ref<IncidentSessionDetail | null>(null)
const detailLoading = ref(false)
const refreshing = ref(false)
const fatalError = ref('')

const activeTab = ref<DetailTabName>('process')
const userSwitchedTab = ref(false)
const paramsDrawerOpen = ref(false)
const retryDialogOpen = ref(false)

const currentThreadId = computed(() => String(route.params.threadId || ''))

const pageTitle = computed(
  () => detail.value?.title || sse.sessionTitle.value || '排障会话'
)

const effectiveStatus = computed(
  () => sse.sessionStatus.value || detail.value?.status || 'RUNNING'
)

const effectiveTargetService = computed(
  () => detail.value?.target_service || sse.targetService.value || 'target-demo-service'
)

const effectiveTriggerSource = computed(
  () => detail.value?.trigger_source || sse.triggerSource.value || ''
)

const effectiveTotalSteps = computed(
  () => sse.totalSteps.value || detail.value?.total_steps || 0
)

const effectiveTotalTokens = computed(
  () => sse.totalTokens.value || detail.value?.total_tokens || 0
)

const effectiveLatencyMs = computed(
  () => sse.totalLatencyMs.value || detail.value?.total_latency_ms || 0
)

const effectiveApprovalRequired = computed(() => {
  if (sse.approvalRequired.value) return sse.approvalRequired.value
  if (effectiveStatus.value === 'WAITING_APPROVAL') {
    return deriveApprovalPayload(detail.value)
  }
  return null
})

const latestApprovalDecidedAt = computed(() => {
  const rec = detail.value?.approvalRecords?.find(
    (r) => r.decision === 'APPROVED' || r.decision === 'REJECTED'
  )
  return rec?.decided_at ?? null
})

const steps = computed(() =>
  computeIncidentSteps({
    sessionStatus: effectiveStatus.value,
    triageDecision: sse.triageDecision.value,
    branchList: sse.branchList.value,
    evidenceMerged: sse.evidenceMerged.value,
    approvalRequired: effectiveApprovalRequired.value,
    approvalDecided: sse.approvalDecided.value,
    verificationResult: sse.verificationResult.value,
    rootCauseReport: sse.rootCauseReport.value,
    isTerminal: sse.isTerminal.value,
    failureInfo: sse.failureInfo.value
  })
)

const activeStepLabel = computed(() => getActiveStepLabel(steps.value))

const conclusionState = computed<'failed' | 'approval' | 'conclusion' | 'running'>(() => {
  if (effectiveStatus.value === 'FAILED' || sse.failureInfo.value) {
    return 'failed'
  }
  const isNonTerminal =
    effectiveStatus.value !== 'COMPLETED' && effectiveStatus.value !== 'FAILED'
  if (
    effectiveApprovalRequired.value &&
    !sse.approvalDecided.value &&
    isNonTerminal
  ) {
    return 'approval'
  }
  if (sse.rootCauseReport.value) {
    return 'conclusion'
  }
  return 'running'
})

const failureMessage = computed(
  () =>
    sse.failureInfo.value?.errorMessage ||
    detail.value?.error_message ||
    '排障过程发生未预期异常，请查看「审计轨迹」定位原因。'
)

function parseTabQuery(): DetailTabName | null {
  const raw = typeof route.query.tab === 'string' ? route.query.tab : ''
  return VALID_TABS.includes(raw as DetailTabName) ? (raw as DetailTabName) : null
}

function setInitialTab() {
  const qTab = parseTabQuery()
  if (qTab) {
    activeTab.value = qTab
    userSwitchedTab.value = true
    return
  }
  userSwitchedTab.value = false
  if (sse.isTerminal.value && sse.rootCauseReport.value) {
    activeTab.value = 'report'
  } else {
    activeTab.value = 'process'
  }
}

function switchTab(tab: DetailTabName) {
  userSwitchedTab.value = true
  activeTab.value = tab
  void router.replace({ query: { ...route.query, tab } })
}

function onTabChange(name: string | number) {
  const tab = String(name) as DetailTabName
  if (!VALID_TABS.includes(tab)) return
  userSwitchedTab.value = true
  void router.replace({ query: { ...route.query, tab } })
  if (tab === 'audit' && (!detail.value || !sse.isTerminal.value)) {
    void fetchDetailSilent(currentThreadId.value)
  }
}

async function fetchDetailSilent(threadId: string) {
  if (!threadId) return
  detailLoading.value = true
  try {
    detail.value = await apiClient.getIncidentDetail(threadId)
  } catch {
    // Ignore transient errors during initial fresh stream
  } finally {
    detailLoading.value = false
  }
}

async function loadSession(threadId: string) {
  if (!threadId) return
  fatalError.value = ''
  detail.value = null
  approvalSubmit.clearError()

  const navState = window.history.state as { fresh?: boolean; title?: string } | null
  if (navState?.fresh === true) {
    const initialTitle = navState.title ?? ''
    sse.connect(threadId, initialTitle)
    try {
      window.history.replaceState({ ...navState, fresh: false }, '')
    } catch {
      // Ignore history state update failures
    }
    setInitialTab()
    void fetchDetailSilent(threadId)
    return
  }

  detailLoading.value = true
  try {
    const loaded = await sse.attachExisting(threadId)
    detail.value = loaded
    setInitialTab()
  } catch (err) {
    fatalError.value =
      err instanceof Error ? err.message : '无法加载该排障会话，请检查会话 ID 是否正确'
  } finally {
    detailLoading.value = false
  }
}

function reloadCurrent() {
  void loadSession(currentThreadId.value)
}

async function handleManualRefresh() {
  refreshing.value = true
  try {
    await Promise.allSettled([
      sse.refreshFromApi(),
      fetchDetailSilent(currentThreadId.value)
    ])
  } finally {
    refreshing.value = false
  }
}

function onApprovalSucceeded(resp: ApprovalResponse) {
  sse.sessionStatus.value = resp.currentStatus
  paramsDrawerOpen.value = false
  if (sse.connectionState.value !== 'CONNECTED' && resp.resumedFromCheckpoint) {
    sse.reconnect()
  }
  void fetchDetailSilent(currentThreadId.value)
  void refreshPending()
  void refreshChaos()
}

async function handleApproveDirect() {
  const req = effectiveApprovalRequired.value
  if (!req) return
  const resp = await approvalSubmit.submit(currentThreadId.value, {
    approvalId: req.approvalId,
    decision: 'APPROVED',
    approver: getSavedApprover(),
    comment: '已核对诊断证据与参数，批准执行',
    modifiedParams: req.proposedParams
  })
  if (resp) {
    onApprovalSucceeded(resp)
  }
}

async function handleApproveWithParams(payload: {
  approver: string
  comment?: string
  modifiedParams: Record<string, unknown>
}) {
  const req = effectiveApprovalRequired.value
  if (!req) return
  const resp = await approvalSubmit.submit(currentThreadId.value, {
    approvalId: req.approvalId,
    decision: 'APPROVED',
    approver: payload.approver,
    comment: payload.comment,
    modifiedParams: payload.modifiedParams
  })
  if (resp) {
    onApprovalSucceeded(resp)
  }
}

async function handleReject(comment: string) {
  const req = effectiveApprovalRequired.value
  if (!req) return
  const resp = await approvalSubmit.submit(currentThreadId.value, {
    approvalId: req.approvalId,
    decision: 'REJECTED',
    approver: getSavedApprover(),
    comment: comment || '人工拒绝执行高风险操作'
  })
  if (resp) {
    onApprovalSucceeded(resp)
  }
}

function handleRetryStarted(payload: { threadId: string; title: string }) {
  void router.push({
    name: 'incident-detail',
    params: { threadId: payload.threadId },
    state: { fresh: true, title: payload.title }
  })
}

watch(
  currentThreadId,
  (tid) => {
    sse.disconnect()
    if (tid) {
      void loadSession(tid)
    }
  },
  { immediate: true }
)

watch(
  () => sse.sessionStatus.value,
  (status, prev) => {
    if (status === 'WAITING_APPROVAL' || status === 'COMPLETED' || status === 'FAILED') {
      void fetchDetailSilent(currentThreadId.value)
      void refreshPending()
      void refreshChaos()
    }
    if (status === 'COMPLETED' && prev !== 'COMPLETED' && !userSwitchedTab.value) {
      activeTab.value = 'report'
    }
  }
)

watch(
  () => sse.rootCauseReport.value,
  (report) => {
    if (report && sse.isTerminal.value && !userSwitchedTab.value) {
      activeTab.value = 'report'
    }
  }
)
</script>
