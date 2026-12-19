<template>
  <component
    :is="to ? RouterLink : 'div'"
    :to="to"
    class="block rounded-lg border border-line bg-surface p-6 no-underline transition-colors"
    :class="isInteractive ? 'cursor-pointer hover:border-line-strong hover:bg-surface-2' : ''"
    @click="handleClick"
  >
    <div class="flex items-center justify-between gap-2">
      <span class="text-[13px] text-fg-muted">{{ label }}</span>
      <component
        :is="icon"
        v-if="icon"
        :size="20"
        :stroke-width="1.75"
        class="shrink-0"
        :class="iconToneClass"
      />
    </div>

    <div
      class="mt-3 text-3xl font-semibold leading-none tracking-tight tabular-nums"
      :class="valueToneClass"
    >
      {{ value }}
    </div>

    <div v-if="hint" class="mt-2.5 truncate text-xs text-fg-subtle">
      {{ hint }}
    </div>
  </component>
</template>

<script setup lang="ts">
import { computed, type Component } from 'vue'
import { RouterLink, type RouteLocationRaw } from 'vue-router'
import type { Tone } from '@/design/labels'

const props = withDefaults(
  defineProps<{
    label: string
    value: string | number
    hint?: string
    icon?: Component
    tone?: Tone
    to?: RouteLocationRaw
    clickable?: boolean
  }>(),
  {
    tone: 'neutral',
    clickable: false
  }
)

const emit = defineEmits<{
  (e: 'click'): void
}>()

const isInteractive = computed(() => Boolean(props.to) || props.clickable)

const valueToneClass = computed(() => {
  switch (props.tone) {
    case 'brand':
      return 'text-brand'
    case 'success':
      return 'text-success'
    case 'warning':
      return 'text-warning'
    case 'danger':
      return 'text-danger'
    default:
      return 'text-fg'
  }
})

const iconToneClass = computed(() => {
  switch (props.tone) {
    case 'brand':
      return 'text-brand'
    case 'success':
      return 'text-success'
    case 'warning':
      return 'text-warning'
    case 'danger':
      return 'text-danger'
    default:
      return 'text-fg-muted'
  }
})

function handleClick() {
  if (props.clickable) {
    emit('click')
  }
}
</script>
