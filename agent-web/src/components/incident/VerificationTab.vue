<template>
  <AppCard v-if="!verificationResult && !approvalDecided">
    <EmptyState
      :icon="IconVerify"
      title="尚未执行修复操作"
      :description="
        sessionStatus === 'WAITING_APPROVAL'
          ? '等待人工审批通过后，系统将自动执行修复并开展 3 轮业务探活复检。'
          : '当前会话尚未产生修复验证记录。'
      "
    />
  </AppCard>

  <div v-else class="space-y-6">
    <!-- Verification Summary Strip -->
    <div
      v-if="verificationResult"
      class="flex flex-wrap items-center justify-between gap-4 rounded-lg border border-line bg-surface px-6 py-4"
    >
      <div class="flex min-w-0 items-center gap-3">
        <StatusBadge :label="verdictLabel(verificationResult.verdict)" size="md" />
        <span class="truncate text-sm text-fg">
          {{ verificationResult.summary || '采样窗口结束，已完成业务接口探活与指标对比' }}
        </span>
      </div>

      <div class="flex shrink-0 items-center gap-4 text-[13px]">
        <span
          v-if="verificationResult.newErrorLogCount !== undefined"
          class="tabular-nums"
          :class="verificationResult.newErrorLogCount === 0 ? 'text-success' : 'text-danger'"
        >
          新增错误日志 {{ verificationResult.newErrorLogCount }} 条
        </span>
        <span
          v-if="verificationResult.verifiedAt"
          class="font-mono text-xs text-fg-subtle tabular-nums"
        >
          {{ formatTimestamp(verificationResult.verifiedAt) }}
        </span>
      </div>
    </div>

    <!-- HTTP Probes -->
    <AppCard v-if="probeItems.length > 0" title="业务探活" :icon="IconVerify">
      <div class="divide-y divide-line">
        <div
          v-for="probe in probeItems"
          :key="probe.index"
          class="flex items-center justify-between gap-4 py-3 first:pt-0 last:pb-0 text-sm"
        >
          <div class="flex items-center gap-4">
            <span class="w-20 text-fg-muted">探针 {{ probe.index + 1 }}</span>
            <span class="inline-flex items-center gap-2 font-mono text-[13px] font-medium">
              <span
                class="h-2 w-2 rounded-full"
                :class="probe.ok ? 'bg-success' : 'bg-danger'"
              />
              <span :class="probe.ok ? 'text-success' : 'text-danger'">
                HTTP {{ probe.status }}
              </span>
            </span>
          </div>

          <span class="font-mono text-xs text-fg-muted tabular-nums">
            {{ probe.latencyMs !== null ? `${probe.latencyMs} ms` : '—' }}
          </span>
        </div>
      </div>
    </AppCard>

    <!-- Before vs After Metrics Table -->
    <AppCard
      v-if="metricComparisonRows.length > 0"
      title="修复前后指标对比"
      :icon="IconSrcMetrics"
      padding="none"
    >
      <div class="overflow-x-auto">
        <table class="w-full border-collapse text-left text-[13px]">
          <thead>
            <tr class="border-y border-line text-xs text-fg-muted">
              <th class="px-6 py-3 font-medium">指标</th>
              <th class="px-6 py-3 font-medium">修复前</th>
              <th class="px-6 py-3 font-medium">修复后</th>
              <th class="px-6 py-3 font-medium">变化</th>
            </tr>
          </thead>
          <tbody class="divide-y divide-line">
            <tr
              v-for="row in metricComparisonRows"
              :key="row.key"
              class="transition-colors hover:bg-surface-2"
            >
              <td class="px-6 py-3 font-mono text-fg">{{ row.key }}</td>
              <td class="px-6 py-3 font-mono text-fg-muted tabular-nums">{{ row.beforeText }}</td>
              <td class="px-6 py-3 font-mono text-fg tabular-nums">{{ row.afterText }}</td>
              <td class="px-6 py-3 font-mono tabular-nums">
                <span :class="deltaColorClass(row.deltaTone)">
                  {{ row.deltaLabel || '—' }}
                </span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </AppCard>

    <!-- Approval Summary -->
    <AppCard v-if="approvalDecided" title="审批记录" :icon="IconApprovalDone">
      <div class="flex flex-wrap items-center gap-4 text-sm">
        <StatusBadge :label="decisionLabel(approvalDecided.decision)" />
        <span class="text-fg-muted">
          审批人：<span class="font-mono text-fg">{{ approvalDecided.approver || '—' }}</span>
        </span>
        <span v-if="approvalDecided.comment" class="text-fg-muted">
          备注：<span class="text-fg">{{ approvalDecided.comment }}</span>
        </span>
      </div>

      <div v-if="approvalDecided.finalParams" class="mt-4">
        <div class="mb-2 text-xs text-fg-muted">最终执行参数</div>
        <pre class="m-0 max-h-60 overflow-auto rounded-md bg-surface-2 p-4 font-mono text-xs text-fg">{{ formatJson(approvalDecided.finalParams) }}</pre>
      </div>
    </AppCard>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import AppCard from '@/components/base/AppCard.vue'
import EmptyState from '@/components/base/EmptyState.vue'
import StatusBadge from '@/components/base/StatusBadge.vue'
import { IconApprovalDone, IconSrcMetrics, IconVerify } from '@/design/icons'
import { decisionLabel, verdictLabel, type Tone } from '@/design/labels'
import type { ApprovalDecidedPayload, VerificationResult } from '@/types/incident'
import { formatJson, formatTimestamp } from '@/utils/formatters'

const props = defineProps<{
  verificationResult: VerificationResult | null
  approvalDecided: ApprovalDecidedPayload | null
  sessionStatus: string
}>()

const probeItems = computed(() => {
  const statuses = props.verificationResult?.probeHttpStatuses ?? []
  const latencies = props.verificationResult?.probeLatenciesMs ?? []
  return statuses.map((status, index) => ({
    index,
    status,
    ok: status >= 200 && status < 300,
    latencyMs: typeof latencies[index] === 'number' ? latencies[index] : null
  }))
})

function formatMetricVal(val: unknown): string {
  if (val === null || val === undefined) return '—'
  if (typeof val === 'number') {
    return Number.isInteger(val) ? String(val) : val.toFixed(2)
  }
  if (typeof val === 'object') return JSON.stringify(val)
  return String(val)
}

const metricComparisonRows = computed(() => {
  const before = props.verificationResult?.beforeMetrics ?? {}
  const after = props.verificationResult?.afterMetrics ?? {}
  const keys = Array.from(new Set([...Object.keys(before), ...Object.keys(after)]))

  return keys.map((key) => {
    const b = before[key]
    const a = after[key]
    let deltaLabel = ''
    let deltaTone: Tone = 'neutral'

    if (typeof b === 'number' && typeof a === 'number') {
      const diff = a - b
      if (Math.abs(diff) < 0.0001) {
        deltaLabel = '持平'
        deltaTone = 'neutral'
      } else {
        const lowerIsBetter =
          /latency|p99|p95|error|5xx|queue|rejected|pending|heap|rateLimited|timeout/i.test(key)
        const arrow = diff < 0 ? '↓ ' : '↑ '
        const absDiff = Math.abs(diff)
        const formattedDiff = Number.isInteger(absDiff) ? String(absDiff) : absDiff.toFixed(2)
        const pct = b !== 0 ? ` (${Math.abs((diff / b) * 100).toFixed(1)}%)` : ''
        deltaLabel = `${arrow}${formattedDiff}${pct}`
        if (lowerIsBetter) {
          deltaTone = diff < 0 ? 'success' : 'danger'
        } else {
          deltaTone = diff > 0 ? 'success' : 'warning'
        }
      }
    }

    return {
      key,
      beforeText: formatMetricVal(b),
      afterText: formatMetricVal(a),
      deltaLabel,
      deltaTone
    }
  })
})

function deltaColorClass(tone: Tone): string {
  if (tone === 'success') return 'text-success'
  if (tone === 'danger') return 'text-danger'
  if (tone === 'warning') return 'text-warning'
  return 'text-fg-muted'
}
</script>
