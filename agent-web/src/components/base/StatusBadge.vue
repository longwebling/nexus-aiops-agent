<template>
  <span
    class="inline-flex items-center gap-1.5 rounded-full font-medium leading-none whitespace-nowrap"
    :class="[sizeClass, toneClasses.wrapper]"
  >
    <span class="h-1.5 w-1.5 shrink-0 rounded-full" :class="toneClasses.dot" />
    <span>{{ resolvedText }}</span>
  </span>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { LabelMeta, Tone } from '@/design/labels'

const props = withDefaults(
  defineProps<{
    label?: LabelMeta
    text?: string
    tone?: Tone
    size?: 'sm' | 'md'
  }>(),
  {
    size: 'sm'
  }
)

const resolvedText = computed(() => props.label?.text ?? props.text ?? '—')
const resolvedTone = computed<Tone>(() => props.label?.tone ?? props.tone ?? 'neutral')

const sizeClass = computed(() =>
  props.size === 'md' ? 'px-3 py-1 text-sm' : 'px-2.5 py-1 text-xs'
)

const toneClasses = computed(() => {
  switch (resolvedTone.value) {
    case 'brand':
      return { wrapper: 'bg-brand-soft text-brand', dot: 'bg-brand' }
    case 'success':
      return { wrapper: 'bg-success-soft text-success', dot: 'bg-success' }
    case 'warning':
      return { wrapper: 'bg-warning-soft text-warning', dot: 'bg-warning' }
    case 'danger':
      return { wrapper: 'bg-danger-soft text-danger', dot: 'bg-danger' }
    default:
      return { wrapper: 'bg-surface-2 text-fg-muted', dot: 'bg-fg-subtle' }
  }
})
</script>
