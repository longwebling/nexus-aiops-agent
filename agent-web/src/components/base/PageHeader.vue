<template>
  <header class="mb-6">
    <nav
      v-if="breadcrumbs && breadcrumbs.length > 0"
      class="mb-2 flex items-center gap-1.5 text-xs text-fg-subtle"
      aria-label="Breadcrumb"
    >
      <template v-for="(item, idx) in breadcrumbs" :key="idx">
        <IconNext v-if="idx > 0" :size="14" :stroke-width="1.75" class="shrink-0 text-fg-subtle" />
        <RouterLink
          v-if="item.to && idx < breadcrumbs.length - 1"
          :to="item.to"
          class="text-fg-muted no-underline transition-colors hover:text-fg"
        >
          {{ item.label }}
        </RouterLink>
        <span v-else class="truncate text-fg-muted">
          {{ item.label }}
        </span>
      </template>
    </nav>

    <div class="flex items-start justify-between gap-4">
      <div class="min-w-0 flex-1">
        <div class="flex items-center gap-3">
          <h1 class="m-0 truncate text-xl font-semibold tracking-tight text-fg">
            {{ title }}
          </h1>
          <slot name="badge" />
        </div>
        <p v-if="subtitle" class="mt-1.5 mb-0 text-sm leading-6 text-fg-muted">
          {{ subtitle }}
        </p>
        <div v-if="$slots.meta" class="mt-2 flex flex-wrap items-center gap-x-2.5 gap-y-1 text-[13px] text-fg-muted">
          <slot name="meta" />
        </div>
      </div>

      <div v-if="$slots.actions" class="flex shrink-0 items-center gap-2.5">
        <slot name="actions" />
      </div>
    </div>
  </header>
</template>

<script setup lang="ts">
import { RouterLink, type RouteLocationRaw } from 'vue-router'
import { IconNext } from '@/design/icons'

defineProps<{
  title: string
  subtitle?: string
  breadcrumbs?: Array<{ label: string; to?: RouteLocationRaw }>
}>()
</script>
