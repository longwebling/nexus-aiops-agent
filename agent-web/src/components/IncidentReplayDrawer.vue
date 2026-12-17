<template>
  <el-drawer
    :model-value="visible"
    size="78%"
    :destroy-on-close="false"
    @close="emit('close')"
  >
    <template #header>
      <div class="flex flex-wrap items-center justify-between gap-3 pr-4">
        <div class="flex flex-wrap items-center gap-2">
          <span class="text-base font-semibold text-slate-100">排障会话审计与轨迹回放</span>
          <el-tag v-if="threadId" size="small" effect="dark" class="font-mono">
            {{ threadId }}
          </el-tag>
          <el-tag v-if="detail" :type="sessionStatusTagType(detail.status)" size="small">
            {{ detail.status }}
          </el-tag>
        </div>

        <div class="flex items-center gap-2">
          <el-button
            v-if="threadId"
            size="small"
            type="primary"
            plain
            @click="emit('attach-workbench', threadId)"
          >
            加载到主工作台
          </el-button>
          <el-button
            v-if="threadId"
            size="small"
            :icon="Refresh"
            :loading="loading"
            @click="loadDetail"
          >
            刷新回放
          </el-button>
        </div>
      </div>
    </template>

    <div v-if="loading && !detail" class="py-12 text-center text-sm text-slate-400">
      正在加载会话详情与 MySQL 审计轨迹...
    </div>

    <el-alert
      v-else-if="loadError"
      type="error"
      show-icon
      :closable="false"
      :title="`加载会话详情失败: ${loadError}`"
    />

    <div v-else-if="detail" class="space-y-4">
      <!-- Session Metadata -->
      <div class="rounded-lg border border-slate-800 bg-slate-950/75 p-3.5 text-xs">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="text-sm font-semibold text-slate-100">{{ detail.title }}</div>
          <div class="flex flex-wrap items-center gap-2 font-mono text-[11px] text-slate-400">
            <span>来源: {{ detail.trigger_source }}</span>
            <span>· 服务: {{ detail.target_service }}</span>
            <span>· 创建: {{ formatTimestamp(detail.created_at) }}</span>
          </div>
        </div>
        <div class="mt-2 rounded bg-slate-900 p-2.5 text-slate-300">
          <span class="font-semibold text-slate-400">原始输入 (raw_query): </span>
          {{ detail.raw_query }}
        </div>
        <div v-if="detail.error_message" class="mt-2 rounded border border-rose-500/40 bg-rose-950/30 p-2 text-rose-300">
          {{ detail.error_message }}
        </div>
      </div>

      <!-- Direct Approval Card inside Replay Drawer when WAITING_APPROVAL -->
      <ApprovalCard
        v-if="drawerApprovalPayload && detail.status === 'WAITING_APPROVAL'"
        :thread-id="detail.thread_id"
        :session-status="detail.status"
        :approval-required="drawerApprovalPayload"
        :approval-decided="null"
        @submitted="handleDrawerApprovalSubmitted"
      />

      <!-- Approval Records Table / Cards -->
      <div
        v-if="detail.approvalRecords && detail.approvalRecords.length > 0"
        class="rounded-lg border border-slate-800 bg-slate-950/75 p-3.5"
      >
        <div class="mb-2.5 text-xs font-semibold text-slate-200">
          高危操作审批记录 (approval_record · 共 {{ detail.approvalRecords.length }} 条)
        </div>
        <div class="space-y-2.5">
          <div
            v-for="rec in detail.approvalRecords"
            :key="rec.id"
            class="rounded-md border border-slate-800 bg-slate-900/90 p-3 text-xs"
          >
            <div class="flex flex-wrap items-center justify-between gap-2">
              <div class="flex flex-wrap items-center gap-2">
                <span class="font-mono text-slate-400">#{{ rec.id }}</span>
                <span class="font-mono font-semibold text-amber-300">{{ rec.action_type }}</span>
                <el-tag size="small" type="danger" effect="plain">{{ rec.risk_level }}</el-tag>
                <el-tag :type="approvalTagType(rec.decision)" size="small">
                  {{ rec.decision }}
                </el-tag>
              </div>
              <div class="font-mono text-[11px] text-slate-400">
                <span v-if="rec.approver">审批人: {{ rec.approver }} · </span>
                <span>创建: {{ formatTimestamp(rec.created_at) }}</span>
                <span v-if="rec.decided_at"> · 决策: {{ formatTimestamp(rec.decided_at) }}</span>
              </div>
            </div>

            <p class="mt-1.5 text-slate-300">{{ rec.impact_summary }}</p>
            <p v-if="rec.approval_comment" class="mt-1 text-slate-400">
              审批备注: {{ rec.approval_comment }}
            </p>

            <div class="mt-2 grid grid-cols-1 gap-2 lg:grid-cols-3">
              <div>
                <div class="mb-1 text-[10px] font-semibold uppercase text-slate-400">
                  original_params
                </div>
                <pre class="max-h-36 overflow-auto rounded bg-slate-950 p-2 font-mono text-[11px] text-slate-300">{{ formatJson(rec.original_params) }}</pre>
              </div>
              <div>
                <div class="mb-1 text-[10px] font-semibold uppercase text-slate-400">
                  final_params
                </div>
                <pre class="max-h-36 overflow-auto rounded bg-slate-950 p-2 font-mono text-[11px] text-cyan-300">{{ formatJson(rec.final_params) }}</pre>
              </div>
              <div>
                <div class="mb-1 text-[10px] font-semibold uppercase text-slate-400">
                  execution_result
                </div>
                <pre class="max-h-36 overflow-auto rounded bg-slate-950 p-2 font-mono text-[11px] text-emerald-300">{{ formatJson(rec.execution_result) }}</pre>
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- Verification + RootCauseReport -->
      <VerificationAndReportView
        :verification-result="detail.verification_detail"
        :root-cause-report="detail.root_cause_report"
        :total-steps="detail.total_steps"
        :total-tokens="detail.total_tokens"
        :total-latency-ms="detail.total_latency_ms"
      />

      <!-- Chronological Step Traces -->
      <div class="rounded-lg border border-slate-800 bg-slate-950/75 p-3.5">
        <div class="mb-2.5 flex items-center justify-between">
          <span class="text-xs font-semibold text-slate-200">
            完整节点与 MCP 工具调用审计轨迹 (agent_step_trace · {{ detail.stepTraces?.length || 0 }} 条)
          </span>
        </div>

        <div class="space-y-2">
          <div
            v-for="trace in detail.stepTraces"
            :key="trace.event_seq"
            class="rounded-md border border-slate-800 bg-slate-900/80 p-2.5 text-xs"
          >
            <div class="flex flex-wrap items-center justify-between gap-2">
              <div class="flex flex-wrap items-center gap-2">
                <span class="rounded bg-slate-800 px-1.5 py-0.5 font-mono text-[11px] text-cyan-300">
                  #{{ trace.event_seq }}
                </span>
                <span class="font-mono font-semibold text-slate-100">{{ trace.agent_name }}</span>
                <el-tag size="small" type="info" effect="plain">{{ trace.trace_type }}</el-tag>
                <span v-if="trace.tool_name" class="font-mono text-amber-300">
                  {{ trace.mcp_server ? `${trace.mcp_server}/` : '' }}{{ trace.tool_name }}
                  <span v-if="trace.step_index > 0">(step {{ trace.step_index }})</span>
                </span>
                <el-tag v-if="trace.truncated" size="small" type="warning">TRUNCATED</el-tag>
                <el-tag :type="traceStatusTag(trace.status)" size="small">{{ trace.status }}</el-tag>
              </div>
              <div class="flex items-center gap-3 font-mono text-[11px] text-slate-400">
                <span v-if="trace.tokens_used > 0">{{ trace.tokens_used }} tok</span>
                <span>{{ formatDurationMs(trace.latency_ms) }}</span>
                <span>{{ formatTimestamp(trace.created_at) }}</span>
              </div>
            </div>

            <p v-if="trace.tool_result_summary" class="mt-1.5 text-[11px] leading-relaxed text-slate-300">
              {{ trace.tool_result_summary }}
            </p>

            <details v-if="trace.tool_args" class="mt-1.5">
              <summary class="cursor-pointer font-mono text-[11px] text-cyan-400 hover:underline">
                查看 tool_args JSON
              </summary>
              <pre class="mt-1 max-h-40 overflow-auto rounded bg-slate-950 p-2 font-mono text-[11px] text-emerald-300">{{ formatJson(trace.tool_args) }}</pre>
            </details>
          </div>
        </div>
      </div>
    </div>
  </el-drawer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Refresh } from '@element-plus/icons-vue'
import { apiClient } from '@/api/client'
import ApprovalCard from '@/components/ApprovalCard.vue'
import VerificationAndReportView from '@/components/VerificationAndReportView.vue'
import type {
  ApprovalRequiredPayload,
  ApprovalResponse,
  IncidentSessionDetail
} from '@/types/incident'
import {
  formatDurationMs,
  formatJson,
  formatTimestamp,
  sessionStatusTagType
} from '@/utils/formatters'

const props = defineProps<{
  visible: boolean
  threadId: string
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'attach-workbench', threadId: string): void
  (e: 'approval-updated'): void
}>()

const detail = ref<IncidentSessionDetail | null>(null)
const loading = ref(false)
const loadError = ref('')

const drawerApprovalPayload = computed<ApprovalRequiredPayload | null>(() => {
  const d = detail.value
  if (!d) return null
  const pendingRec = d.approvalRecords?.find((r) => r.decision === 'PENDING') ?? d.approvalRecords?.[0]
  if (pendingRec) {
    return {
      approvalId: pendingRec.id,
      riskLevel: pendingRec.risk_level,
      mcpServer: pendingRec.mcp_server,
      toolName: pendingRec.action_type,
      proposedParams: pendingRec.original_params ?? {},
      impactSummary: pendingRec.impact_summary,
      preliminaryReport: d.root_cause_report
    }
  }
  if (d.root_cause_report?.requiresHighRiskAction && d.root_cause_report.proposedAction) {
    const act = d.root_cause_report.proposedAction
    return {
      riskLevel: act.riskLevel,
      mcpServer: act.mcpServer,
      toolName: act.toolName,
      proposedParams: act.toolArgs,
      impactSummary: act.impactSummary,
      preliminaryReport: d.root_cause_report
    }
  }
  return null
})

async function loadDetail() {
  if (!props.threadId) return
  loading.value = true
  loadError.value = ''
  try {
    detail.value = await apiClient.getIncidentDetail(props.threadId)
  } catch (err) {
    loadError.value = err instanceof Error ? err.message : '未知错误'
  } finally {
    loading.value = false
  }
}

watch(
  () => [props.visible, props.threadId] as const,
  ([vis, tid]) => {
    if (vis && tid) {
      void loadDetail()
    }
  },
  { immediate: true }
)

function handleDrawerApprovalSubmitted(_resp: ApprovalResponse) {
  emit('approval-updated')
  void loadDetail()
}

function approvalTagType(decision?: string): 'success' | 'danger' | 'warning' | 'info' {
  if (decision === 'APPROVED') return 'success'
  if (decision === 'REJECTED') return 'danger'
  if (decision === 'EXPIRED') return 'info'
  return 'warning'
}

function traceStatusTag(status?: string): 'success' | 'warning' | 'danger' | 'info' {
  if (status === 'SUCCESS') return 'success'
  if (status === 'DUPLICATE_BLOCKED' || status === 'VALIDATION_RETRY') return 'warning'
  if (status === 'FAILED') return 'danger'
  return 'info'
}
</script>
