<template>
  <div class="rounded-lg border border-line bg-surface px-6 py-4">
    <ol class="m-0 flex list-none items-center p-0">
      <template v-for="(step, idx) in steps" :key="step.key">
        <li class="flex shrink-0 items-center gap-2">
          <IconOk
            v-if="step.state === 'done'"
            :size="20"
            :stroke-width="1.75"
            class="shrink-0 text-success"
          />
          <IconRunning
            v-else-if="step.state === 'active'"
            :size="20"
            :stroke-width="1.75"
            class="shrink-0 animate-spin text-brand"
          />
          <IconFail
            v-else-if="step.state === 'error'"
            :size="20"
            :stroke-width="1.75"
            class="shrink-0 text-danger"
          />
          <IconSkip
            v-else-if="step.state === 'skipped'"
            :size="20"
            :stroke-width="1.75"
            class="shrink-0 text-fg-subtle"
          />
          <IconIdle
            v-else
            :size="20"
            :stroke-width="1.75"
            class="shrink-0 text-fg-subtle"
          />

          <span
            class="text-sm whitespace-nowrap"
            :class="stepTextClass(step.state)"
          >
            {{ step.label }}
          </span>
        </li>

        <li
          v-if="idx < steps.length - 1"
          aria-hidden="true"
          class="mx-3 h-px flex-1 border-0 border-t"
          :class="step.state === 'done' ? 'border-success' : 'border-line'"
        />
      </template>
    </ol>
  </div>
</template>

<script setup lang="ts">
import { IconFail, IconIdle, IconOk, IconRunning, IconSkip } from '@/design/icons'
import type { IncidentStep, StepState } from '@/utils/incidentSteps'

defineProps<{
  steps: IncidentStep[]
}>()

function stepTextClass(state: StepState): string {
  if (state === 'active') return 'font-medium text-fg'
  if (state === 'done') return 'text-fg'
  if (state === 'error') return 'font-medium text-danger'
  return 'text-fg-muted'
}
</script>
