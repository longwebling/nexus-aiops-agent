<template>
  <div v-if="loading && items.length === 0" class="py-10 text-center text-[13px] text-fg-muted">
    正在加载最近会话…
  </div>

  <EmptyState
    v-else-if="items.length === 0"
    title="暂无排障记录"
    description="可从上方选择一个标准故障场景注入，或点击右上角「新建排障」开始。"
  />

  <div v-else class="-mx-6 divide-y divide-line">
    <button
      v-for="row in items"
      :key="row.thread_id"
      type="button"
      class="flex w-full items-center gap-4 border-0 bg-transparent px-6 py-3.5 text-left transition-colors hover:bg-surface-2 cursor-pointer"
      @click="emit('select', row.thread_id)"
    >
      <div class="w-24 shrink-0">
        <StatusBadge :label="sessionStatusLabel(row.status)" />
      </div>

      <div class="min-w-0 flex-1 truncate text-sm text-fg">
        {{ row.title || row.thread_id }}
      </div>

      <div class="w-24 shrink-0 truncate text-right text-[13px] text-fg-muted">
        {{ categoryLabel(row.root_cause_category).text }}
      </div>

      <div class="flex w-24 shrink-0 justify-end">
        <StatusBadge
          v-if="row.verification_verdict"
          :label="verdictLabel(row.verification_verdict)"
        />
        <span v-else class="text-xs text-fg-subtle">—</span>
      </div>

      <div class="w-24 shrink-0 text-right text-xs text-fg-subtle tabular-nums">
        {{ formatRelative(row.created_at) }}
      </div>

      <IconNext :size="16" :stroke-width="1.75" class="shrink-0 text-fg-subtle" />
    </button>
  </div>
</template>

<script setup lang="ts">
import EmptyState from '@/components/base/EmptyState.vue'
import StatusBadge from '@/components/base/StatusBadge.vue'
import { IconNext } from '@/design/icons'
import { categoryLabel, sessionStatusLabel, verdictLabel } from '@/design/labels'
import type { IncidentSessionSummary } from '@/types/incident'
import { formatRelative } from '@/utils/formatters'

defineProps<{
  items: IncidentSessionSummary[]
  loading: boolean
}>()

const emit = defineEmits<{
  (e: 'select', threadId: string): void
}>()
</script>
