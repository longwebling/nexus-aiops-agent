<template>
  <div class="min-h-screen bg-slate-950 text-slate-100">
    <!-- Top Workbench Header -->
    <header class="sticky top-0 z-30 border-b border-slate-800/90 bg-slate-950/90 backdrop-blur">
      <div class="mx-auto flex max-w-[1600px] flex-wrap items-center justify-between gap-3 px-4 py-3 sm:px-6">
        <div class="flex items-center gap-3">
          <div class="flex h-10 w-10 items-center justify-center rounded-xl bg-gradient-to-br from-cyan-500 to-indigo-600 font-mono text-sm font-bold text-white shadow-md shadow-cyan-500/20">
            NX
          </div>
          <div>
            <div class="flex items-center gap-2">
              <h1 class="text-base font-bold tracking-tight text-slate-100 sm:text-lg">
                Nexus AIOps — 智能故障排障与受控自愈工作台
              </h1>
              <el-tag size="small" type="success" effect="plain">
                Multi-Agent + MCP + HITL
              </el-tag>
            </div>
            <p class="text-xs text-slate-400">
              Triage 分诊路由 · 4 路只读 MCP 并行取证 · Redis Checkpoint 审批中断 · VerifyNode 自动复检
            </p>
          </div>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <el-input
            v-model="quickThreadId"
            size="small"
            placeholder="输入 threadId 恢复会话 / SSE 续传"
            class="!w-64 font-mono"
            clearable
            @keyup.enter="handleQuickAttach"
          />
          <el-button size="small" type="primary" plain @click="handleQuickAttach">
            加载会话
          </el-button>
        </div>
      </div>
    </header>

    <!-- Main Workbench Grid -->
    <main class="mx-auto max-w-[1600px] space-y-5 px-4 py-5 sm:px-6">
      <!-- 1. Chaos One-Click Workbench & Manual Trigger -->
      <ChaosControlBar
        ref="chaosBarRef"
        @investigation-started="handleInvestigationStarted"
      />

      <!-- 2. Live SSE Troubleshooting Stream & 4 Parallel Specialist Cards -->
      <LiveTroubleshootingStream
        :thread-id="sse.threadId.value"
        :session-title="sse.sessionTitle.value"
        :session-status="sse.sessionStatus.value"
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
        :failure-info="sse.failureInfo.value"
        @disconnect="sse.disconnect"
        @reconnect="sse.reconnect"
        @refresh="handleRefreshActive"
      />

      <!-- 3. Human-in-the-Loop Editable Parameter Approval Card -->
      <ApprovalCard
        v-if="sse.threadId.value && (sse.approvalRequired.value || sse.approvalDecided.value)"
        :thread-id="sse.threadId.value"
        :session-status="sse.sessionStatus.value"
        :approval-required="sse.approvalRequired.value"
        :approval-decided="sse.approvalDecided.value"
        @submitted="handleApprovalSubmitted"
      />

      <!-- 4. Verification Before/After Comparison & Root Cause Report -->
      <VerificationAndReportView
        v-if="sse.threadId.value && (sse.verificationResult.value || sse.rootCauseReport.value)"
        :verification-result="sse.verificationResult.value"
        :root-cause-report="sse.rootCauseReport.value"
        :total-steps="sse.totalSteps.value"
        :total-tokens="sse.totalTokens.value"
        :total-latency-ms="sse.totalLatencyMs.value"
      />

      <!-- 5. Historical Incident Sessions & Replay Drawer -->
      <IncidentHistoryTable
        ref="historyTableRef"
        @open-replay="openReplayDrawer"
        @attach-workbench="handleAttachSession"
      />
    </main>

    <!-- Replay & Audit Drawer -->
    <IncidentReplayDrawer
      :visible="replayDrawerVisible"
      :thread-id="replayThreadId"
      @close="replayDrawerVisible = false"
      @attach-workbench="handleAttachFromDrawer"
      @approval-updated="handleReplayApprovalUpdated"
    />
  </div>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import ApprovalCard from '@/components/ApprovalCard.vue'
import ChaosControlBar from '@/components/ChaosControlBar.vue'
import IncidentHistoryTable from '@/components/IncidentHistoryTable.vue'
import IncidentReplayDrawer from '@/components/IncidentReplayDrawer.vue'
import LiveTroubleshootingStream from '@/components/LiveTroubleshootingStream.vue'
import VerificationAndReportView from '@/components/VerificationAndReportView.vue'
import { useIncidentSse } from '@/composables/useIncidentSse'
import type { ApprovalResponse } from '@/types/incident'

const sse = useIncidentSse()

const chaosBarRef = ref<InstanceType<typeof ChaosControlBar> | null>(null)
const historyTableRef = ref<InstanceType<typeof IncidentHistoryTable> | null>(null)

const quickThreadId = ref('')
const replayDrawerVisible = ref(false)
const replayThreadId = ref('')

function handleInvestigationStarted(payload: { threadId: string; title: string }) {
  quickThreadId.value = payload.threadId
  sse.connect(payload.threadId, payload.title)
  setTimeout(() => {
    void historyTableRef.value?.fetchList()
  }, 600)
}

async function handleAttachSession(targetThreadId: string) {
  if (!targetThreadId.trim()) return
  try {
    quickThreadId.value = targetThreadId.trim()
    await sse.attachExisting(targetThreadId.trim())
    ElMessage.success(`已加载会话 ${targetThreadId.trim()}`)
  } catch (err) {
    ElMessage.error(err instanceof Error ? err.message : '加载会话失败')
  }
}

function handleQuickAttach() {
  if (!quickThreadId.value.trim()) {
    ElMessage.warning('请输入有效的 threadId')
    return
  }
  void handleAttachSession(quickThreadId.value)
}

function handleAttachFromDrawer(targetThreadId: string) {
  replayDrawerVisible.value = false
  void handleAttachSession(targetThreadId)
}

function openReplayDrawer(targetThreadId: string) {
  replayThreadId.value = targetThreadId
  replayDrawerVisible.value = true
}

function handleRefreshActive() {
  void sse.refreshFromApi()
  void historyTableRef.value?.fetchList()
}

function handleApprovalSubmitted(resp: ApprovalResponse) {
  sse.sessionStatus.value = resp.currentStatus
  if (sse.connectionState.value !== 'CONNECTED' && resp.resumedFromCheckpoint) {
    sse.reconnect()
  }
  void chaosBarRef.value?.refreshStatus()
  void historyTableRef.value?.fetchList()
}

function handleReplayApprovalUpdated() {
  void chaosBarRef.value?.refreshStatus()
  void historyTableRef.value?.fetchList()
  if (sse.threadId.value && sse.threadId.value === replayThreadId.value) {
    void sse.attachExisting(sse.threadId.value)
  }
}

watch(
  () => sse.sessionStatus.value,
  (status) => {
    if (status === 'WAITING_APPROVAL' || status === 'COMPLETED' || status === 'FAILED') {
      void historyTableRef.value?.fetchList()
      void chaosBarRef.value?.refreshStatus()
    }
  }
)
</script>
