<template>
  <section
    v-if="verificationResult || rootCauseReport"
    class="space-y-4"
  >
    <!-- 1. Remediation Verification Card (Before vs After + 3 Probes) -->
    <div
      v-if="verificationResult"
      class="rounded-xl border border-slate-800 bg-slate-900/90 p-4 shadow-lg"
    >
      <div class="flex flex-wrap items-center justify-between gap-3 border-b border-slate-800 pb-3">
        <div class="flex items-center gap-3">
          <div class="flex h-9 w-9 items-center justify-center rounded-lg bg-emerald-500/15 text-emerald-400">
            <el-icon :size="20"><CircleCheckFilled /></el-icon>
          </div>
          <div>
            <div class="flex flex-wrap items-center gap-2">
              <h3 class="text-base font-semibold text-slate-100">
                VerifyNode 修复效果自动复检与前后指标对比
              </h3>
              <el-tag :type="verdictTagType(verificationResult.verdict)" size="small" effect="dark">
                {{ verificationResult.verdict }}
              </el-tag>
              <el-tag
                v-if="verificationResult.opsExecuted !== undefined"
                :type="verificationResult.opsExecuted ? 'success' : 'warning'"
                size="small"
                effect="plain"
              >
                {{ verificationResult.opsExecuted ? 'Ops 已执行' : 'Ops 未执行/失败' }}
              </el-tag>
            </div>
            <p class="mt-0.5 text-xs text-slate-400">
              {{ verificationResult.summary || '采样窗口结束，已完成 3 轮业务接口探活与监控指标对比' }}
            </p>
          </div>
        </div>

        <div class="flex flex-wrap items-center gap-2 text-xs">
          <span
            v-if="verificationResult.newErrorLogCount !== undefined"
            class="rounded border border-slate-800 bg-slate-950 px-2.5 py-1 font-mono"
            :class="verificationResult.newErrorLogCount === 0 ? 'text-emerald-400' : 'text-rose-400'"
          >
            新增 ERROR 日志: {{ verificationResult.newErrorLogCount }}
          </span>
          <span v-if="verificationResult.verifiedAt" class="font-mono text-[11px] text-slate-400">
            {{ formatTimestamp(verificationResult.verifiedAt) }}
          </span>
        </div>
      </div>

      <!-- 3 HTTP Probe Status Pills -->
      <div
        v-if="probeItems.length > 0"
        class="mt-3 flex flex-wrap items-center gap-2.5 rounded-lg border border-slate-800 bg-slate-950/75 px-3 py-2.5"
      >
        <span class="text-xs font-medium text-slate-400">业务探活结果 (3x HTTP Probes):</span>
        <div
          v-for="probe in probeItems"
          :key="probe.index"
          class="inline-flex items-center gap-2 rounded-full border px-3 py-1 font-mono text-xs"
          :class="
            probe.status >= 200 && probe.status < 300
              ? 'border-emerald-500/40 bg-emerald-950/30 text-emerald-300'
              : 'border-rose-500/50 bg-rose-950/35 text-rose-300'
          "
        >
          <span>Probe #{{ probe.index + 1 }}</span>
          <span class="font-semibold">HTTP {{ probe.status }}</span>
          <span v-if="probe.latencyMs !== null" class="text-slate-300">
            {{ probe.latencyMs }} ms
          </span>
        </div>
      </div>

      <!-- Side-by-side Before vs After Metrics Table -->
      <div v-if="metricComparisonRows.length > 0" class="mt-3 overflow-hidden rounded-lg border border-slate-800">
        <table class="w-full border-collapse text-left text-xs">
          <thead class="bg-slate-950 text-slate-400">
            <tr>
              <th class="border-b border-slate-800 px-3 py-2 font-medium">指标项 (Metric)</th>
              <th class="border-b border-slate-800 px-3 py-2 font-medium">修复前 (beforeMetrics)</th>
              <th class="border-b border-slate-800 px-3 py-2 font-medium">修复后 (afterMetrics)</th>
              <th class="border-b border-slate-800 px-3 py-2 font-medium">变化趋势</th>
            </tr>
          </thead>
          <tbody class="divide-y divide-slate-800/80 bg-slate-900/50">
            <tr v-for="row in metricComparisonRows" :key="row.key" class="hover:bg-slate-800/30">
              <td class="px-3 py-2 font-mono text-slate-200">{{ row.key }}</td>
              <td class="px-3 py-2 font-mono text-amber-300">{{ row.beforeText }}</td>
              <td class="px-3 py-2 font-mono text-cyan-300">{{ row.afterText }}</td>
              <td class="px-3 py-2 font-mono">
                <el-tag v-if="row.deltaLabel" :type="row.deltaTag" size="small" effect="plain">
                  {{ row.deltaLabel }}
                </el-tag>
                <span v-else class="text-slate-500">—</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <!-- 2. Full Structured RootCauseReport Card -->
    <div
      v-if="rootCauseReport"
      class="rounded-xl border border-slate-800 bg-slate-900/90 p-4 shadow-lg"
    >
      <div class="flex flex-wrap items-start justify-between gap-3 border-b border-slate-800 pb-3">
        <div class="flex items-start gap-3">
          <div class="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg bg-cyan-500/15 text-cyan-400">
            <el-icon :size="20"><DocumentChecked /></el-icon>
          </div>
          <div>
            <div class="flex flex-wrap items-center gap-2">
              <h3 class="text-base font-semibold text-slate-100">
                {{ rootCauseReport.summaryTitle || '最终根因分析与处置报告' }}
              </h3>
              <el-tag type="danger" size="small">
                {{ categoryLabel(rootCauseReport.rootCauseCategory) }}
              </el-tag>
              <el-tag type="info" size="small" class="font-mono">
                {{ rootCauseReport.affectedService }}
              </el-tag>
            </div>
            <div class="mt-2 flex flex-wrap items-center gap-4 text-xs text-slate-400">
              <div class="flex items-center gap-2">
                <span>综合置信度:</span>
                <div class="w-28">
                  <el-progress
                    :percentage="confidencePercent"
                    :stroke-width="8"
                    :color="confidencePercent >= 80 ? '#10b981' : '#f59e0b'"
                  />
                </div>
              </div>
              <span v-if="totalSteps > 0" class="font-mono">总工具步数: {{ totalSteps }}</span>
              <span v-if="totalTokens > 0" class="font-mono">Token 消耗: {{ totalTokens.toLocaleString() }}</span>
              <span v-if="totalLatencyMs > 0" class="font-mono">总耗时: {{ formatDurationMs(totalLatencyMs) }}</span>
            </div>
          </div>
        </div>
      </div>

      <!-- Detail -->
      <div class="mt-3 rounded-lg border border-slate-800 bg-slate-950/75 p-3.5 text-xs leading-relaxed text-slate-200">
        <div class="mb-1.5 font-semibold text-cyan-300">根因技术研判 (rootCauseDetail)</div>
        <p class="whitespace-pre-wrap">{{ rootCauseReport.rootCauseDetail }}</p>
      </div>

      <!-- Aligned Timeline + Manual Advice -->
      <div class="mt-3 grid grid-cols-1 gap-3 lg:grid-cols-2">
        <div class="rounded-lg border border-slate-800 bg-slate-950/75 p-3.5">
          <div class="mb-2 text-xs font-semibold text-slate-200">
            跨源对齐故障时间线 (alignedTimeline)
          </div>
          <div
            v-if="rootCauseReport.alignedTimeline?.length"
            class="space-y-2 border-l-2 border-cyan-500/40 pl-3"
          >
            <div
              v-for="(item, idx) in rootCauseReport.alignedTimeline"
              :key="idx"
              class="text-xs"
            >
              <div class="flex items-center gap-2">
                <span class="font-mono text-[11px] text-slate-400">{{ item.timestamp }}</span>
                <el-tag size="small" type="info" effect="dark">{{ item.source }}</el-tag>
              </div>
              <p class="mt-0.5 text-slate-200">{{ item.description }}</p>
            </div>
          </div>
          <div v-else class="text-xs text-slate-500">暂无时间线事件</div>
        </div>

        <div class="rounded-lg border border-slate-800 bg-slate-950/75 p-3.5">
          <div class="mb-2 text-xs font-semibold text-slate-200">
            后续排查与长效加固建议 (manualAdviceList)
          </div>
          <ul v-if="rootCauseReport.manualAdviceList?.length" class="space-y-1.5 text-xs text-slate-200">
            <li
              v-for="(advice, idx) in rootCauseReport.manualAdviceList"
              :key="idx"
              class="flex items-start gap-2"
            >
              <span class="mt-0.5 flex h-4 w-4 shrink-0 items-center justify-center rounded-full bg-cyan-500/20 font-mono text-[10px] text-cyan-300">
                {{ idx + 1 }}
              </span>
              <span class="leading-relaxed">{{ advice }}</span>
            </li>
          </ul>
          <div v-else class="text-xs text-slate-500">暂无补充建议</div>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { CircleCheckFilled, DocumentChecked } from '@element-plus/icons-vue'
import type { RootCauseReport, VerificationResult } from '@/types/incident'
import {
  categoryLabel,
  formatDurationMs,
  formatTimestamp,
  verdictTagType
} from '@/utils/formatters'

const props = defineProps<{
  verificationResult: VerificationResult | null
  rootCauseReport: RootCauseReport | null
  totalSteps: number
  totalTokens: number
  totalLatencyMs: number
}>()

const confidencePercent = computed(() => {
  const raw = props.rootCauseReport?.overallConfidence ?? 0
  const pct = raw <= 1 ? Math.round(raw * 100) : Math.round(raw)
  return Math.max(0, Math.min(100, pct))
})

const probeItems = computed(() => {
  const statuses = props.verificationResult?.probeHttpStatuses ?? []
  const latencies = props.verificationResult?.probeLatenciesMs ?? []
  return statuses.map((status, index) => ({
    index,
    status,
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
    let deltaTag: 'success' | 'warning' | 'danger' | 'info' = 'info'

    if (typeof b === 'number' && typeof a === 'number') {
      const diff = a - b
      if (Math.abs(diff) < 0.0001) {
        deltaLabel = '持平 (0)'
        deltaTag = 'info'
      } else {
        const lowerIsBetter =
          /latency|p99|p95|error|5xx|queue|rejected|pending|heap|rateLimited|timeout/i.test(key)
        const sign = diff > 0 ? '+' : ''
        const formattedDiff = Number.isInteger(diff) ? `${sign}${diff}` : `${sign}${diff.toFixed(2)}`
        const pct = b !== 0 ? ` (${sign}${((diff / b) * 100).toFixed(1)}%)` : ''
        deltaLabel = `${formattedDiff}${pct}`
        if (lowerIsBetter) {
          deltaTag = diff < 0 ? 'success' : 'danger'
        } else {
          deltaTag = diff > 0 ? 'success' : 'warning'
        }
      }
    }

    return {
      key,
      beforeText: formatMetricVal(b),
      afterText: formatMetricVal(a),
      deltaLabel,
      deltaTag
    }
  })
})
</script>
