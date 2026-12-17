<template>
  <section class="rounded-xl border border-slate-800 bg-slate-900/90 p-4 shadow-lg">
    <div class="flex flex-wrap items-center justify-between gap-3 border-b border-slate-800 pb-3">
      <div class="flex items-center gap-3">
        <div class="flex h-9 w-9 items-center justify-center rounded-lg bg-cyan-500/15 text-cyan-400">
          <el-icon :size="20"><Cpu /></el-icon>
        </div>
        <div>
          <h2 class="text-base font-semibold text-slate-100">
            故障一键演练与靶机控制栏
          </h2>
          <p class="text-xs text-slate-400">
            target-demo-service (8082) · 5 大标准故障场景注入 / 实时探针状态 / 手动触发排障
          </p>
        </div>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <el-button
          type="primary"
          plain
          size="small"
          :icon="EditPen"
          @click="manualDrawerOpen = true"
        >
          手动发起排障
        </el-button>
        <el-button
          size="small"
          :icon="Refresh"
          :loading="statusLoading"
          @click="refreshStatus"
        >
          刷新靶机状态
        </el-button>
        <el-button
          type="success"
          plain
          size="small"
          :icon="CircleCheck"
          :loading="recoverLoading"
          @click="handleRecover"
        >
          一键恢复健康基线
        </el-button>
      </div>
    </div>

    <!-- 5 Scenario Quick-Select Cards -->
    <div class="mt-3 grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-5">
      <button
        v-for="item in CHAOS_SCENARIOS"
        :key="item.code"
        type="button"
        class="group relative flex flex-col justify-between rounded-lg border p-3 text-left transition-all"
        :class="[
          selectedScenario === item.code
            ? 'border-cyan-500 bg-cyan-950/35 shadow-sm shadow-cyan-500/20'
            : 'border-slate-800 bg-slate-950/70 hover:border-slate-700 hover:bg-slate-900',
          isScenarioActive(item.code) ? 'ring-1 ring-rose-500/70' : ''
        ]"
        @click="selectedScenario = item.code"
      >
        <div>
          <div class="flex items-center justify-between gap-1.5">
            <span class="font-mono text-xs font-semibold text-cyan-300">
              {{ item.shortName }}
            </span>
            <el-tag
              v-if="isScenarioActive(item.code)"
              type="danger"
              size="small"
              effect="dark"
            >
              注入中
            </el-tag>
          </div>
          <div class="mt-1 text-xs font-medium text-slate-100">
            {{ item.title }}
          </div>
          <p class="mt-1 line-clamp-2 text-[11px] leading-relaxed text-slate-400">
            {{ item.description }}
          </p>
        </div>
        <div class="mt-2 flex items-center justify-between border-t border-slate-800/80 pt-1.5 font-mono text-[10px] text-slate-400">
          <span class="truncate">{{ item.endpoint }}</span>
          <span class="ml-1 shrink-0 text-amber-400">{{ item.expectedTool }}</span>
        </div>
      </button>
    </div>

    <!-- Action Bar + Live Target Telemetry -->
    <div class="mt-3 flex flex-wrap items-center justify-between gap-3 rounded-lg border border-slate-800/90 bg-slate-950/80 px-3.5 py-2.5">
      <div class="flex flex-wrap items-center gap-4">
        <div class="flex items-center gap-2">
          <span class="text-xs text-slate-400">当前选中:</span>
          <span class="rounded bg-slate-800 px-2 py-0.5 font-mono text-xs text-cyan-300">
            {{ selectedScenario }}
          </span>
        </div>

        <label class="flex cursor-pointer items-center gap-2 text-xs text-slate-300">
          <el-switch v-model="autoTraffic" size="small" />
          <span>自动流量发生器 (autoTraffic)</span>
        </label>

        <label class="flex cursor-pointer items-center gap-2 text-xs text-slate-300">
          <el-switch v-model="autoInvestigate" size="small" />
          <span>注入后自动触发 AI 排障 (autoInvestigate)</span>
        </label>

        <el-button
          type="danger"
          size="small"
          :icon="Lightning"
          :loading="injectLoading"
          @click="handleInject"
        >
          一键注入故障
        </el-button>
      </div>

      <!-- Live Target Status Indicators -->
      <div class="flex flex-wrap items-center gap-2 text-xs">
        <template v-if="chaosStatus">
          <span class="inline-flex items-center gap-1.5 rounded-md border border-slate-800 bg-slate-900 px-2 py-1">
            <span
              class="h-2 w-2 rounded-full"
              :class="chaosStatus.activeScenarios.length > 0 ? 'animate-pulse bg-rose-500' : 'bg-emerald-400'"
            />
            <span class="text-slate-400">激活故障:</span>
            <span class="font-mono font-medium text-slate-100">
              {{ chaosStatus.activeScenarios.length > 0 ? chaosStatus.activeScenarios.join(', ') : 'HEALTHY (0)' }}
            </span>
          </span>

          <span class="inline-flex items-center gap-1.5 rounded-md border border-slate-800 bg-slate-900 px-2 py-1">
            <span class="text-slate-400">流量:</span>
            <el-tag :type="chaosStatus.autoTrafficEnabled ? 'warning' : 'info'" size="small">
              {{ chaosStatus.autoTrafficEnabled ? 'TRAFFIC ON' : 'IDLE' }}
            </el-tag>
          </span>

          <span
            v-if="chaosStatus.threadPool"
            class="inline-flex items-center gap-1.5 rounded-md border border-slate-800 bg-slate-900 px-2 py-1 font-mono"
          >
            <span class="text-slate-400">{{ chaosStatus.threadPool.poolName }}:</span>
            <span
              :class="
                chaosStatus.threadPool.queuedTasks > 0 ||
                chaosStatus.threadPool.activeThreads >= chaosStatus.threadPool.maxThreads
                  ? 'text-amber-400'
                  : 'text-emerald-400'
              "
            >
              {{ chaosStatus.threadPool.activeThreads }}/{{ chaosStatus.threadPool.maxThreads }}
              (Q:{{ chaosStatus.threadPool.queuedTasks }})
            </span>
          </span>

          <el-popover placement="bottom-end" :width="380" trigger="click">
            <template #reference>
              <el-button size="small" text type="info">
                配置与限流快照 ({{ Object.keys(chaosStatus.configs || {}).length }})
              </el-button>
            </template>
            <div class="space-y-2 text-xs">
              <div class="font-semibold text-slate-200">Runtime Configs</div>
              <div class="max-h-44 overflow-auto rounded bg-slate-950 p-2 font-mono text-[11px] text-slate-300">
                <div v-for="(val, key) in chaosStatus.configs" :key="key" class="flex justify-between gap-2 py-0.5">
                  <span class="text-slate-400">{{ key }}</span>
                  <span class="text-cyan-300">{{ val }}</span>
                </div>
              </div>
              <div class="font-semibold text-slate-200">Active Rate Limits</div>
              <div class="rounded bg-slate-950 p-2 font-mono text-[11px] text-slate-300">
                <div v-if="Object.keys(chaosStatus.rateLimits || {}).length === 0" class="text-slate-500">
                  暂无活跃接口限流规则
                </div>
                <div v-for="(lim, ep) in chaosStatus.rateLimits" :key="ep" class="flex justify-between py-0.5">
                  <span>{{ ep }}</span>
                  <span class="text-amber-300">{{ lim.qpsLimit }} QPS</span>
                </div>
              </div>
            </div>
          </el-popover>
        </template>
        <span v-else class="text-slate-500">
          {{ statusError ? `靶机状态不可达: ${statusError}` : '正在查询靶机状态...' }}
        </span>
      </div>
    </div>

    <!-- Manual Investigation Drawer -->
    <el-drawer
      v-model="manualDrawerOpen"
      title="手动发起智能排障会话 (POST /api/v1/incidents/investigate)"
      size="500px"
    >
      <div class="space-y-4">
        <div>
          <div class="mb-1.5 text-xs font-medium text-slate-400">快捷预设问题描述</div>
          <div class="flex flex-wrap gap-1.5">
            <el-button
              v-for="preset in queryPresets"
              :key="preset.label"
              size="small"
              plain
              @click="applyPreset(preset)"
            >
              {{ preset.label }}
            </el-button>
          </div>
        </div>

        <el-form label-position="top" :model="manualForm">
          <el-form-item label="排障标题 (title，可选)">
            <el-input
              v-model="manualForm.title"
              placeholder="例如：订单查询接口 P99 延迟突增告警"
            />
          </el-form-item>

          <el-form-item label="目标服务 (targetService)">
            <el-input v-model="manualForm.targetService" placeholder="target-demo-service" />
          </el-form-item>

          <el-form-item label="回溯时间窗 (lookbackMinutes)">
            <el-input-number v-model="manualForm.lookbackMinutes" :min="1" :max="180" />
          </el-form-item>

          <el-form-item label="故障现象描述 (query，必填)" required>
            <el-input
              v-model="manualForm.query"
              type="textarea"
              :rows="5"
              placeholder="描述异常接口、报错信息、指标突增现象..."
            />
          </el-form-item>
        </el-form>

        <div class="flex justify-end gap-2 pt-2">
          <el-button @click="manualDrawerOpen = false">取消</el-button>
          <el-button
            type="primary"
            :loading="manualSubmitting"
            @click="submitManualInvestigation"
          >
            启动排障并连接 SSE
          </el-button>
        </div>
      </div>
    </el-drawer>
  </section>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { CircleCheck, Cpu, EditPen, Lightning, Refresh } from '@element-plus/icons-vue'
import { apiClient, ApiRequestError } from '@/api/client'
import { CHAOS_SCENARIOS, type ChaosStatus, type FaultScenarioCode } from '@/types/incident'

const emit = defineEmits<{
  (e: 'investigation-started', payload: { threadId: string; title: string }): void
}>()

const selectedScenario = ref<FaultScenarioCode>('SCENARIO_01_SLOW_SQL')
const autoTraffic = ref(true)
const autoInvestigate = ref(true)

const chaosStatus = ref<ChaosStatus | null>(null)
const statusLoading = ref(false)
const statusError = ref('')
const injectLoading = ref(false)
const recoverLoading = ref(false)

const manualDrawerOpen = ref(false)
const manualSubmitting = ref(false)
const manualForm = reactive({
  title: '',
  targetService: 'target-demo-service',
  lookbackMinutes: 15,
  query:
    '线上 target-demo-service 的 /api/orders/search 接口最近 10 分钟 P99 从 80ms 飙升到 4.2s，同时出现连接池获取超时报错，请排查根因并给出止血方案。'
})

const queryPresets = [
  {
    label: 'S01 慢 SQL 延迟突增',
    title: '订单查询接口 P99 延迟突增告警',
    query:
      '线上 target-demo-service 的 /api/orders/search 接口最近 10 分钟 P99 从 80ms 飙升到 4.2s，同时出现 HikariCP 连接池获取超时报错，请排查根因并给出止血方案。'
  },
  {
    label: 'S02 促销下单 5xx',
    title: '促销下单接口 500 激增',
    query:
      '线上 /api/orders/checkout 接口 5xx 错误率飙升至 60%+，怀疑与近期代码提交或特性开关有关，请并行排查日志、Git 提交与指标。'
  },
  {
    label: 'S03 履约线程池打满',
    title: '异步履约线程池拒绝告警',
    query:
      'target-demo-service /api/orders/fulfill-async 出现大量 RejectedExecutionException，order-fulfill-pool 队列堆积，请定位根因并给出止血方案。'
  },
  {
    label: 'S05 AI 网关限流',
    title: '智能风控接口上游网关报错',
    query:
      '订单风控接口 /api/orders/ai-risk-check 报错率升高，怀疑上游 aegis-llm-gateway 触发限流或超时，请排查并提出降级策略。'
  }
]

function applyPreset(preset: { label: string; title: string; query: string }) {
  manualForm.title = preset.title
  manualForm.query = preset.query
}

function isScenarioActive(code: string): boolean {
  return Boolean(chaosStatus.value?.activeScenarios?.includes(code))
}

async function refreshStatus() {
  statusLoading.value = true
  statusError.value = ''
  try {
    chaosStatus.value = await apiClient.getChaosStatus()
  } catch (err) {
    statusError.value = err instanceof Error ? err.message : '请求失败'
  } finally {
    statusLoading.value = false
  }
}

async function handleInject() {
  injectLoading.value = true
  try {
    const resp = await apiClient.injectChaos({
      scenarioCode: selectedScenario.value,
      autoTraffic: autoTraffic.value,
      autoInvestigate: autoInvestigate.value
    })
    if (resp.chaosStatus) {
      chaosStatus.value = resp.chaosStatus
    } else {
      await refreshStatus()
    }
    if (resp.investigation?.threadId) {
      ElMessage.success(`故障已注入并启动排障会话: ${resp.investigation.threadId}`)
      emit('investigation-started', {
        threadId: resp.investigation.threadId,
        title: `故障演练排查: ${selectedScenario.value}`
      })
    } else {
      ElMessage.warning(`故障 ${selectedScenario.value} 已注入靶机（未开启自动排障）`)
    }
  } catch (err) {
    const msg = err instanceof ApiRequestError ? err.message : '故障注入失败，请确认 agent-api (8081) 与靶机 (8082) 已启动'
    ElMessage.error(msg)
  } finally {
    injectLoading.value = false
  }
}

async function handleRecover() {
  recoverLoading.value = true
  try {
    chaosStatus.value = await apiClient.recoverChaos()
    ElMessage.success('靶机故障与动态配置已一键恢复至健康基线')
  } catch (err) {
    const msg = err instanceof ApiRequestError ? err.message : '靶机恢复失败'
    ElMessage.error(msg)
  } finally {
    recoverLoading.value = false
  }
}

async function submitManualInvestigation() {
  if (!manualForm.query.trim()) {
    ElMessage.warning('请填写故障现象描述 (query)')
    return
  }
  manualSubmitting.value = true
  try {
    const res = await apiClient.startInvestigation({
      title: manualForm.title.trim() || undefined,
      query: manualForm.query.trim(),
      targetService: manualForm.targetService.trim() || 'target-demo-service',
      lookbackMinutes: manualForm.lookbackMinutes
    })
    manualDrawerOpen.value = false
    ElMessage.success(`排障会话已启动: ${res.threadId}`)
    emit('investigation-started', {
      threadId: res.threadId,
      title: manualForm.title.trim() || manualForm.query.trim().slice(0, 60)
    })
  } catch (err) {
    const msg = err instanceof ApiRequestError ? err.message : '启动排障失败'
    ElMessage.error(msg)
  } finally {
    manualSubmitting.value = false
  }
}

let pollTimer: ReturnType<typeof setInterval> | null = null

onMounted(() => {
  void refreshStatus()
  pollTimer = setInterval(() => {
    void refreshStatus()
  }, 15000)
})

onUnmounted(() => {
  if (pollTimer !== null) {
    clearInterval(pollTimer)
    pollTimer = null
  }
})

defineExpose({ refreshStatus })
</script>
