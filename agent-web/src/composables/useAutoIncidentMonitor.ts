import { h, onMounted, onUnmounted, ref } from 'vue'
import { useRouter, type Router } from 'vue-router'
import { ElNotification } from 'element-plus'
import { apiClient } from '@/api/client'
import type { IncidentSessionSummary } from '@/types/incident'
import type {
  WatchdogCheckResult,
  WatchdogConfigUpdateRequest,
  WatchdogResetResult,
  WatchdogStatus
} from '@/types/watchdog'

const watchdogStatus = ref<WatchdogStatus | null>(null)
const watchdogError = ref('')
const checking = ref(false)
const updating = ref(false)
const resetting = ref(false)
const incidentVersion = ref(0)

const seenAlertThreadIds = new Set<string>()
let baselineSeeded = false
let timer: number | null = null
let subscribers = 0
let activeRouter: Router | null = null

function notifyNewAutoIncident(session: IncidentSessionSummary) {
  const threadId = session.thread_id
  const title = session.title || '自动监测告警排障'
  const notification = ElNotification({
    title: '检测到靶机异常 · 已自动启动排障',
    type: 'warning',
    duration: 12000,
    position: 'top-right',
    message: h('div', { class: 'space-y-2 text-xs leading-relaxed' }, [
      h('div', { class: 'font-medium text-fg break-all' }, title),
      h(
        'div',
        { class: 'font-mono text-[11px] text-fg-subtle' },
        `会话 ${threadId} · 状态 ${session.status}`
      ),
      h(
        'button',
        {
          type: 'button',
          class:
            'mt-1 inline-flex cursor-pointer items-center rounded border border-brand bg-brand-soft px-2.5 py-1 text-xs font-medium text-brand hover:opacity-90',
          onClick: () => {
            notification.close()
            if (activeRouter) {
              void activeRouter.push({
                name: 'incident-detail',
                params: { threadId }
              })
            }
          }
        },
        '立即查看排障进度 →'
      )
    ])
  })
}

async function pollOnce() {
  const [wdRes, incRes] = await Promise.allSettled([
    apiClient.getWatchdogStatus(),
    apiClient.listIncidents({
      triggerSource: 'ALERT_WEBHOOK',
      page: 0,
      size: 5
    })
  ])

  if (wdRes.status === 'fulfilled') {
    watchdogStatus.value = wdRes.value
    watchdogError.value = ''
  } else {
    watchdogError.value =
      wdRes.reason instanceof Error ? wdRes.reason.message : '巡检哨兵连接失败'
  }

  if (incRes.status === 'fulfilled') {
    const items = incRes.value.items ?? []
    if (!baselineSeeded) {
      for (const item of items) {
        seenAlertThreadIds.add(item.thread_id)
      }
      baselineSeeded = true
      return
    }

    let foundNew = false
    for (const item of [...items].reverse()) {
      if (!seenAlertThreadIds.has(item.thread_id)) {
        seenAlertThreadIds.add(item.thread_id)
        foundNew = true
        notifyNewAutoIncident(item)
      }
    }
    if (foundNew) {
      incidentVersion.value += 1
    }
  }
}

async function updateConfig(req: WatchdogConfigUpdateRequest): Promise<WatchdogStatus> {
  updating.value = true
  try {
    const next = await apiClient.updateWatchdogConfig(req)
    watchdogStatus.value = next
    watchdogError.value = ''
    return next
  } finally {
    updating.value = false
  }
}

async function checkNow(): Promise<WatchdogCheckResult> {
  checking.value = true
  try {
    const res = await apiClient.triggerWatchdogCheck()
    await pollOnce()
    return res
  } finally {
    checking.value = false
  }
}

async function resetCooldown(): Promise<WatchdogResetResult> {
  resetting.value = true
  try {
    const res = await apiClient.resetWatchdogCooldown()
    if (res.status) {
      watchdogStatus.value = res.status
      watchdogError.value = ''
    }
    return res
  } finally {
    resetting.value = false
  }
}

export function useAutoIncidentMonitor() {
  activeRouter = useRouter()

  onMounted(() => {
    if (subscribers++ === 0) {
      void pollOnce()
      timer = window.setInterval(() => {
        void pollOnce()
      }, 5000)
    }
  })

  onUnmounted(() => {
    if (--subscribers <= 0) {
      subscribers = 0
      if (timer !== null) {
        clearInterval(timer)
        timer = null
      }
    }
  })

  return {
    watchdogStatus,
    watchdogError,
    checking,
    updating,
    resetting,
    incidentVersion,
    refresh: pollOnce,
    updateConfig,
    checkNow,
    resetCooldown
  }
}
