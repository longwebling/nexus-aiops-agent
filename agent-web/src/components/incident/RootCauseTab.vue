<template>
  <AppCard v-if="!rootCauseReport">
    <EmptyState
      :icon="IconRootCause"
      title="根因报告尚未生成"
      description="排查完成后，系统将在此呈现完整的根因分析、跨源故障时间线与处置建议。"
    />
  </AppCard>

  <div v-else class="grid grid-cols-[1fr_360px] items-start gap-6">
    <!-- Left Column: Analysis + Timeline -->
    <div class="min-w-0 space-y-6">
      <AppCard title="根因分析" :icon="IconRootCause">
        <p class="m-0 whitespace-pre-wrap text-sm leading-7 text-fg">
          {{ rootCauseReport.rootCauseDetail || '暂无详细根因描述' }}
        </p>
      </AppCard>

      <AppCard title="故障时间线" :icon="IconTimeline">
        <div v-if="rootCauseReport.alignedTimeline?.length" class="space-y-0">
          <div
            v-for="(item, idx) in rootCauseReport.alignedTimeline"
            :key="idx"
            class="relative flex gap-4 pb-5 last:pb-0"
          >
            <!-- Vertical Connector -->
            <div class="flex flex-col items-center pt-1.5">
              <span class="h-2 w-2 shrink-0 rounded-full bg-brand" />
              <span
                v-if="idx < rootCauseReport.alignedTimeline.length - 1"
                class="mt-1.5 w-px flex-1 bg-line"
              />
            </div>

            <div class="min-w-0 flex-1">
              <div class="flex flex-wrap items-center gap-2.5">
                <span class="font-mono text-xs text-fg-subtle tabular-nums">
                  {{ item.timestamp }}
                </span>
                <span class="inline-flex items-center gap-1 text-[13px] text-fg-muted">
                  <component
                    :is="sourceIcon(item.source)"
                    :size="14"
                    :stroke-width="1.75"
                  />
                  <span>{{ sourceLabel(item.source).text }}</span>
                </span>
              </div>
              <p class="mt-1 mb-0 text-sm leading-6 text-fg">
                {{ item.description }}
              </p>
            </div>
          </div>
        </div>

        <EmptyState
          v-else
          :icon="IconTimeline"
          title="暂无对齐时间线"
          description="本次排查未提取到多源对齐事件。"
        />
      </AppCard>
    </div>

    <!-- Right Column: Advice + Diagnostic Metadata -->
    <div class="space-y-6">
      <AppCard title="处置建议" :icon="IconAdvice">
        <ol
          v-if="rootCauseReport.manualAdviceList?.length"
          class="m-0 list-none space-y-3.5 p-0"
        >
          <li
            v-for="(advice, idx) in rootCauseReport.manualAdviceList"
            :key="idx"
            class="flex items-start gap-3 text-sm leading-6 text-fg"
          >
            <span class="mt-0.5 flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-surface-2 text-xs font-medium text-fg-muted tabular-nums">
              {{ idx + 1 }}
            </span>
            <span class="min-w-0 flex-1">{{ advice }}</span>
          </li>
        </ol>
        <div v-else class="text-[13px] text-fg-subtle">
          暂无补充建议
        </div>
      </AppCard>

      <AppCard title="诊断信息">
        <KeyValueList :items="diagnosticItems" />
      </AppCard>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import AppCard from '@/components/base/AppCard.vue'
import EmptyState from '@/components/base/EmptyState.vue'
import KeyValueList, { type KeyValueItem } from '@/components/base/KeyValueList.vue'
import { IconAdvice, IconRootCause, IconTimeline, sourceIcon } from '@/design/icons'
import { categoryLabel, describeOpsAction, sourceLabel } from '@/design/labels'
import type { RootCauseReport } from '@/types/incident'
import { formatPercent } from '@/utils/formatters'

const props = defineProps<{
  rootCauseReport: RootCauseReport | null
}>()

const diagnosticItems = computed<KeyValueItem[]>(() => {
  const r = props.rootCauseReport
  if (!r) return []
  return [
    {
      label: '根因分类',
      value: categoryLabel(r.rootCauseCategory).text
    },
    {
      label: '影响服务',
      value: r.affectedService || 'target-demo-service',
      mono: true
    },
    {
      label: '诊断置信度',
      value: formatPercent(r.overallConfidence)
    },
    {
      label: '需要高风险操作',
      value: r.requiresHighRiskAction ? '是' : '否'
    },
    {
      label: '拟执行操作',
      value: r.proposedAction
        ? describeOpsAction(r.proposedAction.toolName, r.proposedAction.toolArgs)
        : '无'
    }
  ]
})
</script>
