<template>
  <div class="space-y-6">
    <PageHeader title="排障会话">
      <template #actions>
        <div class="flex items-center gap-2">
          <el-input
            v-model="quickThreadId"
            placeholder="输入会话 ID 打开"
            class="!w-64 font-mono"
            clearable
            @keyup.enter="openQuickThread"
          >
            <template #prefix>
              <IconSearch :size="15" :stroke-width="1.75" class="text-fg-subtle" />
            </template>
          </el-input>
          <el-button plain @click="openQuickThread">打开</el-button>
        </div>

        <el-button type="primary" @click="newDialogOpen = true">
          <span class="inline-flex items-center gap-1.5">
            <IconNew :size="16" :stroke-width="2" />
            <span>新建排障</span>
          </span>
        </el-button>
      </template>
    </PageHeader>

    <el-alert
      v-if="loadError"
      type="error"
      show-icon
      :closable="true"
      title="加载排障会话列表失败"
      :description="loadError"
      @close="loadError = ''"
    />

    <AppCard padding="none">
      <!-- Filter Row -->
      <div class="flex flex-wrap items-center justify-between gap-3 border-b border-line px-6 py-4">
        <div class="flex flex-wrap items-center gap-3">
          <el-select
            v-model="filters.status"
            clearable
            placeholder="全部状态"
            class="!w-36"
            @change="onFilterChange"
          >
            <el-option
              v-for="opt in SESSION_STATUS_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>

          <el-select
            v-model="filters.triggerSource"
            clearable
            placeholder="全部来源"
            class="!w-36"
            @change="onFilterChange"
          >
            <el-option
              v-for="opt in TRIGGER_SOURCE_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>

          <el-select
            v-model="filters.category"
            clearable
            placeholder="全部根因"
            class="!w-40"
            @change="onFilterChange"
          >
            <el-option
              v-for="opt in CATEGORY_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </div>

        <div class="flex items-center gap-3">
          <span class="text-xs text-fg-muted tabular-nums">
            共 {{ total }} 条
          </span>
          <el-button plain :loading="loading" @click="fetchList">
            <IconRefresh v-if="!loading" :size="15" :stroke-width="1.75" />
          </el-button>
        </div>
      </div>

      <!-- Empty State -->
      <EmptyState
        v-if="!loading && items.length === 0"
        title="暂无排障会话"
        description="可以前往概览页注入标准故障场景，或点击右上角新建排障。"
      >
        <template #actions>
          <el-button type="primary" @click="router.push('/')">
            去注入一个故障
          </el-button>
        </template>
      </EmptyState>

      <!-- Table -->
      <div v-else>
        <el-table
          v-loading="loading"
          :data="items"
          class="w-full cursor-pointer"
          @row-click="handleRowClick"
        >
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <StatusBadge :label="sessionStatusLabel(row.status)" />
            </template>
          </el-table-column>

          <el-table-column label="故障摘要" min-width="320">
            <template #default="{ row }">
              <div class="min-w-0 py-0.5">
                <div class="truncate text-sm font-medium text-fg">
                  {{ row.title || '未命名排障会话' }}
                </div>
                <div class="mt-0.5 truncate font-mono text-xs text-fg-subtle">
                  {{ row.thread_id }}
                </div>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="根因分类" width="120">
            <template #default="{ row }">
              <span class="text-[13px] text-fg-muted">
                {{ categoryLabel(row.root_cause_category).text }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="复检结论" width="120">
            <template #default="{ row }">
              <StatusBadge
                v-if="row.verification_verdict"
                :label="verdictLabel(row.verification_verdict)"
              />
              <span v-else class="text-xs text-fg-subtle">—</span>
            </template>
          </el-table-column>

          <el-table-column label="来源" width="110">
            <template #default="{ row }">
              <span class="text-[13px] text-fg-muted">
                {{ triggerSourceLabel(row.trigger_source).text }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="耗时" width="90" align="right">
            <template #default="{ row }">
              <span class="font-mono text-xs text-fg-muted tabular-nums">
                {{ formatDurationMs(row.total_latency_ms) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="创建时间" width="140">
            <template #default="{ row }">
              <span class="font-mono text-xs text-fg-subtle tabular-nums">
                {{ formatTimestamp(row.created_at) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column width="40" align="right">
            <template #default>
              <IconNext :size="16" :stroke-width="1.75" class="inline-block text-fg-subtle" />
            </template>
          </el-table-column>
        </el-table>

        <!-- Pagination -->
        <div class="flex justify-end border-t border-line px-6 py-4">
          <el-pagination
            v-model:current-page="currentPage"
            v-model:page-size="pageSize"
            :page-sizes="[10, 20, 50]"
            :total="total"
            layout="sizes, prev, pager, next"
            @size-change="onPageSizeChange"
            @current-change="onPageChange"
          />
        </div>
      </div>
    </AppCard>

    <NewInvestigationDialog
      v-model="newDialogOpen"
      @started="handleInvestigationStarted"
    />
  </div>
</template>

<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { useRoute, useRouter, type LocationQueryRaw } from 'vue-router'
import { ElMessage } from 'element-plus'
import AppCard from '@/components/base/AppCard.vue'
import EmptyState from '@/components/base/EmptyState.vue'
import PageHeader from '@/components/base/PageHeader.vue'
import StatusBadge from '@/components/base/StatusBadge.vue'
import NewInvestigationDialog from '@/components/shared/NewInvestigationDialog.vue'
import { apiClient, ApiRequestError } from '@/api/client'
import { IconNew, IconNext, IconRefresh, IconSearch } from '@/design/icons'
import {
  CATEGORY_OPTIONS,
  SESSION_STATUS_OPTIONS,
  TRIGGER_SOURCE_OPTIONS,
  categoryLabel,
  sessionStatusLabel,
  triggerSourceLabel,
  verdictLabel
} from '@/design/labels'
import type { IncidentSessionSummary } from '@/types/incident'
import { formatDurationMs, formatTimestamp } from '@/utils/formatters'

const route = useRoute()
const router = useRouter()

const quickThreadId = ref('')
const newDialogOpen = ref(false)

const filters = reactive({
  status: '',
  triggerSource: '',
  category: ''
})

const currentPage = ref(1)
const pageSize = ref(20)
const items = ref<IncidentSessionSummary[]>([])
const total = ref(0)
const loading = ref(false)
const loadError = ref('')

function readQueryString(val: unknown): string {
  if (typeof val === 'string') return val
  if (Array.isArray(val) && typeof val[0] === 'string') return val[0]
  return ''
}

function hydrateFromRouteQuery() {
  filters.status = readQueryString(route.query.status)
  filters.triggerSource = readQueryString(route.query.triggerSource)
  filters.category = readQueryString(route.query.category)

  const parsedPage = Number(readQueryString(route.query.page))
  currentPage.value = Number.isFinite(parsedPage) && parsedPage >= 1 ? Math.floor(parsedPage) : 1

  const parsedSize = Number(readQueryString(route.query.size))
  pageSize.value = [10, 20, 50].includes(parsedSize) ? parsedSize : 20
}

function syncQueryToRoute() {
  const query: LocationQueryRaw = {}
  if (filters.status) query.status = filters.status
  if (filters.triggerSource) query.triggerSource = filters.triggerSource
  if (filters.category) query.category = filters.category
  if (currentPage.value > 1) query.page = String(currentPage.value)
  if (pageSize.value !== 20) query.size = String(pageSize.value)
  void router.replace({ query })
}

async function fetchList() {
  loading.value = true
  loadError.value = ''
  try {
    const res = await apiClient.listIncidents({
      status: filters.status || undefined,
      triggerSource: filters.triggerSource || undefined,
      category: filters.category || undefined,
      page: currentPage.value - 1,
      size: pageSize.value
    })
    items.value = res.items ?? []
    total.value = res.total ?? 0
  } catch (err) {
    loadError.value =
      err instanceof ApiRequestError
        ? err.message
        : err instanceof Error
          ? err.message
          : '无法连接到排障服务'
  } finally {
    loading.value = false
  }
}

function onFilterChange() {
  currentPage.value = 1
  syncQueryToRoute()
}

function onPageChange() {
  syncQueryToRoute()
}

function onPageSizeChange() {
  currentPage.value = 1
  syncQueryToRoute()
}

function handleRowClick(row: IncidentSessionSummary) {
  void router.push({ name: 'incident-detail', params: { threadId: row.thread_id } })
}

function openQuickThread() {
  const tid = quickThreadId.value.trim()
  if (!tid) {
    ElMessage.warning('请输入会话 ID')
    return
  }
  void router.push({ name: 'incident-detail', params: { threadId: tid } })
}

function handleInvestigationStarted(payload: { threadId: string; title: string }) {
  void router.push({
    name: 'incident-detail',
    params: { threadId: payload.threadId },
    state: { fresh: true, title: payload.title }
  })
}

watch(
  () => route.query,
  () => {
    hydrateFromRouteQuery()
    void fetchList()
  },
  { immediate: true }
)
</script>
