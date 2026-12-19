<template>
  <span class="inline-flex items-center gap-1.5 font-mono text-xs text-fg-muted">
    <span :title="value">{{ displayValue }}</span>
    <button
      type="button"
      class="inline-flex h-5 w-5 items-center justify-center rounded border-0 bg-transparent text-fg-subtle transition-colors hover:bg-surface-2 hover:text-fg cursor-pointer"
      title="复制"
      @click.stop="handleCopy"
    >
      <IconCopy :size="13" :stroke-width="1.75" />
    </button>
  </span>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { ElMessage } from 'element-plus'
import { IconCopy } from '@/design/icons'

const props = defineProps<{
  value: string
  truncate?: number
}>()

const displayValue = computed(() => {
  if (!props.truncate || props.value.length <= props.truncate) {
    return props.value
  }
  return `${props.value.slice(0, props.truncate)}…`
})

async function handleCopy() {
  try {
    await navigator.clipboard.writeText(props.value)
    ElMessage.success('已复制')
  } catch {
    ElMessage.error('复制失败')
  }
}
</script>
