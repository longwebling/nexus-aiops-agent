<template>
  <section class="rounded-lg border border-line bg-surface" :class="paddingClass">
    <div
      v-if="$slots.header || title"
      class="flex items-center justify-between gap-4"
      :class="[
        headerSpacingClass,
        collapsible ? 'cursor-pointer select-none' : ''
      ]"
      @click="onHeaderClick"
    >
      <slot name="header">
        <div class="flex min-w-0 items-center gap-2">
          <component
            :is="icon"
            v-if="icon"
            :size="18"
            :stroke-width="1.75"
            class="shrink-0 text-fg-muted"
          />
          <h2 class="m-0 truncate text-base font-semibold text-fg">
            {{ title }}
          </h2>
        </div>
      </slot>

      <div class="flex shrink-0 items-center gap-2" @click.stop>
        <slot name="actions" />
        <button
          v-if="collapsible"
          type="button"
          class="inline-flex h-7 w-7 items-center justify-center rounded-md border-0 bg-transparent text-fg-muted transition-colors hover:bg-surface-2 hover:text-fg cursor-pointer"
          @click="isOpen = !isOpen"
        >
          <IconCollapse v-if="isOpen" :size="16" :stroke-width="1.75" />
          <IconExpand v-else :size="16" :stroke-width="1.75" />
        </button>
      </div>
    </div>

    <div v-if="!collapsible || isOpen">
      <slot />
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, type Component } from 'vue'
import { IconCollapse, IconExpand } from '@/design/icons'

const props = withDefaults(
  defineProps<{
    title?: string
    icon?: Component
    padding?: 'none' | 'md' | 'lg'
    collapsible?: boolean
    defaultOpen?: boolean
  }>(),
  {
    padding: 'md',
    collapsible: false,
    defaultOpen: true
  }
)

const isOpen = ref(props.defaultOpen)

const paddingClass = computed(() => {
  if (props.padding === 'none') return ''
  if (props.padding === 'lg') return 'p-8'
  return 'p-6'
})

const headerSpacingClass = computed(() => {
  if (props.padding === 'none') {
    return !props.collapsible || isOpen.value ? 'px-6 pt-6 pb-4' : 'px-6 py-4'
  }
  return !props.collapsible || isOpen.value ? 'mb-4' : ''
})

function onHeaderClick() {
  if (props.collapsible) {
    isOpen.value = !isOpen.value
  }
}
</script>
