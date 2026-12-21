<template>
  <AppCard title="异常自动巡检哨兵" :icon="IconBrand">
    <template #actions>
      <span
        class="inline-flex items-center gap-1.5 rounded-full border border-line bg-surface-2 px-2.5 py-1 text-xs"
        :class="promBadgeClass"
      >
        <span class="h-1.5 w-1.5 rounded-full" :class="promDotClass" />
        <span>{{ promBadgeText }}</span>
      </span>

      <el-button plain size="small" :loading="checking" @click="handleCheckNow">
        <span class="inline-flex items-center gap-1.5">
          <IconRefresh v-if="!checking" :size="14" :stroke-width="1.75" />
          <span>立即巡检</span>
        </span>
      </el-button>

      <el-button plain size="small" :loading="resetting" @click="handleResetCooldown">
        <span class="inline-flex items-center gap-1.5">
          <IconRecover v-if="!resetting" :size="14" :stroke-width="1.75" />
          <span>重置冷却</span>
        </span>
      </el-button>
    </template>

    <!-- Control Strip -->
    <div
      class="mb-4 flex flex-wrap items-center justify-between gap-4 rounded-md bg-surface-2 px-4 py-3 text-[13px]"
    >
      <div class="flex flex-wrap items-center gap-6">
        <label class="flex cursor-pointer items-center gap-2.5 text-fg">
          <el-switch
            :model-value="watchdogStatus?.enabled ?? false"
            :loading="updating"
            size="small"
            @change="handleToggleWatchdog"
          />
          <span class="font-medium">自动监测触发排障</span>
        </label>

        <span class="text-xs text-fg-subtle">
          每 {{ pollSeconds }}s 采样 Prometheus · 连续
          {{ watchdogStatus?.consecutiveBreachesRequired ?? 2 }} 次超标确认 ·
          Alertmanager + Watchdog 双通道防风暴
        </span>
      </div>

      <div class="flex flex-wrap items-center gap-3">
        <label class="flex cursor-pointer items-center gap-2.5 text-fg">
          <el-switch
            :model-value="watchdogStatus?.autoRemediationEnabled ?? false"
            :loading="updating"
            size="small"
            @change="handleToggleAutoRemediation"
          />
          <span class="font-medium">受控自动修复</span>
        </label>

        <span
          class="inline-flex items-center rounded-full px-2 py-0.5 text-xs font-medium"
          :class="
            watchdogStatus?.autoRemediationEnabled
              ? 'bg-warning-soft text-warning'
              : 'bg-surface text-fg-muted border border-line'
          "
        >
          {{
            watchdogStatus?.autoRemediationEnabled
              ? `策略放行 (≥${confidencePercent}%)`
              : '默认人工审批'
          }}
        </span>
      </div>
    </div>

    <!-- 5 Production Signal Rule Cards -->
    <div
      v-if="rules.length > 0"
      class="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-5"
    >
      <div
        v-for="rule in rules"
        :key="rule.alertName"
        class="flex flex-col justify-between rounded-md border border-line bg-canvas px-3.5 py-3"
      >
        <div class="flex items-start justify-between gap-2">
          <span class="text-xs font-medium text-fg leading-snug">
            {{ rule.displayName }}
          </span>
          <span
            class="shrink-0 rounded-full px-2 py-0.5 text-[11px] font-medium"
            :class="ruleStatusBadgeClass(rule.status)"
          >
            {{ ruleStatusText(rule.status) }}
          </span>
        </div>

        <div class="mt-2.5 flex items-baseline justify-between gap-2">
          <span class="font-mono text-base font-semibold tabular-nums text-fg">
            {{ formatMetricValue(rule.currentValue) }}
            <span class="text-xs font-normal text-fg-subtle">{{ rule.unit }}</span>
          </span>
          <span class="font-mono text-[11px] tabular-nums text-fg-subtle">
            阈值 &gt; {{ rule.threshold }}{{ rule.unit }}
          </span>
        </div>

        <div class="mt-2 flex items-center justify-between text-[11px] text-fg-subtle">
          <span class="font-mono">{{ rule.severity }}</span>
          <span class="tabular-nums">
            连续 {{ rule.consecutiveBreaches }}/{{ rule.requiredBreaches }}
          </span>
        </div>
      </div>
    </div>

    <div
      v-else
      class="rounded-md border border-dashed border-line px-4 py-5 text-center text-xs text-fg-subtle"
    >
      {{ watchdogError || '正在获取异常巡检哨兵状态…' }}
    </div>

    <!-- Latest Auto-Triggered Incident Strip -->
    <div
      v-if="watchdogStatus?.lastTriggeredThreadId"
      class="mt-4 flex flex-wrap items-center justify-between gap-2 border-t border-line pt-3 text-xs text-fg-muted"
    >
      <div class="flex items-center gap-2 min-w-0">
        <IconWarn :size="14" :stroke-width="1.75" class="shrink-0 text-warning" />
        <span class="truncate">
          最近自动触发：<span class="font-medium text-fg">{{
            watchdogStatus.lastTriggeredAlertName
          }}</span>
          <span class="ml-2 font-mono text-fg-subtle">{{
            watchdogStatus.lastTriggeredThreadId
          }}</span>
        </span>
      </div>

      <RouterLink
        :to="{
          name: 'incident-detail',
          params: { threadId: watchdogStatus.lastTriggeredThreadId }
        }"
        class="inline-flex shrink-0 items-center gap-1 text-brand no-underline hover:underline"
      >
        <span>查看最近自动排障</span>
        <IconNext :size="13" :stroke-width="1.75" />
      </RouterLink>
    </div>
  </AppCard>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import AppCard from '@/components/base/AppCard.vue'
import { ApiRequestError } from '@/api/client'
import { useAutoIncidentMonitor } from '@/composables/useAutoIncidentMonitor'
import {
  IconBrand,
  IconNext,
  IconRecover,
  IconRefresh,
  IconWarn
} from '@/design/icons'

const {
  watchdogStatus,
  watchdogError,
  checking,
  updating,
  resetting,
  updateConfig,
  checkNow,
  resetCooldown
} = useAutoIncidentMonitor()

const rules = computed(() => watchdogStatus.value?.rules ?? [])

const pollSeconds = computed(() => {
  const ms = watchdogStatus.value?.pollIntervalMs ?? 5000
  return Math.max(1, Math.round(ms / 1000))
})

const confidencePercent = computed(() =>
  Math.round((watchdogStatus.value?.autoRemediationMinConfidence ?? 0.85) * 100)
)

const promBadgeText = computed(() => {
  if (watchdogError.value || !watchdogStatus.value) return '哨兵未连接'
  return watchdogStatus.value.prometheusReachable ? 'Prometheus 已连接' : 'Prometheus 离线'
})

const promDotClass = computed(() => {
  if (watchdogError.value || !watchdogStatus.value) return 'bg-fg-subtle'
  return watchdogStatus.value.prometheusReachable ? 'bg-success' : 'bg-warning'
})

const promBadgeClass = computed(() => {
  if (watchdogError.value || !watchdogStatus.value) return 'text-fg-subtle'
  return watchdogStatus.value.prometheusReachable ? 'text-fg-muted' : 'text-warning'
})

function ruleStatusText(status: string): string {
  switch (status) {
    case 'OK':
      return '正常'
    case 'PENDING':
      return '观察中'
    case 'FIRING':
      return '告警中'
    case 'NO_DATA':
      return '离线'
    default:
      return status
  }
}

function ruleStatusBadgeClass(status: string): string {
  switch (status) {
    case 'OK':
      return 'bg-success-soft text-success'
    case 'PENDING':
      return 'bg-warning-soft text-warning'
    case 'FIRING':
      return 'bg-danger-soft text-danger'
    default:
      return 'bg-surface-2 text-fg-subtle'
  }
}

function formatMetricValue(v: number): string {
  if (!Number.isFinite(v)) return '0'
  return Number.isInteger(v) ? String(v) : v.toFixed(1)
}

async function handleToggleWatchdog(val: string | number | boolean) {
  const enabled = Boolean(val)
  try {
    await updateConfig({ enabled })
    ElMessage.success(enabled ? '已开启异常自动巡检监测' : '已暂停内置异常巡检监测')
  } catch (err) {
    ElMessage.error(err instanceof ApiRequestError ? err.message : '更新巡检开关失败')
  }
}

async function handleToggleAutoRemediation(val: string | number | boolean) {
  const enabled = Boolean(val)
  if (enabled) {
    try {
      await ElMessageBox.confirm(
        `开启后，对于由告警自动触发且根因置信度 ≥ ${confidencePercent.value}%、动作位于可逆白名单（配置回滚 / 限流 / 线程池重置 / 网关降级）的排障会话，系统将自动通过分布式锁与单次 60s HMAC 令牌放行执行并自动复检，且完整审计至 approval_record。是否确认开启？`,
        '开启受控自动修复',
        {
          confirmButtonText: '确认开启',
          cancelButtonText: '取消',
          type: 'warning'
        }
      )
    } catch {
      return
    }
  }

  try {
    await updateConfig({ autoRemediationEnabled: enabled })
    ElMessage.success(
      enabled ? '已开启受控自动修复策略（高置信度白名单自动闭环）' : '已恢复默认人工审批门禁'
    )
  } catch (err) {
    ElMessage.error(err instanceof ApiRequestError ? err.message : '更新自动修复策略失败')
  }
}

async function handleCheckNow() {
  try {
    const res = await checkNow()
    if (!res.prometheusReachable) {
      ElMessage.warning('巡检完成，但当前无法连接 Prometheus')
    } else if (res.firingCount > 0) {
      ElMessage.warning(`检测到 ${res.firingCount} 条指标异常，已进入统一防抖触发管道`)
    } else {
      ElMessage.success('巡检完成，5 项生产指标均在健康阈值内')
    }
  } catch (err) {
    ElMessage.error(err instanceof ApiRequestError ? err.message : '立即巡检失败')
  }
}

async function handleResetCooldown() {
  try {
    const res = await resetCooldown()
    ElMessage.success(`已重置冷却窗口与超标计数（清理 ${res.clearedCooldownKeys} 条去重键）`)
  } catch (err) {
    ElMessage.error(err instanceof ApiRequestError ? err.message : '重置冷却失败')
  }
}
</script>
