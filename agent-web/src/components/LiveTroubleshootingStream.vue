<template>
  <section class="rounded-xl border border-slate-800 bg-slate-900/90 p-4 shadow-lg">
    <!-- Header & SSE Last-Event-ID Control Bar -->
    <div class="flex flex-wrap items-center justify-between gap-3 border-b border-slate-800 pb-3">
      <div class="flex items-center gap-3">
        <div class="flex h-9 w-9 items-center justify-center rounded-lg bg-indigo-500/15 text-indigo-400">
          <el-icon :size="20"><Connection /></el-icon>
        </div>
        <div>
          <div class="flex flex-wrap items-center gap-2">
            <h2 class="text-base font-semibold text-slate-100">
              实时 SSE 排障步骤流与并行专家视图
            </h2>
            <el-tag v-if="threadId" size="small" effect="dark" class="font-mono">
              {{ threadId }}
            </el-tag>
            <el-tag v-if="threadId" :type="sessionStatusTagType(sessionStatus)" size="small">
              {{ sessionStatus }}
            </el-tag>
          </div>
          <p class="mt-0.5 text-xs text-slate-400">
            {{ sessionTitle || '请注入演练故障、手动发起排障或从下方历史会话加载轨迹' }}
          </p>
        </div>
      </div>

      <div v-if="threadId" class="flex flex-wrap items-center gap-2 text-xs">
        <span class="inline-flex items-center gap-1.5 rounded-md border border-slate-800 bg-slate-950 px-2.5 py-1 font-mono">
          <span class="h-2 w-2 rounded-full" :class="sseDotClass" />
          <span class="text-slate-300">{{ connectionState }}</span>
        </span>

        <span class="rounded-md border border-slate-800 bg-slate-950 px-2.5 py-1 font-mono text-cyan-300">
          Last-Event-ID: {{ lastEventSeq }}
        </span>

        <span
          v-if="reconnectCount > 0 || deduplicatedSkipped > 0"
          class="rounded-md border border-slate-800 bg-slate-950 px-2 py-1 font-mono text-[11px] text-slate-400"
        >
          重连 {{ reconnectCount }} · 去重 {{ deduplicatedSkipped }}
        </span>

        <el-button
          v-if="connectionState === 'CONNECTED' || connectionState === 'CONNECTING' || connectionState === 'RECONNECTING'"
          size="small"
          type="warning"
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
          Last-Event-ID 重连
        </el-button>
        <el-button
          size="small"
          :icon="Refresh"
          @click="emit('refresh')"
        >
          同步详情
        </el-button>
      </div>
    </div>

    <!-- Empty state -->
    <div
      v-if="!threadId"
      class="flex flex-col items-center justify-center rounded-lg border border-dashed border-slate-800 bg-slate-950/50 py-12 text-center"
    >
      <el-icon :size="36" class="text-slate-600"><Monitor /></el-icon>
      <p class="mt-2 text-sm text-slate-400">
        当前暂无活动排障会话。请点击上方「一键注入故障」或「手动发起排障」开始实时追踪。
      </p>
    </div>

    <div v-else class="mt-4 space-y-4">
      <!-- Failure Alert -->
      <el-alert
        v-if="failureInfo"
        type="error"
        show-icon
        :closable="false"
        :title="`会话执行异常终止 (${failureInfo.errorCode || 'SESSION_FAILED'})`"
        :description="`${failureInfo.failedAtNode ? `[${failureInfo.failedAtNode}] ` : ''}${failureInfo.errorMessage || ''}`"
      />

      <!-- SSE Transport Warning -->
      <el-alert
        v-if="connectionError && connectionState === 'ERROR'"
        type="warning"
        show-icon
        :closable="false"
        :title="`SSE 流连接提示: ${connectionError}`"
      />

      <!-- 1. TriageNode Routing Card -->
      <div class="rounded-lg border border-slate-800 bg-slate-950/75 p-3.5">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex items-center gap-2">
            <span class="rounded bg-violet-500/20 px-2 py-0.5 font-mono text-xs font-semibold text-violet-300">
              TriageNode
            </span>
            <span class="text-xs font-medium text-slate-200">智能分诊路由决策</span>
            <el-tag
              v-if="triageDecision"
              :type="triageDecision.severity === 'P0' ? 'danger' : 'warning'"
              size="small"
              effect="dark"
            >
              {{ triageDecision.severity }}
            </el-tag>
          </div>
          <div v-if="triageDecision" class="flex flex-wrap items-center gap-1.5 text-xs">
            <span class="text-slate-400">激活分支:</span>
            <el-tag
              v-for="ag in triageDecision.activeAgents"
              :key="ag"
              size="small"
              type="primary"
              effect="plain"
            >
              {{ ag }}
            </el-tag>
            <span v-if="triageDecision.latencyMs" class="ml-2 font-mono text-[11px] text-slate-400">
              {{ formatDurationMs(triageDecision.latencyMs) }}
            </span>
          </div>
          <span v-else class="text-xs text-slate-500">等待 TriageNode 输出路由决策...</span>
        </div>

        <div v-if="triageDecision" class="mt-2.5 space-y-1.5 text-xs">
          <p class="text-slate-200">
            <span class="text-slate-400">初筛假设：</span>
            {{ triageDecision.hypothesis }}
          </p>
          <div v-if="triageDecision.suspectEndpoints?.length" class="flex flex-wrap items-center gap-1.5">
            <span class="text-slate-400">怀疑接口：</span>
            <span
              v-for="ep in triageDecision.suspectEndpoints"
              :key="ep"
              class="rounded bg-slate-800 px-1.5 py-0.5 font-mono text-[11px] text-amber-300"
            >
              {{ ep }}
            </span>
          </div>
        </div>
      </div>

      <!-- 2. Parallel 4 Specialist Agent Cards -->
      <div class="grid grid-cols-1 gap-3 md:grid-cols-2 xl:grid-cols-4">
        <div
          v-for="branch in branchList"
          :key="branch.nodeName"
          class="flex flex-col rounded-lg border bg-slate-950/80 p-3 transition-colors"
          :class="branchCardBorder(branch.status)"
        >
          <div class="flex items-start justify-between gap-2 border-b border-slate-800/80 pb-2">
            <div>
              <div class="flex items-center gap-1.5">
                <span class="font-mono text-xs font-semibold text-slate-100">
                  {{ branch.nodeName }}
                </span>
              </div>
              <div class="mt-0.5 text-[11px] text-slate-400">
                {{ branch.label }} · <span class="font-mono text-cyan-400">{{ branch.mcpServer }}</span>
              </div>
            </div>
            <el-tag :type="branchStatusTag(branch.status)" size="small">
              {{ branchStatusLabel(branch.status) }}
            </el-tag>
          </div>

          <!-- Tool Calls List -->
          <div class="mt-2.5 flex-1 space-y-2">
            <div v-if="branch.toolCalls.length === 0" class="py-4 text-center text-[11px] text-slate-500">
              {{
                branch.status === 'SKIPPED'
                  ? 'TriageNode 未选中此分支 (0ms 跳过)'
                  : branch.status === 'RUNNING'
                    ? '正在规划 MCP 工具调用...'
                    : '等待分诊激活'
              }}
            </div>

            <div
              v-for="call in branch.toolCalls"
              :key="call.id"
              class="rounded-md border border-slate-800 bg-slate-900/90 p-2 text-xs"
            >
              <div class="flex items-center justify-between gap-1.5">
                <button
                  type="button"
                  class="flex min-w-0 flex-1 items-center gap-1.5 text-left"
                  @click="toggleCallExpand(call.id)"
                >
                  <el-icon class="shrink-0 text-slate-400">
                    <ArrowDown v-if="expandedCalls.has(call.id)" />
                    <ArrowRight v-else />
                  </el-icon>
                  <span class="rounded bg-slate-800 px-1 font-mono text-[10px] text-slate-300">
                    #{{ call.stepIndex }}
                  </span>
                  <span class="truncate font-mono text-[11px] font-medium text-cyan-300">
                    {{ call.toolName }}
                  </span>
                </button>

                <div class="flex shrink-0 items-center gap-1">
                  <el-tag
                    v-if="call.truncated"
                    type="warning"
                    size="small"
                    effect="plain"
                  >
                    TRUNCATED
                  </el-tag>
                  <el-tag
                    :type="toolStatusTag(call.status)"
                    size="small"
                  >
                    {{ call.status }}
                  </el-tag>
                </div>
              </div>

              <p class="mt-1.5 line-clamp-2 text-[11px] leading-relaxed text-slate-300">
                {{ call.summary }}
              </p>

              <div class="mt-1 flex items-center justify-between font-mono text-[10px] text-slate-500">
                <span>{{ call.latencyMs !== null ? `${call.latencyMs} ms` : '执行中...' }}</span>
                <button
                  type="button"
                  class="text-cyan-400 hover:underline"
                  @click="toggleCallExpand(call.id)"
                >
                  {{ expandedCalls.has(call.id) ? '收起参数' : '展开 toolArgs' }}
                </button>
              </div>

              <div
                v-if="expandedCalls.has(call.id)"
                class="mt-2 space-y-1.5 border-t border-slate-800 pt-2"
              >
                <div class="text-[10px] font-semibold uppercase tracking-wider text-slate-400">
                  toolArgs
                </div>
                <pre class="max-h-40 overflow-auto rounded bg-slate-950 p-2 font-mono text-[11px] text-emerald-300">{{ formatJson(call.toolArgs) }}</pre>
                <div class="text-[10px] font-semibold uppercase tracking-wider text-slate-400">
                  完整摘要
                </div>
                <div class="rounded bg-slate-950 p-2 text-[11px] text-slate-300">
                  {{ call.summary }}
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- 3. EvidenceMergeNode Timeline Preview -->
      <div
        v-if="evidenceMerged"
        class="rounded-lg border border-slate-800 bg-slate-950/75 p-3.5"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex items-center gap-2">
            <span class="rounded bg-emerald-500/20 px-2 py-0.5 font-mono text-xs font-semibold text-emerald-300">
              EvidenceMergeNode
            </span>
            <span class="text-xs font-medium text-slate-200">
              多维证据汇聚与因果时间线对齐 ({{ evidenceMerged.evidenceCount }} 路证据)
            </span>
          </div>
          <div class="flex flex-wrap items-center gap-1.5">
            <span class="text-xs text-slate-400">异常来源:</span>
            <el-tag
              v-for="src in evidenceMerged.anomalySources"
              :key="src"
              size="small"
              type="danger"
              effect="plain"
            >
              {{ src }}
            </el-tag>
          </div>
        </div>

        <div
          v-if="evidenceMerged.alignedTimelinePreview.length > 0"
          class="mt-3 space-y-1.5 border-l-2 border-emerald-500/40 pl-3"
        >
          <div
            v-for="(ev, idx) in evidenceMerged.alignedTimelinePreview"
            :key="idx"
            class="flex flex-wrap items-baseline gap-2 text-xs"
          >
            <span class="font-mono text-[11px] text-slate-400">{{ ev.timestamp }}</span>
            <el-tag size="small" effect="dark" type="info">{{ ev.source }}</el-tag>
            <span class="text-slate-200">{{ ev.description }}</span>
          </div>
        </div>
      </div>

      <!-- 4. Raw Chronological SSE Event Log -->
      <div class="rounded-lg border border-slate-800 bg-slate-950/75">
        <button
          type="button"
          class="flex w-full items-center justify-between px-3.5 py-2.5 text-left text-xs font-medium text-slate-300 hover:bg-slate-900/60"
          @click="showRawStream = !showRawStream"
        >
          <span class="flex items-center gap-2">
            <el-icon><List /></el-icon>
            <span>SSE 原始事件帧时间流 (共 {{ frames.length }} 帧 · 已按 eventSeq 去重)</span>
          </span>
          <span class="text-cyan-400">{{ showRawStream ? '收起' : '展开详情' }}</span>
        </button>

        <div v-if="showRawStream" class="max-h-72 overflow-auto border-t border-slate-800 p-2.5 font-mono text-[11px]">
          <div
            v-for="frame in frames"
            :key="frame.eventSeq"
            class="flex flex-wrap items-baseline gap-2 border-b border-slate-900 py-1.5 last:border-b-0"
          >
            <span class="w-10 shrink-0 text-cyan-400">#{{ frame.eventSeq }}</span>
            <span class="w-20 shrink-0 text-slate-500">{{ formatTimeOnly(frame.timestamp) }}</span>
            <el-tag size="small" type="info" class="shrink-0">{{ frame.eventType }}</el-tag>
            <span class="w-36 shrink-0 truncate text-violet-300">{{ frame.agentName }}</span>
            <span class="min-w-0 flex-1 truncate text-slate-300">{{ summarizeFrame(frame) }}</span>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowDown, ArrowRight, Connection, List, Monitor, Refresh } from '@element-plus/icons-vue'
import type { SseConnectionState } from '@/composables/useIncidentSse'
import type {
  SpecialistBranchState,
  SseFrame,
  TimelineEvent,
  TriageDecision
} from '@/types/incident'
import {
  formatDurationMs,
  formatJson,
  formatTimeOnly,
  sessionStatusTagType
} from '@/utils/formatters'

const props = defineProps<{
  threadId: string
  sessionTitle: string
  sessionStatus: string
  connectionState: SseConnectionState
  connectionError: string
  lastEventSeq: number
  reconnectCount: number
  deduplicatedSkipped: number
  isTerminal: boolean
  triageDecision: TriageDecision | null
  branchList: SpecialistBranchState[]
  evidenceMerged: {
    evidenceCount: number
    anomalySources: string[]
    alignedTimelinePreview: TimelineEvent[]
  } | null
  frames: SseFrame[]
  failureInfo: {
    errorCode?: string
    errorMessage?: string
    failedAtNode?: string
  } | null
}>()

const emit = defineEmits<{
  (e: 'disconnect'): void
  (e: 'reconnect'): void
  (e: 'refresh'): void
}>()

const expandedCalls = ref<Set<string>>(new Set())
const showRawStream = ref(false)

function toggleCallExpand(id: string) {
  const next = new Set(expandedCalls.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  expandedCalls.value = next
}

const sseDotClass = computed(() => {
  switch (props.connectionState) {
    case 'CONNECTED':
      return 'animate-pulse bg-emerald-400'
    case 'CONNECTING':
    case 'RECONNECTING':
      return 'animate-ping bg-amber-400'
    case 'COMPLETED':
      return 'bg-cyan-400'
    case 'ERROR':
      return 'bg-rose-500'
    default:
      return 'bg-slate-500'
  }
})

function branchCardBorder(status: SpecialistBranchState['status']): string {
  switch (status) {
    case 'RUNNING':
      return 'border-cyan-500/70 shadow-sm shadow-cyan-500/10'
    case 'COMPLETED':
      return 'border-emerald-500/50'
    case 'FAILED':
      return 'border-rose-500/60'
    case 'SKIPPED':
      return 'border-slate-800/60 opacity-65'
    default:
      return 'border-slate-800'
  }
}

function branchStatusTag(
  status: SpecialistBranchState['status']
): 'primary' | 'success' | 'warning' | 'danger' | 'info' {
  switch (status) {
    case 'RUNNING':
      return 'primary'
    case 'COMPLETED':
      return 'success'
    case 'FAILED':
      return 'danger'
    default:
      return 'info'
  }
}

function branchStatusLabel(status: SpecialistBranchState['status']): string {
  switch (status) {
    case 'RUNNING':
      return '取证中'
    case 'COMPLETED':
      return '已完成'
    case 'SKIPPED':
      return '已跳过'
    case 'FAILED':
      return '异常'
    default:
      return '待命'
  }
}

function toolStatusTag(
  status: string
): 'primary' | 'success' | 'warning' | 'danger' | 'info' {
  switch (status) {
    case 'SUCCESS':
      return 'success'
    case 'DUPLICATE_BLOCKED':
    case 'VALIDATION_RETRY':
      return 'warning'
    case 'FAILED':
      return 'danger'
    case 'RUNNING':
      return 'primary'
    default:
      return 'info'
  }
}

function summarizeFrame(frame: SseFrame): string {
  const p = frame.payload ?? {}
  if (typeof p.summary === 'string' && p.summary) return p.summary
  if (typeof p.hypothesis === 'string' && p.hypothesis) return p.hypothesis
  if (typeof p.toolName === 'string' && p.toolName) {
    return `${p.toolName} (${JSON.stringify(p.toolArgs ?? {})})`
  }
  if (typeof p.errorMessage === 'string' && p.errorMessage) return p.errorMessage
  return JSON.stringify(p)
}
</script>
