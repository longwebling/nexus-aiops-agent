<template>
  <dl class="m-0 divide-y divide-line">
    <div
      v-for="(item, idx) in items"
      :key="idx"
      class="flex items-start justify-between gap-4 py-2.5 first:pt-0 last:pb-0 text-[13px]"
    >
      <dt class="shrink-0 text-fg-muted">{{ item.label }}</dt>
      <dd class="m-0 min-w-0 text-right text-fg break-all">
        <CopyableId
          v-if="item.copyable && item.value"
          :value="String(item.value)"
        />
        <span
          v-else
          :class="item.mono ? 'font-mono text-xs text-fg' : 'text-fg'"
        >
          {{ item.value !== null && item.value !== undefined && item.value !== '' ? item.value : '—' }}
        </span>
      </dd>
    </div>
  </dl>
</template>

<script setup lang="ts">
import CopyableId from './CopyableId.vue'

export interface KeyValueItem {
  label: string
  value?: string | number | null
  mono?: boolean
  copyable?: boolean
}

defineProps<{
  items: KeyValueItem[]
}>()
</script>
