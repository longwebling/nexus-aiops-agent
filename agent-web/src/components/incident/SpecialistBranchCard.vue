<template>
  <div
    class="flex flex-col rounded-lg border border-line bg-surface p-4"
    :class="branch.status === 'SKIPPED' ? 'opacity-50' : ''"
  >
    <!-- Header -->
    <div class="flex items-start justify-between gap-2">
      <div class="flex min-w-0 items-center gap-2">
        <component
          :is="sourceIcon(branch.source)"
          :size="18"
          :stroke-width="1.75"
          class="shrink-0 text-fg-muted"
        />
        <span class="truncate text-sm font-semibold text-fg">
          {{ branch.label }}
        </span>
      </div>
      <StatusBadge :label="branchStatusLabel(branch.status)" />
    </div>

    <div class="mt-1.5 truncate font-mono text-xs text-fg-subtle">
      {{ branch.nodeName }} · {{ branch.mcpServer }}
    </div>

    <!-- Tool Calls -->
    <div class="mt-4 flex-1 space-y-2.5">
      <div
        v-if="branch.toolCalls.length === 0"
        class="py-6 text-center text-[13px] text-fg-subtle"
      >
        {{ emptyText }}
      </div>

      <div
        v-for="call in branch.toolCalls"
        :key="call.id"
        class="rounded-md bg-surface-2 p-3"
      >
        <button
          type="button"
          class="flex w-full items-center justify-between gap-2 border-0 bg-transparent p-0 text-left cursor-pointer"
          @click="toggleExpand(call.id)"
        >
          <span class="flex min-w-0 items-center gap-1.5">
            <IconTool :size="14" :stroke-width="1.75" class="shrink-0 text-fg-subtle" />
            <span class="truncate font-mono text-[13px] font-medium text-fg">
              {{ call.toolName }}
            </span>
          </span>

          <span class="flex shrink-0 items-center gap-1.5">
            <span class="font-mono text-xs text-fg-subtle tabular-nums">
              {{ call.latencyMs !== null ? `${call.latencyMs}ms` : '…' }}
            </span>
            <IconCollapse
              v-if="expandedCalls.has(call.id)"
              :size="14"
              :stroke-width="1.75"
              class="text-fg-subtle"
            />
            <IconExpand
              v-else
              :size="14"
              :stroke-width="1.75"
              class="text-fg-subtle"
            />
          </span>
        </button>

        <div
          v-if="call.status !== 'SUCCESS' || call.truncated"
          class="mt-1.5 flex flex-wrap items-center gap-2"
        >
          <StatusBadge
            v-if="call.status !== 'SUCCESS'"
            :label="toolStatusLabel(call.status)"
          />
          <span v-if="call.truncated" class="text-xs text-warning">
            结果已截断
          </span>
        </div>

        <p
          v-if="call.summary"
          class="mt-1.5 mb-0 line-clamp-2 text-[13px] leading-5 text-fg-muted"
        >
          {{ call.summary }}
        </p>

        <!-- Expanded Detail -->
        <div
          v-if="expandedCalls.has(call.id)"
          class="mt-3 space-y-2.5 border-t border-line pt-2.5"
        >
          <div>
            <div class="mb-1 text-xs text-fg-subtle">调用参数</div>
            <pre class="m-0 max-h-40 overflow-auto rounded bg-canvas p-2.5 font-mono text-xs text-fg">{{ formatJson(call.toolArgs) }}</pre>
          </div>

          <div v-if="call.summary">
            <div class="mb-1 text-xs text-fg-subtle">完整结果摘要</div>
            <div class="rounded bg-canvas p-2.5 text-xs leading-5 text-fg-muted whitespace-pre-wrap">
              {{ call.summary }}
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import StatusBadge from '@/components/base/StatusBadge.vue'
import { IconCollapse, IconExpand, IconTool, sourceIcon } from '@/design/icons'
import { branchStatusLabel, toolStatusLabel } from '@/design/labels'
import type { SpecialistBranchState } from '@/types/incident'
import { formatJson } from '@/utils/formatters'

const props = defineProps<{
  branch: SpecialistBranchState
}>()

const expandedCalls = ref<Set<string>>(new Set())

const emptyText = computed(() => {
  if (props.branch.status === 'SKIPPED') return '本次分诊未启用'
  if (props.branch.status === 'RUNNING') return '正在规划工具调用…'
  return '等待分诊激活'
})

function toggleExpand(id: string) {
  const next = new Set(expandedCalls.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  expandedCalls.value = next
}
</script>
