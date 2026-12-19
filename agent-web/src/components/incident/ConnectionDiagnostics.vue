<template>
  <AppCard
    title="实时连接诊断"
    :icon="connectionState === 'CONNECTED' ? IconConnected : IconDisconnected"
    collapsible
    :default-open="false"
  >
    <div class="flex flex-wrap items-center justify-between gap-4">
      <div class="flex flex-wrap items-center gap-4 text-[13px] text-fg-muted">
        <span class="inline-flex items-center gap-2">
          <span
            v-if="connectionState === 'CONNECTED'"
            class="h-2 w-2 rounded-full bg-success animate-pulse"
          />
          <StatusBadge :label="connectionLabel(connectionState)" />
        </span>

        <span class="font-mono text-xs tabular-nums">
          Last-Event-ID: <span class="text-fg">{{ lastEventSeq }}</span>
        </span>

        <span class="text-xs tabular-nums">
          重连 {{ reconnectCount }} 次
        </span>

        <span class="text-xs tabular-nums">
          去重跳过 {{ deduplicatedSkipped }} 帧
        </span>
      </div>

      <div class="flex items-center gap-2">
        <el-button
          v-if="
            connectionState === 'CONNECTED' ||
            connectionState === 'CONNECTING' ||
            connectionState === 'RECONNECTING'
          "
          size="small"
          plain
          @click="emit('disconnect')"
        >
          模拟断线
        </el-button>

        <el-button
          v-else-if="!isTerminal"
          size="small"
          type="primary"
          plain
          @click="emit('reconnect')"
        >
          断点续传重连
        </el-button>
      </div>
    </div>

    <el-alert
      v-if="connectionError && connectionState === 'ERROR'"
      class="mt-4"
      type="warning"
      show-icon
      :closable="false"
      :title="`流连接异常：${connectionError}`"
    />

    <p class="mt-3 mb-0 text-xs text-fg-subtle">
      基于 SSE Last-Event-ID 的断点续传，可在演示中模拟网络中断后无损恢复。
    </p>
  </AppCard>
</template>

<script setup lang="ts">
import AppCard from '@/components/base/AppCard.vue'
import StatusBadge from '@/components/base/StatusBadge.vue'
import type { SseConnectionState } from '@/composables/useIncidentSse'
import { IconConnected, IconDisconnected } from '@/design/icons'
import { connectionLabel } from '@/design/labels'

defineProps<{
  connectionState: SseConnectionState
  connectionError: string
  lastEventSeq: number
  reconnectCount: number
  deduplicatedSkipped: number
  isTerminal: boolean
}>()

const emit = defineEmits<{
  (e: 'disconnect'): void
  (e: 'reconnect'): void
}>()
</script>
