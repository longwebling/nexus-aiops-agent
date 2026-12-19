<template>
  <AppCard v-if="loading && !detail">
    <div class="py-10 text-center text-[13px] text-fg-muted">
      正在加载会话审计轨迹…
    </div>
  </AppCard>

  <AppCard v-else-if="!detail">
    <EmptyState
      :icon="IconAudit"
      title="暂无审计数据"
      description="未能获取到该会话的持久化审计记录。"
    />
  </AppCard>

  <div v-else class="space-y-6">
    <!-- 1. Raw Input & Metadata -->
    <AppCard title="原始输入">
      <div class="mb-4 rounded-md bg-surface-2 p-4 text-sm leading-6 text-fg whitespace-pre-wrap">
        {{ detail.raw_query || '—' }}
      </div>
      <KeyValueList :items="sessionMetaItems" />
    </AppCard>

    <!-- 2. Approval Audit Records -->
    <AppCard
      :title="`审批记录（${detail.approvalRecords?.length ?? 0}）`"
      :icon="IconApprovalDone"
    >
      <div
        v-if="!detail.approvalRecords || detail.approvalRecords.length === 0"
        class="text-[13px] text-fg-subtle"
      >
        本会话未触发高风险操作审批
      </div>

      <div v-else class="space-y-4">
        <div
          v-for="rec in detail.approvalRecords"
          :key="rec.id"
          class="space-y-3 rounded-md bg-surface-2 p-4"
        >
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div class="flex flex-wrap items-center gap-2.5">
              <span class="font-mono text-xs text-fg-subtle">#{{ rec.id }}</span>
              <span class="text-sm font-semibold text-fg">
                {{ opsActionLabel(rec.action_type) }}
              </span>
              <span class="font-mono text-xs text-fg-subtle">{{ rec.action_type }}</span>
              <StatusBadge :label="riskLabel(rec.risk_level)" />
              <StatusBadge :label="decisionLabel(rec.decision)" />
            </div>

            <div class="flex flex-wrap items-center gap-3 font-mono text-xs text-fg-subtle tabular-nums">
              <span v-if="rec.approver">审批人：{{ rec.approver }}</span>
              <span>创建：{{ formatTimestamp(rec.created_at) }}</span>
              <span v-if="rec.decided_at">决策：{{ formatTimestamp(rec.decided_at) }}</span>
            </div>
          </div>

          <p v-if="rec.impact_summary" class="m-0 text-[13px] leading-6 text-fg-muted">
            {{ rec.impact_summary }}
          </p>

          <p v-if="rec.approval_comment" class="m-0 text-[13px] text-fg-muted">
            备注：<span class="text-fg">{{ rec.approval_comment }}</span>
          </p>

          <div class="grid grid-cols-3 gap-4 pt-1">
            <div>
              <div class="mb-1.5 text-xs text-fg-subtle">原始参数</div>
              <pre class="m-0 max-h-40 overflow-auto rounded bg-canvas p-3 font-mono text-xs text-fg-muted">{{ formatJson(rec.original_params) }}</pre>
            </div>
            <div>
              <div class="mb-1.5 text-xs text-fg-subtle">最终参数</div>
              <pre class="m-0 max-h-40 overflow-auto rounded bg-canvas p-3 font-mono text-xs text-fg">{{ formatJson(rec.final_params) }}</pre>
            </div>
            <div>
              <div class="mb-1.5 text-xs text-fg-subtle">执行结果</div>
              <pre class="m-0 max-h-40 overflow-auto rounded bg-canvas p-3 font-mono text-xs text-fg">{{ formatJson(rec.execution_result) }}</pre>
            </div>
          </div>
        </div>
      </div>
    </AppCard>

    <!-- 3. Step Traces -->
    <AppCard
      :title="`步骤轨迹（${detail.stepTraces?.length ?? 0}）`"
      :icon="IconAudit"
    >
      <div
        v-if="!detail.stepTraces || detail.stepTraces.length === 0"
        class="text-[13px] text-fg-subtle"
      >
        暂无步骤轨迹记录
      </div>

      <div v-else class="divide-y divide-line">
        <div
          v-for="trace in detail.stepTraces"
          :key="trace.event_seq"
          class="py-3.5 first:pt-0 last:pb-0"
        >
          <div class="flex flex-wrap items-center justify-between gap-3">
            <div class="flex flex-wrap items-center gap-2.5">
              <span class="font-mono text-xs text-fg-subtle tabular-nums">
                #{{ trace.event_seq }}
              </span>
              <span class="font-mono text-xs font-semibold text-fg">
                {{ trace.agent_name }}
              </span>
              <span class="rounded bg-surface-2 px-1.5 py-0.5 font-mono text-xs text-fg-muted">
                {{ trace.trace_type }}
              </span>
              <span v-if="trace.tool_name" class="font-mono text-xs text-brand">
                {{ trace.mcp_server ? `${trace.mcp_server}/` : '' }}{{ trace.tool_name }}
              </span>
              <span v-if="trace.truncated" class="text-xs text-warning">
                已截断
              </span>
              <StatusBadge :label="toolStatusLabel(trace.status)" />
            </div>

            <div class="flex items-center gap-3 font-mono text-xs text-fg-subtle tabular-nums">
              <span v-if="trace.tokens_used > 0">{{ formatTokens(trace.tokens_used) }} tok</span>
              <span>{{ formatDurationMs(trace.latency_ms) }}</span>
              <span>{{ formatTimestamp(trace.created_at) }}</span>
            </div>
          </div>

          <p
            v-if="trace.tool_result_summary"
            class="mt-1.5 mb-0 text-[13px] leading-6 text-fg-muted"
          >
            {{ trace.tool_result_summary }}
          </p>

          <details v-if="trace.tool_args" class="mt-2">
            <summary class="cursor-pointer select-none text-xs text-brand">
              调用参数
            </summary>
            <pre class="mt-1.5 mb-0 max-h-40 overflow-auto rounded bg-surface-2 p-3 font-mono text-xs text-fg">{{ formatJson(trace.tool_args) }}</pre>
          </details>
        </div>
      </div>
    </AppCard>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import AppCard from '@/components/base/AppCard.vue'
import EmptyState from '@/components/base/EmptyState.vue'
import KeyValueList, { type KeyValueItem } from '@/components/base/KeyValueList.vue'
import StatusBadge from '@/components/base/StatusBadge.vue'
import { IconApprovalDone, IconAudit } from '@/design/icons'
import {
  decisionLabel,
  opsActionLabel,
  riskLabel,
  toolStatusLabel,
  triggerSourceLabel
} from '@/design/labels'
import type { IncidentSessionDetail } from '@/types/incident'
import {
  formatDurationMs,
  formatJson,
  formatTimestamp,
  formatTokens
} from '@/utils/formatters'

const props = defineProps<{
  detail: IncidentSessionDetail | null
  loading: boolean
}>()

const sessionMetaItems = computed<KeyValueItem[]>(() => {
  const d = props.detail
  if (!d) return []
  return [
    { label: '触发来源', value: triggerSourceLabel(d.trigger_source).text },
    { label: '目标服务', value: d.target_service, mono: true },
    { label: '告警指纹', value: d.alert_fingerprint || '—', mono: Boolean(d.alert_fingerprint) },
    { label: '创建时间', value: formatTimestamp(d.created_at), mono: true },
    { label: '更新时间', value: formatTimestamp(d.updated_at), mono: true }
  ]
})
</script>
