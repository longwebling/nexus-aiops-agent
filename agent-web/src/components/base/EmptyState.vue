<template>
  <div class="flex flex-col items-center justify-center py-12 px-6 text-center">
    <component
      :is="icon || IconEmpty"
      :size="32"
      :stroke-width="1.5"
      class="text-fg-subtle"
    />
    <div class="mt-3 text-sm font-medium text-fg">
      {{ title }}
    </div>
    <p v-if="description" class="mt-1.5 mb-0 max-w-md text-[13px] leading-6 text-fg-muted">
      {{ description }}
    </p>
    <div v-if="$slots.actions" class="mt-4 flex items-center justify-center gap-2.5">
      <slot name="actions" />
    </div>
  </div>
</template>

<script setup lang="ts">
import type { Component } from 'vue'
import { IconEmpty } from '@/design/icons'

defineProps<{
  icon?: Component
  title: string
  description?: string
}>()
</script>
