import { onMounted, onUnmounted, ref } from 'vue'
import { apiClient } from '@/api/client'
import type {
  ChaosStatus,
  DemoChaosInjectRequest,
  DemoChaosInjectResponse,
  FaultScenarioCode
} from '@/types/incident'

const status = ref<ChaosStatus | null>(null)
const loading = ref(false)
const error = ref('')
const injectingCode = ref<FaultScenarioCode | null>(null)
const recovering = ref(false)

let timer: number | null = null
let subscribers = 0

async function refresh() {
  loading.value = true
  error.value = ''
  try {
    status.value = await apiClient.getChaosStatus()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '靶机连接失败'
  } finally {
    loading.value = false
  }
}

async function inject(req: DemoChaosInjectRequest): Promise<DemoChaosInjectResponse> {
  injectingCode.value = req.scenarioCode
  try {
    const resp = await apiClient.injectChaos(req)
    if (resp.chaosStatus) {
      status.value = resp.chaosStatus
      error.value = ''
    } else {
      await refresh()
    }
    return resp
  } finally {
    injectingCode.value = null
  }
}

async function recover(): Promise<ChaosStatus> {
  recovering.value = true
  try {
    const res = await apiClient.recoverChaos()
    status.value = res
    error.value = ''
    return res
  } finally {
    recovering.value = false
  }
}

export function useChaosStatus() {
  onMounted(() => {
    if (subscribers++ === 0) {
      void refresh()
      timer = window.setInterval(() => {
        void refresh()
      }, 15000)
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
    status,
    loading,
    error,
    injectingCode,
    recovering,
    refresh,
    inject,
    recover
  }
}
