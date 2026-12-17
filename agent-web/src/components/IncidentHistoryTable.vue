<template>
  <section class="rounded-xl border border-slate-800 bg-slate-900/90 p-4 shadow-lg">
    <div class="flex flex-wrap items-center justify-between gap-3 border-b border-slate-800 pb-3">
      <div class="flex items-center gap-3">
        <div class="flex h-9 w-9 items-center justify-center rounded-lg bg-slate-800 text-slate-300">
          <el-icon :size="20"><Histogram /></el-icon>
        </div>
        <div>
          <h2 class="text-base font-semibold text-slate-100">
            历史排障会话列表与轨迹回放
          </h2>
          <p class="text-xs text-slate-400">
            支持按会话状态、触发来源、根因分类筛选；点击任意记录打开轨迹回放抽屉或接入实时 SSE 流
          </p>
        </div>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <el-select
          v-model="filters.status"
          clearable
          placeholder="状态筛选"
          size="small"
          class="!w-36"
          @change="onFilterChange"
        >
          <el-option label="RUNNING" value="RUNNING" />
          <el-option label="WAITING_APPROVAL" value="WAITING_APPROVAL" />
          <el-option label="EXECUTING_OPS" value="EXECUTING_OPS" />
          <el-option label="VERIFYING" value="VERIFYING" />
          <el-option label="COMPLETED" value="COMPLETED" />
          <el-option label="FAILED" value="FAILED" />
        </el-select>

        <el-select
          v-model="filters.triggerSource"
          clearable
          placeholder="触发来源"
          size="small"
          class="!w-36"
          @change="onFilterChange"
        >
          <el-option label="MANUAL" value="MANUAL" />
          <el-option label="ALERT_WEBHOOK" value="ALERT_WEBHOOK" />
          <el-option label="EVAL_RUNNER" value="EVAL_RUNNER" />
        </el-select>

        <el-select
          v-model="filters.category"
          clearable
          placeholder="根因分类"
          size="small"
          class="!w-44"
          @change="onFilterChange"
        >
          <el-option label="SLOW_SQL" value="SLOW_SQL" />
          <el-option label="CODE_BUG_COMMIT" value="CODE_BUG_COMMIT" />
          <el-option label="THREAD_POOL_EXHAUSTION" value="THREAD_POOL_EXHAUSTION" />
          <el-option label="BAD_CONFIG" value="BAD_CONFIG" />
          <el-option label="LLM_GATEWAY_FAULT" value="LLM_GATEWAY_FAULT" />
          <el-option label="COMPOUND_FAULT" value="COMPOUND_FAULT" />
          <el-option label="UNKNOWN" value="UNKNOWN" />
        </el-select>

        <el-button size="small" :icon="Refresh" :loading="loading" @click="fetchList">
          刷新列表
        </el-button>
      </div>
    </div>

    <div class="mt-3 overflow-x-auto">
      <el-table
        v-loading="loading"
        :data="items"
        stripe
        size="small"
        class="w-full cursor-pointer"
        @row-click="handleRowClick"
      >
        <el-table-column prop="thread_id" label="Thread ID" min-width="190">
          <template #default="{ row }">
            <span class="font-mono text-xs text-cyan-300">{{ row.thread_id }}</span>
          </template>
        </el-table-column>

        <el-table-column prop="title" label="故障摘要" min-width="220" show-overflow-tooltip />

        <el-table-column prop="trigger_source" label="来源" width="130">
          <template #default="{ row }">
            <el-tag size="small" type="info" effect="plain">{{ row.trigger_source }}</el-tag>
          </template>
        </el-table-column>

        <el-table-column prop="status" label="状态" width="150">
          <template #default="{ row }">
            <el-tag :type="sessionStatusTagType(row.status)" size="small">
              {{ row.status }}
            </el-tag>
          </template>
        </el-table-column>

        <el-table-column prop="root_cause_category" label="根因分类" width="190">
          <template #default="{ row }">
            <span class="font-mono text-[11px] text-slate-200">
              {{ row.root_cause_category || '—' }}
            </span>
          </template>
        </el-table-column>

        <el-table-column prop="verification_verdict" label="复检结论" width="165">
          <template #default="{ row }">
            <el-tag
              v-if="row.verification_verdict"
              :type="verdictTagType(row.verification_verdict)"
              size="small"
              effect="plain"
            >
              {{ row.verification_verdict }}
            </el-tag>
            <span v-else class="text-slate-500">—</span>
          </template>
        </el-table-column>

        <el-table-column prop="total_steps" label="步数" width="70" align="right" />

        <el-table-column prop="total_tokens" label="Tokens" width="90" align="right">
          <template #default="{ row }">
            <span class="font-mono text-xs">{{ (row.total_tokens || 0).toLocaleString() }}</span>
          </template>
        </el-table-column>

        <el-table-column prop="total_latency_ms" label="耗时" width="95" align="right">
          <template #default="{ row }">
            <span class="font-mono text-xs">{{ formatDurationMs(row.total_latency_ms) }}</span>
          </template>
        </el-table-column>

        <el-table-column prop="created_at" label="创建时间" width="155">
          <template #default="{ row }">
            <span class="font-mono text-[11px] text-slate-400">
              {{ formatTimestamp(row.created_at) }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="175" fixed="right">
          <template #default="{ row }">
            <div class="flex items-center gap-1" @click.stop>
              <el-button size="small" type="primary" text @click="openReplay(row.thread_id)">
                轨迹回放
              </el-button>
              <el-button size="small" type="info" text @click="emit('attach-workbench', row.thread_id)">
                载入视图
              </el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <!-- Pagination -->
    <div class="mt-3 flex flex-wrap items-center justify-between gap-2 text-xs text-slate-400">
      <span>共 {{ total }} 条历史会话</span>
      <el-pagination
        v-model:current-page="currentPageOneBased"
        v-model:page-size="pageSize"
        :page-sizes="[10, 20, 50]"
        :total="total"
        layout="sizes, prev, pager, next"
        size="small"
        @size-change="fetchList"
        @current-change="fetchList"
      />
    </div>
  </section>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { Histogram, Refresh } from '@element-plus/icons-vue'
import { apiClient } from '@/api/client'
import type { IncidentSessionSummary } from '@/types/incident'
import {
  formatDurationMs,
  formatTimestamp,
  sessionStatusTagType,
  verdictTagType
} from '@/utils/formatters'

const emit = defineEmits<{
  (e: 'open-replay', threadId: string): void
  (e: 'attach-workbench', threadId: string): void
}>()

const filters = reactive({
  status: '',
  triggerSource: '',
  category: ''
})

const items = ref<IncidentSessionSummary[]>([])
const total = ref(0)
const currentPageOneBased = ref(1)
const pageSize = ref(10)
const loading = ref(false)

async function fetchList() {
  loading.value = true
  try {
    const res = await apiClient.listIncidents({
      status: filters.status || undefined,
      triggerSource: filters.triggerSource || undefined,
      category: filters.category || undefined,
      page: currentPageOneBased.value - 1,
      size: pageSize.value
    })
    items.value = res.items ?? []
    total.value = res.total ?? 0
  } catch {
    // Keep previous table state if API is temporarily offline
  } finally {
    loading.value = false
  }
}

function onFilterChange() {
  currentPageOneBased.value = 1
  void fetchList()
}

function openReplay(threadId: string) {
  emit('open-replay', threadId)
}

function handleRowClick(row: IncidentSessionSummary) {
  openReplay(row.thread_id)
}

onMounted(() => {
  void fetchList()
})

defineExpose({ fetchList })
</script>
