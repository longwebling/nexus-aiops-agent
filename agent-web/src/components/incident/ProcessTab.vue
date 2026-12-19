<template>
  <div class="space-y-6">
    <!-- 1. Triage Decision -->
    <AppCard title="分诊决策" :icon="IconTriage">
      <div v-if="triageDecision" class="space-y-3">
        <div class="flex flex-wrap items-center justify-between gap-3">
          <div class="flex flex-wrap items-center gap-3">
            <StatusBadge :label="severityLabel(triageDecision.severity)" />
            <span class="text-[13px] text-fg-muted">
              启用专家：
              <span class="text-fg">
                {{ triageDecision.activeAgents.map((a) => sourceLabel(a).text).join(' · ') }}
              </span>
            </span>
          </div>

          <span
            v-if="triageDecision.latencyMs"
            class="font-mono text-xs text-fg-subtle tabular-nums"
          >
            耗时 {{ formatDurationMs(triageDecision.latencyMs) }}
          </span>
        </div>

        <p class="m-0 text-sm leading-6 text-fg">
          <span class="text-fg-muted">初步假设：</span>{{ triageDecision.hypothesis }}
        </p>

        <div
          v-if="triageDecision.suspectEndpoints?.length"
          class="flex flex-wrap items-center gap-2 text-[13px]"
        >
          <span class="text-fg-muted">可疑接口：</span>
          <code
            v-for="ep in triageDecision.suspectEndpoints"
            :key="ep"
            class="rounded bg-surface-2 px-2 py-0.5 font-mono text-xs text-fg"
          >
            {{ ep }}
          </code>
        </div>
      </div>

      <div v-else class="text-[13px] text-fg-subtle">
        等待分诊节点输出路由决策…
      </div>
    </AppCard>

    <!-- 2. 4 Parallel Specialist Branches -->
    <div>
      <div class="mb-3 text-sm font-semibold text-fg-muted">并行取证</div>
      <div class="grid grid-cols-4 gap-4">
        <SpecialistBranchCard
          v-for="branch in branchList"
          :key="branch.nodeName"
          :branch="branch"
        />
      </div>
    </div>

    <!-- 3. Evidence Merge -->
    <AppCard v-if="evidenceMerged" title="证据汇聚" :icon="IconMerge">
      <div class="text-[13px] text-fg-muted">
        汇聚 <span class="font-semibold text-fg tabular-nums">{{ evidenceMerged.evidenceCount }}</span> 路证据
        <template v-if="evidenceMerged.anomalySources.length > 0">
          ，异常来源：
          <span class="text-fg">
            {{ evidenceMerged.anomalySources.map((s) => sourceLabel(s).text).join(' · ') }}
          </span>
        </template>
      </div>

      <div
        v-if="evidenceMerged.alignedTimelinePreview.length > 0"
        class="mt-4 space-y-2.5 border-l border-line pl-4"
      >
        <div
          v-for="(ev, idx) in evidenceMerged.alignedTimelinePreview"
          :key="idx"
          class="flex flex-wrap items-baseline gap-2.5 text-[13px]"
        >
          <span class="font-mono text-xs text-fg-subtle tabular-nums">{{ ev.timestamp }}</span>
          <span class="inline-flex items-center gap-1 text-xs text-fg-muted">
            <component :is="sourceIcon(ev.source)" :size="13" :stroke-width="1.75" />
            <span>{{ sourceLabel(ev.source).text }}</span>
          </span>
          <span class="text-fg">{{ ev.description }}</span>
        </div>
      </div>
    </AppCard>

    <!-- 4. Event Stream (Collapsed by Default) -->
    <AppCard
      :title="`事件流（${frames.length} 条）`"
      :icon="IconAudit"
      collapsible
      :default-open="false"
    >
      <div
        v-if="frames.length === 0"
        class="py-4 text-center text-[13px] text-fg-subtle"
      >
        暂无事件记录
      </div>

      <div v-else class="max-h-[360px] divide-y divide-line overflow-y-auto">
        <div
          v-for="frame in frames"
          :key="frame.eventSeq"
          class="flex items-baseline gap-3 py-2 text-xs"
        >
          <span class="w-12 shrink-0 font-mono text-fg-subtle tabular-nums">
            #{{ frame.eventSeq }}
          </span>
          <span class="w-20 shrink-0 font-mono text-fg-subtle tabular-nums">
            {{ formatTimeOnly(frame.timestamp) }}
          </span>
          <span class="w-24 shrink-0 font-medium text-fg">
            {{ eventTypeLabel(frame.eventType).text }}
          </span>
          <span class="w-40 shrink-0 truncate font-mono text-fg-subtle">
            {{ frame.agentName }}
          </span>
          <span class="min-w-0 flex-1 truncate text-fg-muted">
            {{ summarizeFrame(frame) }}
          </span>
        </div>
      </div>
    </AppCard>

    <!-- 5. SSE Connection Diagnostics (Collapsed by Default) -->
    <ConnectionDiagnostics
      :connection-state="connectionState"
      :connection-error="connectionError"
      :last-event-seq="lastEventSeq"
      :reconnect-count="reconnectCount"
      :deduplicated-skipped="deduplicatedSkipped"
      :is-terminal="isTerminal"
      @disconnect="emit('disconnect')"
      @reconnect="emit('reconnect')"
    />
  </div>
</template>

<script setup lang="ts">
import AppCard from '@/components/base/AppCard.vue'
import StatusBadge from '@/components/base/StatusBadge.vue'
import ConnectionDiagnostics from '@/components/incident/ConnectionDiagnostics.vue'
import SpecialistBranchCard from '@/components/incident/SpecialistBranchCard.vue'
import type { SseConnectionState } from '@/composables/useIncidentSse'
import { IconAudit, IconMerge, IconTriage, sourceIcon } from '@/design/icons'
import { eventTypeLabel, severityLabel, sourceLabel } from '@/design/labels'
import type {
  SpecialistBranchState,
  SseFrame,
  TimelineEvent,
  TriageDecision
} from '@/types/incident'
import { formatDurationMs, formatTimeOnly } from '@/utils/formatters'

defineProps<{
  connectionState: SseConnectionState
  connectionError: string
  lastEventSeq: number
  reconnectCount: number
  deduplicatedSkipped: number
  isTerminal: boolean
  triageDecision: TriageDecision | null
  branchList: SpecialistBranchState[]
  evidenceMerged: {
    evidenceCount: number
    anomalySources: string[]
    alignedTimelinePreview: TimelineEvent[]
  } | null
  frames: SseFrame[]
}>()

const emit = defineEmits<{
  (e: 'disconnect'): void
  (e: 'reconnect'): void
}>()

function summarizeFrame(frame: SseFrame): string {
  const p = frame.payload ?? {}
  if (typeof p.summary === 'string' && p.summary) return p.summary
  if (typeof p.hypothesis === 'string' && p.hypothesis) return p.hypothesis
  if (typeof p.toolName === 'string' && p.toolName) {
    return `${p.toolName} (${JSON.stringify(p.toolArgs ?? {})})`
  }
  if (typeof p.errorMessage === 'string' && p.errorMessage) return p.errorMessage
  return JSON.stringify(p)
}
</script>
