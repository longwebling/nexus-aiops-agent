<template>
  <div class="flex h-screen w-screen overflow-hidden bg-canvas text-fg">
    <!-- Left Navigation Sidebar -->
    <aside class="flex w-56 shrink-0 flex-col border-r border-line bg-surface">
      <!-- Brand -->
      <RouterLink
        to="/"
        class="flex items-center gap-3 px-4 py-5 no-underline"
      >
        <div class="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-brand text-white">
          <FoxLogo :size="22" />
        </div>
        <div class="min-w-0">
          <div class="truncate text-sm font-semibold leading-tight text-fg">
            Nexus AIOps
          </div>
          <div class="mt-0.5 truncate text-xs text-fg-subtle">
            智能排障工作台
          </div>
        </div>
      </RouterLink>

      <!-- Nav Links -->
      <nav class="flex-1 space-y-1 px-3 py-2" aria-label="主导航">
        <RouterLink
          v-for="item in navItems"
          :key="item.key"
          :to="item.to"
          class="flex h-9 items-center justify-between rounded-md px-3 text-sm no-underline transition-colors"
          :class="
            activeNav === item.key
              ? 'bg-brand-soft font-medium text-fg'
              : 'text-fg-muted hover:bg-surface-2 hover:text-fg'
          "
        >
          <span class="flex items-center gap-2.5">
            <component
              :is="item.icon"
              :size="16"
              :stroke-width="1.75"
              :class="activeNav === item.key ? 'text-brand' : 'text-fg-muted'"
            />
            <span>{{ item.label }}</span>
          </span>

          <span
            v-if="item.key === 'incidents' && pendingCount > 0"
            class="inline-flex min-w-[20px] items-center justify-center rounded-full bg-warning-soft px-1.5 py-0.5 text-xs font-medium text-warning tabular-nums"
          >
            {{ pendingCount }}
          </span>
        </RouterLink>
      </nav>

      <!-- Footer: Target Service Health + Watchdog + Version -->
      <div class="border-t border-line px-4 py-3.5 text-xs space-y-1.5">
        <div class="flex items-center gap-2">
          <span class="h-2 w-2 shrink-0 rounded-full" :class="targetDotClass" />
          <span class="truncate text-fg-muted">{{ targetStatusText }}</span>
        </div>
        <div class="flex items-center gap-2">
          <span class="h-2 w-2 shrink-0 rounded-full" :class="watchdogDotClass" />
          <span class="truncate text-fg-muted">{{ watchdogStatusText }}</span>
        </div>
        <div class="pt-0.5 font-mono text-xs text-fg-subtle">
          v0.1.0
        </div>
      </div>
    </aside>

    <!-- Main Scrollable Viewport -->
    <main class="min-w-0 flex-1 overflow-y-auto bg-canvas">
      <div class="mx-auto max-w-[1360px] px-8 py-6">
        <RouterView />
      </div>
    </main>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink, RouterView, useRoute } from 'vue-router'
import FoxLogo from '@/components/base/FoxLogo.vue'
import {
  IconNavEval,
  IconNavIncidents,
  IconNavOverview
} from '@/design/icons'
import { useAutoIncidentMonitor } from '@/composables/useAutoIncidentMonitor'
import { useChaosStatus } from '@/composables/useChaosStatus'
import { usePendingApprovals } from '@/composables/usePendingApprovals'

const route = useRoute()
const { count: pendingCount } = usePendingApprovals()
const { status: chaosStatus, error: chaosError } = useChaosStatus()
const { watchdogStatus, watchdogError } = useAutoIncidentMonitor()

const navItems = [
  { key: 'overview', label: '概览', to: '/', icon: IconNavOverview },
  { key: 'incidents', label: '排障会话', to: '/incidents', icon: IconNavIncidents },
  { key: 'eval', label: '评测报告', to: '/eval', icon: IconNavEval }
] as const

const activeNav = computed(() => route.meta.nav ?? 'overview')

const activeFaultCount = computed(() => chaosStatus.value?.activeScenarios?.length ?? 0)

const targetDotClass = computed(() => {
  if (chaosError.value || !chaosStatus.value) return 'bg-fg-subtle'
  return activeFaultCount.value > 0 ? 'bg-danger' : 'bg-success'
})

const targetStatusText = computed(() => {
  if (chaosError.value) return '靶机未连接'
  if (!chaosStatus.value) return '检查靶机状态…'
  if (activeFaultCount.value > 0) return `${activeFaultCount.value} 个故障注入中`
  return '靶机正常'
})

const watchdogDotClass = computed(() => {
  if (watchdogError.value || !watchdogStatus.value) return 'bg-fg-subtle'
  if (!watchdogStatus.value.enabled) return 'bg-fg-subtle'
  if (!watchdogStatus.value.prometheusReachable) return 'bg-warning'
  return watchdogStatus.value.autoRemediationEnabled ? 'bg-brand' : 'bg-success'
})

const watchdogStatusText = computed(() => {
  if (watchdogError.value || !watchdogStatus.value) return '巡检哨兵离线'
  if (!watchdogStatus.value.enabled) return '自动巡检已暂停'
  if (!watchdogStatus.value.prometheusReachable) return '等待 Prometheus'
  return watchdogStatus.value.autoRemediationEnabled ? '自动巡检 · 自动修复开' : '自动巡检运行中'
})
</script>
