<template>
  <div class="space-y-6">
    <PageHeader
      title="评测报告"
      subtitle="离线回放标准故障用例，量化根因准确率与工具调用质量"
    />

    <el-alert
      v-if="loadError"
      type="error"
      show-icon
      :closable="true"
      title="加载评测报告失败"
      :description="loadError"
      @close="loadError = ''"
    />

    <AppCard padding="none">
      <!-- Filter Bar -->
      <div class="flex flex-wrap items-center justify-between gap-3 border-b border-line px-6 py-4">
        <div class="flex flex-wrap items-center gap-3">
          <el-select
            v-model="filters.variant"
            clearable
            placeholder="全部架构变体"
            class="!w-44"
            @change="onFilterChange"
          >
            <el-option
              v-for="v in variantOptions"
              :key="v"
              :label="v"
              :value="v"
            />
          </el-select>

          <el-select
            v-model="filters.evalMode"
            clearable
            placeholder="全部评测模式"
            class="!w-40"
            @change="onFilterChange"
          >
            <el-option
              v-for="m in modeOptions"
              :key="m"
              :label="m"
              :value="m"
            />
          </el-select>
        </div>

        <div class="flex items-center gap-3">
          <span class="text-xs text-fg-muted tabular-nums">
            共 {{ total }} 条
          </span>
          <el-button plain :loading="loading" @click="fetchReports">
            <IconRefresh v-if="!loading" :size="15" :stroke-width="1.75" />
          </el-button>
        </div>
      </div>

      <!-- Empty State -->
      <EmptyState
        v-if="!loading && items.length === 0"
        :icon="IconNavEval"
        title="暂无评测报告"
        description="运行 agent-eval 模块后，结果会出现在这里。"
      />

      <!-- Table -->
      <div v-else>
        <el-table
          v-loading="loading"
          :data="items"
          class="w-full cursor-pointer"
          @row-click="handleRowClick"
        >
          <el-table-column label="实验名称" min-width="240">
            <template #default="{ row }">
              <div class="min-w-0 py-0.5">
                <div class="truncate text-sm font-medium text-fg">
                  {{ row.experiment_name || '未命名实验' }}
                </div>
                <div class="mt-0.5 truncate font-mono text-xs text-fg-subtle">
                  {{ row.run_batch_id }}
                </div>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="架构变体" width="140">
            <template #default="{ row }">
              <span class="font-mono text-xs text-fg-muted">
                {{ row.architecture_variant || '—' }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="用例数" width="80" align="right">
            <template #default="{ row }">
              <span class="font-mono text-xs text-fg tabular-nums">
                {{ row.total_cases ?? 0 }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="根因准确率" width="105" align="right">
            <template #default="{ row }">
              <span class="font-mono text-xs font-medium text-fg tabular-nums">
                {{ formatPercent(row.root_cause_accuracy) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="工具 F1" width="90" align="right">
            <template #default="{ row }">
              <span class="font-mono text-xs text-fg-muted tabular-nums">
                {{ formatFixed2(row.tool_call_f1) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="护栏命中率" width="105" align="right">
            <template #default="{ row }">
              <span class="font-mono text-xs text-fg-muted tabular-nums">
                {{ formatPercent(row.guardrail_hit_rate) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="评审得分" width="90" align="right">
            <template #default="{ row }">
              <span class="font-mono text-xs text-fg-muted tabular-nums">
                {{ formatFixed2(row.avg_judge_score) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="平均耗时" width="95" align="right">
            <template #default="{ row }">
              <span class="font-mono text-xs text-fg-muted tabular-nums">
                {{ formatDurationMs(row.avg_latency_ms) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="平均 Token" width="95" align="right">
            <template #default="{ row }">
              <span class="font-mono text-xs text-fg-muted tabular-nums">
                {{ formatTokens(row.avg_token_cost) }}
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

        <div class="flex justify-end border-t border-line px-6 py-4">
          <el-pagination
            v-model:current-page="currentPage"
            v-model:page-size="pageSize"
            :page-sizes="[10, 20, 50]"
            :total="total"
            layout="sizes, prev, pager, next"
            @size-change="onPageSizeChange"
            @current-change="fetchReports"
          />
        </div>
      </div>
    </AppCard>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import AppCard from '@/components/base/AppCard.vue'
import EmptyState from '@/components/base/EmptyState.vue'
import PageHeader from '@/components/base/PageHeader.vue'
import { apiClient, ApiRequestError } from '@/api/client'
import { IconNavEval, IconNext, IconRefresh } from '@/design/icons'
import type { EvalReportSummary } from '@/types/eval'
import {
  formatDurationMs,
  formatPercent,
  formatTimestamp,
  formatTokens
} from '@/utils/formatters'

const router = useRouter()

const filters = reactive({
  variant: '',
  evalMode: ''
})

const items = ref<EvalReportSummary[]>([])
const total = ref(0)
const currentPage = ref(1)
const pageSize = ref(20)
const loading = ref(false)
const loadError = ref('')

const seenVariants = ref<Set<string>>(new Set())
const seenModes = ref<Set<string>>(new Set())

const variantOptions = computed(() => Array.from(seenVariants.value).sort())
const modeOptions = computed(() => Array.from(seenModes.value).sort())

function formatFixed2(val?: number | null): string {
  if (val === null || val === undefined || Number.isNaN(Number(val))) return '—'
  return Number(val).toFixed(2)
}

async function fetchReports() {
  loading.value = true
  loadError.value = ''
  try {
    const res = await apiClient.listEvalReports({
      variant: filters.variant || undefined,
      evalMode: filters.evalMode || undefined,
      page: currentPage.value - 1,
      size: pageSize.value
    })
    items.value = res.items ?? []
    total.value = res.total ?? 0

    const nextV = new Set(seenVariants.value)
    const nextM = new Set(seenModes.value)
    for (const row of items.value) {
      if (row.architecture_variant) nextV.add(row.architecture_variant)
      if (row.eval_mode) nextM.add(row.eval_mode)
    }
    seenVariants.value = nextV
    seenModes.value = nextM
  } catch (err) {
    loadError.value =
      err instanceof ApiRequestError
        ? err.message
        : err instanceof Error
          ? err.message
          : '无法加载评测报告列表'
  } finally {
    loading.value = false
  }
}

function onFilterChange() {
  currentPage.value = 1
  void fetchReports()
}

function onPageSizeChange() {
  currentPage.value = 1
  void fetchReports()
}

function handleRowClick(row: EvalReportSummary) {
  void router.push({
    name: 'eval-detail',
    params: { runBatchId: row.run_batch_id }
  })
}

onMounted(() => {
  void fetchReports()
})
</script>
