<template>
  <div class="space-y-6">
    <PageHeader
      title="概览"
      subtitle="注入标准故障场景，观察多 Agent 并行取证、人工审批与自动复检的完整闭环"
    >
      <template #actions>
        <el-button type="primary" @click="newDialogOpen = true">
          <span class="inline-flex items-center gap-1.5">
            <IconNew :size="16" :stroke-width="2" />
            <span>新建排障</span>
          </span>
        </el-button>
      </template>
    </PageHeader>

    <!-- 4 Key Metric Tiles -->
    <div class="grid grid-cols-4 gap-6">
      <MetricTile
        label="靶机状态"
        :value="targetTileValue"
        :hint="targetTileHint"
        :tone="targetTileTone"
        :icon="IconService"
        clickable
        @click="snapshotDrawerOpen = true"
      />

      <MetricTile
        label="进行中会话"
        :value="inProgressCount !== null ? inProgressCount : '—'"
        hint="排查 / 修复 / 复检中"
        :tone="inProgressCount && inProgressCount > 0 ? 'brand' : 'neutral'"
        :icon="IconLatency"
        to="/incidents?status=RUNNING"
      />

      <MetricTile
        label="待审批"
        :value="pendingCount"
        hint="点击查看待审批会话 →"
        :tone="pendingCount > 0 ? 'warning' : 'neutral'"
        :icon="IconApprovalPending"
        to="/incidents?status=WAITING_APPROVAL"
      />

      <MetricTile
        label="近期恢复率"
        :value="recoveryRateText"
        :hint="recoveryHint"
        :tone="recoveryTone"
        :icon="IconVerify"
      />
    </div>

    <!-- Autonomous Anomaly Watchdog & Auto-Remediation Policy -->
    <WatchdogPanel />

    <!-- Fault Drill Scenarios -->
    <AppCard title="故障演练场景" :icon="IconInject">
      <template #actions>
        <el-button plain @click="optionsOpen = !optionsOpen">
          <span class="inline-flex items-center gap-1.5">
            <IconOptions :size="15" :stroke-width="1.75" />
            <span>演练选项</span>
            <IconCollapse v-if="optionsOpen" :size="14" :stroke-width="1.75" />
            <IconExpand v-else :size="14" :stroke-width="1.75" />
          </span>
        </el-button>

        <el-button plain :loading="recovering" @click="handleRecover">
          <span class="inline-flex items-center gap-1.5">
            <IconRecover v-if="!recovering" :size="15" :stroke-width="1.75" />
            <span>恢复健康基线</span>
          </span>
        </el-button>
      </template>

      <div
        v-if="optionsOpen"
        class="mb-4 flex flex-wrap items-center gap-8 rounded-md bg-surface-2 px-4 py-3 text-[13px] text-fg-muted"
      >
        <label class="flex cursor-pointer items-center gap-2.5">
          <el-switch v-model="drillOptions.autoTraffic" size="small" />
          <span>自动产生流量</span>
        </label>

        <label class="flex cursor-pointer items-center gap-2.5">
          <el-switch v-model="drillOptions.autoInvestigate" size="small" />
          <span>注入后立即排障</span>
        </label>

        <span class="text-xs text-fg-subtle">
          关闭「注入后立即排障」可模拟真实线上故障，验证巡检哨兵 / Alertmanager 零点击自动发现
        </span>
      </div>

      <ScenarioList
        :active-scenarios="chaosStatus?.activeScenarios ?? []"
        :injecting-code="injectingCode"
        @inject="handleInject"
      />
    </AppCard>

    <!-- Recent Sessions -->
    <AppCard title="最近排障" :icon="IconTimeline">
      <template #actions>
        <RouterLink
          to="/incidents"
          class="inline-flex items-center gap-1 text-[13px] text-brand no-underline hover:underline"
        >
          <span>查看全部</span>
          <IconNext :size="14" :stroke-width="1.75" />
        </RouterLink>
      </template>

      <RecentSessionList
        :items="recentSessions"
        :loading="metricsLoading"
        @select="openSession"
      />
    </AppCard>

    <!-- Architecture Capability Note -->
    <p class="m-0 pt-2 text-center text-xs text-fg-subtle">
      分诊路由 → 4 路 MCP 并行取证 → 证据汇聚 → 人工审批 → 自动复检
    </p>

    <!-- New Investigation Modal -->
    <NewInvestigationDialog
      v-model="newDialogOpen"
      @started="handleInvestigationStarted"
    />

    <!-- Target Runtime Snapshot Drawer -->
    <el-drawer
      v-model="snapshotDrawerOpen"
      title="靶机运行态快照"
      size="460px"
    >
      <div v-if="chaosStatus" class="space-y-6">
        <div>
          <h3 class="mt-0 mb-3 text-sm font-semibold text-fg">服务概览</h3>
          <KeyValueList :items="targetSummaryItems" />
        </div>

        <div>
          <h3 class="mt-0 mb-3 text-sm font-semibold text-fg">运行时配置</h3>
          <div class="rounded-md bg-surface-2 p-4">
            <KeyValueList :items="runtimeConfigItems" />
          </div>
        </div>

        <div>
          <h3 class="mt-0 mb-3 text-sm font-semibold text-fg">活跃接口限流</h3>
          <div class="rounded-md bg-surface-2 p-4">
            <KeyValueList
              v-if="rateLimitItems.length > 0"
              :items="rateLimitItems"
            />
            <div v-else class="text-[13px] text-fg-subtle">暂无活跃限流规则</div>
          </div>
        </div>
      </div>

      <EmptyState
        v-else
        title="靶机状态不可用"
        :description="chaosError || '请确认后端服务与靶机服务均已启动'"
      >
        <template #actions>
          <el-button plain @click="refreshChaos">重新检查</el-button>
        </template>
      </EmptyState>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import AppCard from '@/components/base/AppCard.vue'
import EmptyState from '@/components/base/EmptyState.vue'
import KeyValueList, { type KeyValueItem } from '@/components/base/KeyValueList.vue'
import MetricTile from '@/components/base/MetricTile.vue'
import PageHeader from '@/components/base/PageHeader.vue'
import RecentSessionList from '@/components/overview/RecentSessionList.vue'
import ScenarioList from '@/components/overview/ScenarioList.vue'
import WatchdogPanel from '@/components/overview/WatchdogPanel.vue'
import NewInvestigationDialog from '@/components/shared/NewInvestigationDialog.vue'
import { apiClient, ApiRequestError } from '@/api/client'
import { useAutoIncidentMonitor } from '@/composables/useAutoIncidentMonitor'
import { useChaosStatus } from '@/composables/useChaosStatus'
import { usePendingApprovals } from '@/composables/usePendingApprovals'
import {
  IconApprovalPending,
  IconCollapse,
  IconExpand,
  IconInject,
  IconLatency,
  IconNew,
  IconNext,
  IconOptions,
  IconRecover,
  IconService,
  IconTimeline,
  IconVerify
} from '@/design/icons'
import type { Tone } from '@/design/labels'
import type { IncidentSessionSummary, ScenarioMetadata } from '@/types/incident'

const DRILL_OPTIONS_KEY = 'nexus.drill.options'

function loadDrillOptions(): { autoTraffic: boolean; autoInvestigate: boolean } {
  try {
    const raw = localStorage.getItem(DRILL_OPTIONS_KEY)
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<{
        autoTraffic: boolean
        autoInvestigate: boolean
      }>
      return {
        autoTraffic: parsed.autoTraffic ?? true,
        autoInvestigate: parsed.autoInvestigate ?? true
      }
    }
  } catch {
    // Fallback to defaults
  }
  return { autoTraffic: true, autoInvestigate: true }
}

const router = useRouter()
const {
  status: chaosStatus,
  error: chaosError,
  injectingCode,
  recovering,
  refresh: refreshChaos,
  inject: injectChaos,
  recover: recoverChaos
} = useChaosStatus()
const { count: pendingCount, refresh: refreshPending } = usePendingApprovals()
const { incidentVersion } = useAutoIncidentMonitor()

watch(incidentVersion, () => {
  void fetchDashboardData()
  void refreshPending()
})

const drillOptions = reactive(loadDrillOptions())
const optionsOpen = ref(false)
const newDialogOpen = ref(false)
const snapshotDrawerOpen = ref(false)

watch(
  drillOptions,
  (val) => {
    try {
      localStorage.setItem(DRILL_OPTIONS_KEY, JSON.stringify(val))
    } catch {
      // Ignore storage failures
    }
  },
  { deep: true }
)

const metricsLoading = ref(false)
const inProgressCount = ref<number | null>(null)
const recentSessions = ref<IncidentSessionSummary[]>([])
const recoveryRatePercent = ref<number | null>(null)
const sampleSize = ref(0)

const targetTileValue = computed(() => {
  if (chaosError.value || !chaosStatus.value) return '未连接'
  const n = chaosStatus.value.activeScenarios?.length ?? 0
  return n === 0 ? '健康' : `${n} 个故障`
})

const targetTileTone = computed<Tone>(() => {
  if (chaosError.value || !chaosStatus.value) return 'neutral'
  return (chaosStatus.value.activeScenarios?.length ?? 0) > 0 ? 'danger' : 'success'
})

const targetTileHint = computed(() => {
  if (chaosError.value) return '点击查看连接状态'
  const tp = chaosStatus.value?.threadPool
  if (tp) {
    return `线程池 ${tp.activeThreads}/${tp.maxThreads} · 排队 ${tp.queuedTasks}`
  }
  return '点击查看运行时配置'
})

const recoveryRateText = computed(() =>
  recoveryRatePercent.value !== null ? `${recoveryRatePercent.value}%` : '—'
)

const recoveryHint = computed(() =>
  sampleSize.value > 0 ? `最近 ${sampleSize.value} 次会话` : '暂无可统计复检记录'
)

const recoveryTone = computed<Tone>(() => {
  if (recoveryRatePercent.value === null) return 'neutral'
  if (recoveryRatePercent.value >= 80) return 'success'
  if (recoveryRatePercent.value >= 50) return 'warning'
  return 'danger'
})

const targetSummaryItems = computed<KeyValueItem[]>(() => {
  const s = chaosStatus.value
  if (!s) return []
  return [
    {
      label: '激活故障',
      value: s.activeScenarios.length > 0 ? s.activeScenarios.join('，') : '无（健康）'
    },
    {
      label: '自动流量发生器',
      value: s.autoTrafficEnabled ? '运行中' : '已停止'
    },
    {
      label: '业务线程池',
      value: s.threadPool
        ? `${s.threadPool.poolName} (${s.threadPool.activeThreads}/${s.threadPool.maxThreads}，排队 ${s.threadPool.queuedTasks})`
        : '—',
      mono: true
    }
  ]
})

const runtimeConfigItems = computed<KeyValueItem[]>(() => {
  const configs = chaosStatus.value?.configs ?? {}
  return Object.entries(configs).map(([k, v]) => ({
    label: k,
    value: v,
    mono: true
  }))
})

const rateLimitItems = computed<KeyValueItem[]>(() => {
  const limits = chaosStatus.value?.rateLimits ?? {}
  return Object.entries(limits).map(([ep, lim]) => ({
    label: ep,
    value: `${lim.qpsLimit} QPS`,
    mono: true
  }))
})

async function fetchDashboardData() {
  metricsLoading.value = true
  try {
    const results = await Promise.allSettled([
      apiClient.listIncidents({ status: 'RUNNING', page: 0, size: 1 }),
      apiClient.listIncidents({ status: 'EXECUTING_OPS', page: 0, size: 1 }),
      apiClient.listIncidents({ status: 'VERIFYING', page: 0, size: 1 }),
      apiClient.listIncidents({ page: 0, size: 50 })
    ])

    const activeResults = results.slice(0, 3)
    if (activeResults.some((r) => r.status === 'fulfilled')) {
      inProgressCount.value = activeResults.reduce(
        (acc, r) => acc + (r.status === 'fulfilled' ? r.value.total ?? 0 : 0),
        0
      )
    } else {
      inProgressCount.value = null
    }

    const recentRes = results[3]
    if (recentRes.status === 'fulfilled') {
      const items = recentRes.value.items ?? []
      recentSessions.value = items.slice(0, 5)
      sampleSize.value = items.length

      const verifiedItems = items.filter(
        (it) => it.verification_verdict && it.verification_verdict !== 'SKIPPED'
      )
      if (verifiedItems.length > 0) {
        const recovered = verifiedItems.filter(
          (it) => it.verification_verdict === 'VERIFIED_RECOVERED'
        ).length
        recoveryRatePercent.value = Math.round((recovered / verifiedItems.length) * 100)
      } else {
        recoveryRatePercent.value = null
      }
    }
  } finally {
    metricsLoading.value = false
  }
}

async function handleInject(scenario: ScenarioMetadata) {
  try {
    const resp = await injectChaos({
      scenarioCode: scenario.code,
      autoTraffic: drillOptions.autoTraffic,
      autoInvestigate: drillOptions.autoInvestigate
    })
    void refreshPending()
    if (resp.investigation?.threadId) {
      ElMessage.success('故障已注入，正在进入排障详情')
      await router.push({
        name: 'incident-detail',
        params: { threadId: resp.investigation.threadId },
        state: { fresh: true, title: `故障演练：${scenario.title}` }
      })
    } else {
      ElMessage.success('故障已注入，等待异常巡检哨兵 / Alertmanager 自动发现（约 10–15s）')
      void fetchDashboardData()
    }
  } catch (err) {
    const msg =
      err instanceof ApiRequestError
        ? err.message
        : '故障注入失败，请确认后端服务与靶机均已启动'
    ElMessage.error(msg)
  }
}

async function handleRecover() {
  try {
    await ElMessageBox.confirm(
      '将清除所有活跃故障注入并重置靶机动态配置与限流规则，是否继续？',
      '恢复健康基线',
      {
        confirmButtonText: '确认恢复',
        cancelButtonText: '取消',
        type: 'warning'
      }
    )
  } catch {
    return
  }

  try {
    await recoverChaos()
    ElMessage.success('靶机已恢复至健康基线')
  } catch (err) {
    const msg = err instanceof ApiRequestError ? err.message : '恢复靶机失败'
    ElMessage.error(msg)
  }
}

function handleInvestigationStarted(payload: { threadId: string; title: string }) {
  void refreshPending()
  void router.push({
    name: 'incident-detail',
    params: { threadId: payload.threadId },
    state: { fresh: true, title: payload.title }
  })
}

function openSession(threadId: string) {
  void router.push({ name: 'incident-detail', params: { threadId } })
}

onMounted(() => {
  void fetchDashboardData()
})
</script>
