<template>
  <div class="divide-y divide-line">
    <div
      v-for="item in CHAOS_SCENARIOS"
      :key="item.code"
      class="flex items-center justify-between gap-6 py-4 first:pt-1 last:pb-1"
      :title="`预期修复动作：${opsActionLabel(item.expectedTool)}`"
    >
      <div class="flex min-w-0 flex-1 items-start gap-3.5">
        <div class="flex h-9 w-9 shrink-0 items-center justify-center rounded-md bg-surface-2 text-fg-muted">
          <component :is="scenarioIcon(item.code)" :size="20" :stroke-width="1.75" />
        </div>

        <div class="min-w-0 flex-1">
          <div class="text-sm font-semibold text-fg">
            {{ item.title }}
          </div>
          <p class="mt-1 mb-0 truncate text-[13px] text-fg-muted">
            {{ item.description }}
          </p>
          <div class="mt-1 font-mono text-xs text-fg-subtle">
            {{ item.endpoint }}
          </div>
        </div>
      </div>

      <div class="flex shrink-0 items-center gap-3">
        <StatusBadge
          v-if="isScenarioActive(item.code)"
          text="注入中"
          tone="danger"
        />

        <el-button
          plain
          :loading="injectingCode === item.code"
          :disabled="injectingCode !== null && injectingCode !== item.code"
          @click="emit('inject', item)"
        >
          <span class="inline-flex items-center gap-1.5">
            <IconInject v-if="injectingCode !== item.code" :size="15" :stroke-width="1.75" />
            <span>注入</span>
          </span>
        </el-button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import StatusBadge from '@/components/base/StatusBadge.vue'
import { IconInject, scenarioIcon } from '@/design/icons'
import { opsActionLabel } from '@/design/labels'
import {
  CHAOS_SCENARIOS,
  type FaultScenarioCode,
  type ScenarioMetadata
} from '@/types/incident'

const props = defineProps<{
  activeScenarios: string[]
  injectingCode: FaultScenarioCode | null
}>()

const emit = defineEmits<{
  (e: 'inject', scenario: ScenarioMetadata): void
}>()

function isScenarioActive(code: string): boolean {
  return props.activeScenarios.includes(code)
}
</script>
