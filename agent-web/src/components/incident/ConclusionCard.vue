<template>
  <AppCard padding="lg">
    <!-- Top Verdict + Category + Service -->
    <div class="flex flex-wrap items-center gap-3">
      <StatusBadge :label="verdictDisplay" size="md" />
      <span class="text-[13px] font-medium text-fg-muted">
        {{ categoryLabel(rootCauseReport.rootCauseCategory).text }}
      </span>
      <span class="text-fg-subtle">·</span>
      <span class="font-mono text-xs text-fg-subtle">
        {{ rootCauseReport.affectedService || 'target-demo-service' }}
      </span>
    </div>

    <!-- Main Conclusion Headline -->
    <h2 class="mt-4 mb-0 text-2xl font-semibold leading-snug text-fg">
      {{ rootCauseReport.summaryTitle || '根因分析已完成' }}
    </h2>

    <!-- Two-line Root Cause Summary -->
    <p class="mt-2.5 mb-0 line-clamp-2 text-sm leading-7 text-fg-muted">
      {{ rootCauseReport.rootCauseDetail }}
    </p>

    <!-- 4 Key Summary Blocks -->
    <div class="mt-6 grid grid-cols-4 gap-4">
      <!-- Confidence -->
      <div class="rounded-md bg-surface-2 p-4">
        <div class="text-xs text-fg-muted">诊断置信度</div>
        <div class="mt-2 text-xl font-semibold text-fg tabular-nums">
          {{ confidencePercent }}%
        </div>
        <div class="mt-2.5 h-1 w-full overflow-hidden rounded-full bg-surface">
          <div
            class="h-full rounded-full transition-all"
            :class="confidencePercent >= 80 ? 'bg-success' : 'bg-brand'"
            :style="{ width: `${confidencePercent}%` }"
          />
        </div>
      </div>

      <!-- Verification Outcome -->
      <div class="rounded-md bg-surface-2 p-4">
        <div class="text-xs text-fg-muted">修复结果</div>
        <div class="mt-2 text-xl font-semibold text-fg tabular-nums">
          {{ verifyPrimaryText }}
        </div>
        <div class="mt-1.5 truncate text-xs text-fg-subtle">
          {{ verifySecondaryText }}
        </div>
      </div>

      <!-- Total Latency -->
      <div class="rounded-md bg-surface-2 p-4">
        <div class="text-xs text-fg-muted">排查耗时</div>
        <div class="mt-2 text-xl font-semibold text-fg tabular-nums">
          {{ totalLatencyMs > 0 ? formatDurationMs(totalLatencyMs) : '—' }}
        </div>
        <div class="mt-1.5 text-xs text-fg-subtle">
          端到端响应时间
        </div>
      </div>

      <!-- Tool Calls & Tokens -->
      <div class="rounded-md bg-surface-2 p-4">
        <div class="text-xs text-fg-muted">工具调用</div>
        <div class="mt-2 text-xl font-semibold text-fg tabular-nums">
          {{ totalSteps > 0 ? `${totalSteps} 次` : '—' }}
        </div>
        <div class="mt-1.5 text-xs text-fg-subtle tabular-nums">
          {{ totalTokens > 0 ? `Token ${formatTokens(totalTokens)}` : '无 Token 统计' }}
        </div>
      </div>
    </div>

    <!-- Primary Advice + Link to Full Report -->
    <div class="mt-6 flex items-center justify-between gap-4 border-t border-line pt-4">
      <div class="flex min-w-0 items-center gap-2 text-sm text-fg">
        <IconAdvice :size="16" :stroke-width="1.75" class="shrink-0 text-brand" />
        <span class="shrink-0 text-fg-muted">首要建议：</span>
        <span class="truncate">
          {{ primaryAdvice }}
        </span>
      </div>

      <el-button text type="primary" class="shrink-0 !px-1" @click="emit('view-report')">
        查看完整报告 →
      </el-button>
    </div>

    <!-- Collapsed Single-Line Approval Summary -->
    <div
      v-if="approvalDecided"
      class="mt-3 flex items-center gap-2 text-[13px] text-fg-muted"
    >
      <IconApprovalDone :size="15" :stroke-width="1.75" class="shrink-0 text-fg-subtle" />
      <span>{{ approvalSummaryText }}</span>
    </div>
  </AppCard>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import AppCard from '@/components/base/AppCard.vue'
import StatusBadge from '@/components/base/StatusBadge.vue'
import { IconAdvice, IconApprovalDone } from '@/design/icons'
import {
  categoryLabel,
  opsActionLabel,
  verdictLabel,
  type LabelMeta
} from '@/design/labels'
import type {
  ApprovalDecidedPayload,
  ApprovalRequiredPayload,
  RootCauseReport,
  VerificationResult
} from '@/types/incident'
import {
  formatDurationMs,
  formatTimeOnly,
  formatTokens,
  toPercentNumber
} from '@/utils/formatters'

const props = defineProps<{
  rootCauseReport: RootCauseReport
  verificationResult: VerificationResult | null
  approvalRequired: ApprovalRequiredPayload | null
  approvalDecided: ApprovalDecidedPayload | null
  decidedAt?: string | null
  totalSteps: number
  totalTokens: number
  totalLatencyMs: number
}>()

const emit = defineEmits<{
  (e: 'view-report'): void
}>()

const verdictDisplay = computed<LabelMeta>(() => {
  if (!props.verificationResult) {
    return { text: '未执行修复', tone: 'neutral' }
  }
  return verdictLabel(props.verificationResult.verdict)
})

const confidencePercent = computed(() =>
  toPercentNumber(props.rootCauseReport.overallConfidence)
)

const verifyPrimaryText = computed(() => {
  const probes = props.verificationResult?.probeHttpStatuses
  if (probes && probes.length > 0) {
    const okCount = probes.filter((s) => s >= 200 && s < 300).length
    return `${okCount}/${probes.length} 探活通过`
  }
  return verdictDisplay.value.text
})

const verifySecondaryText = computed(() => {
  const vr = props.verificationResult
  if (!vr) return '仅完成根因定位'
  if (vr.newErrorLogCount !== undefined) {
    return `新增错误日志 ${vr.newErrorLogCount} 条`
  }
  return vr.summary || '已完成修复复检'
})

const primaryAdvice = computed(() => {
  const list = props.rootCauseReport.manualAdviceList
  if (list && list.length > 0) return list[0]
  return '请切换至「根因报告」查看详细技术分析与后续加固建议'
})

const approvalSummaryText = computed(() => {
  const dec = props.approvalDecided
  if (!dec) return ''
  const who = dec.approver || '运维人员'
  const when = props.decidedAt ? `于 ${formatTimeOnly(props.decidedAt)} ` : ''
  const action = opsActionLabel(
    props.approvalRequired?.toolName || props.rootCauseReport.proposedAction?.toolName
  )
  if (dec.decision === 'APPROVED') {
    return `${who} ${when}批准执行「${action}」`
  }
  if (dec.decision === 'REJECTED') {
    return `${who} ${when}拒绝执行「${action}」`
  }
  return `${who} ${when}已处理审批`
})
</script>
