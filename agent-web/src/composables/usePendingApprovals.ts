import { onMounted, onUnmounted, ref } from 'vue'
import { apiClient } from '@/api/client'

const count = ref(0)
let timer: number | null = null
let subscribers = 0

async function refresh() {
  try {
    const res = await apiClient.listIncidents({
      status: 'WAITING_APPROVAL',
      page: 0,
      size: 1
    })
    count.value = res.total ?? 0
  } catch {
    // Keep last known count on transient network failure
  }
}

export function usePendingApprovals() {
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
    count,
    refresh
  }
}
