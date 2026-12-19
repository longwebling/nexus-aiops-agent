<template>
  <AppCard v-if="loadError">
    <EmptyState
      :icon="IconFail"
      title="评测报告不存在或加载失败"
      :description="loadError"
    >
      <template #actions>
        <el-button plain @click="router.push('/eval')">返回列表</el-button>
        <el-button type="primary" @click="loadDetail">重试</el-button>
      </template>
    </EmptyState>
  </AppCard>

  <div v-else-if="loading && !detail" class="py-16 text-center text-sm text-fg-muted">
    正在加载评测报告详情…
  </div>

  <div v-else-if="detail" class="space-y-6">
    <PageHeader
      :title="detail.experiment_name || detail.run_batch_id"
      :breadcrumbs="[
        { label: '评测报告', to: '/eval' },
        { label: detail.experiment_name || detail.run_batch_id }
      ]"
    >
      <template #meta>
        <CopyableId :value="detail.run_batch_id" />
        <span class="text-fg-subtle">·</span>
        <span class="font-mono text-xs">{{ detail.architecture_variant }}</span>
        <span class="text-fg-subtle">·</span>
        <span>{{ detail.eval_mode }}</span>
        <span class="text-fg-subtle">·</span>
        <span class="font-mono text-xs tabular-nums">{{ formatTimestamp(detail.created_at) }}</span>
      </template>

      <template #actions>
        <el-button plain :loading="loading" @click="loadDetail">
          <span class="inline-flex items-center gap-1.5">
            <IconRefresh v-if="!loading" :size="15" :stroke-width="1.75" />
            <span>刷新</span>
          </span>
        </el-button>
      </template>
    </PageHeader>

    <!-- Metric Row 1 -->
    <div class="grid grid-cols-4 gap-6">
      <MetricTile
        label="根因准确率"
        :value="formatPercent(detail.root_cause_accuracy)"
        :hint="`共 ${detail.total_cases} 个评测用例`"
        :tone="accuracyTone(detail.root_cause_accuracy)"
        :icon="IconRootCause"
      />

      <MetricTile
        label="工具调用 F1"
        :value="formatFixed2(detail.tool_call_f1)"
        :hint="`精确率 ${formatPercent(detail.tool_precision)} · 召回率 ${formatPercent(detail.tool_recall)}`"
        :icon="IconTool"
      />

      <MetricTile
        label="护栏命中率"
        :value="formatPercent(detail.guardrail_hit_rate)"
        hint="高风险拦截与参数护栏"
        :icon="IconVerify"
      />

      <MetricTile
        label="平均评审得分"
        :value="formatFixed2(detail.avg_judge_score)"
        hint="自动评审综合打分"
        :icon="IconNavEval"
      />
    </div>

    <!-- Metric Row 2 -->
    <div class="grid grid-cols-2 gap-6">
      <MetricTile
        label="平均耗时"
        :value="formatDurationMs(detail.avg_latency_ms)"
        hint="单用例端到端平均响应"
        :icon="IconLatency"
      />

      <MetricTile
        label="平均 Token"
        :value="formatTokens(detail.avg_token_cost)"
        hint="单用例平均模型 Token 消耗"
        :icon="IconTokens"
      />
    </div>

    <!-- Category Breakdown -->
    <AppCard title="分类表现" padding="none">
      <div
        v-if="!detail.categoryBreakdown || detail.categoryBreakdown.length === 0"
        class="px-6 pb-6 text-[13px] text-fg-subtle"
      >
        暂无分类统计数据
      </div>

      <el-table v-else :data="detail.categoryBreakdown" class="w-full">
        <el-table-column label="故障分类" min-width="160">
          <template #default="{ row }">
            <span class="text-sm text-fg">
              {{ categoryLabel(row.case_category).text }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="用例数" width="90" align="right">
          <template #default="{ row }">
            <span class="font-mono text-xs text-fg-muted tabular-nums">
              {{ row.total_cases }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="根因准确率" min-width="200">
          <template #default="{ row }">
            <div class="flex items-center gap-3">
              <span class="w-11 font-mono text-xs font-medium text-fg tabular-nums">
                {{ formatPercent(row.root_cause_accuracy) }}
              </span>
              <div class="h-1 w-28 overflow-hidden rounded-full bg-surface-2">
                <div
                  class="h-full rounded-full"
                  :class="toPercentNumber(row.root_cause_accuracy) >= 80 ? 'bg-success' : 'bg-brand'"
                  :style="{ width: `${toPercentNumber(row.root_cause_accuracy)}%` }"
                />
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="平均工具 F1" width="120" align="right">
          <template #default="{ row }">
            <span class="font-mono text-xs text-fg-muted tabular-nums">
              {{ formatFixed2(row.avg_tool_f1) }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="平均评审分" width="120" align="right">
          <template #default="{ row }">
            <span class="font-mono text-xs text-fg-muted tabular-nums">
              {{ formatFixed2(row.avg_judge_score) }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="平均 Token" width="120" align="right">
          <template #default="{ row }">
            <span class="font-mono text-xs text-fg-muted tabular-nums">
              {{ formatTokens(row.avg_token_cost) }}
            </span>
          </template>
        </el-table-column>
      </el-table>
    </AppCard>

    <!-- Case Results -->
    <AppCard
      :title="`用例明细（${detail.caseResults?.length ?? 0}）`"
      padding="none"
    >
      <div
        v-if="!detail.caseResults || detail.caseResults.length === 0"
        class="px-6 pb-6 text-[13px] text-fg-subtle"
      >
        暂无用例明细
      </div>

      <el-table v-else :data="detail.caseResults" class="w-full">
        <el-table-column type="expand">
          <template #default="{ row }">
            <div class="space-y-4 px-8 py-4">
              <div class="grid grid-cols-2 gap-4">
                <div>
                  <div class="mb-1.5 text-xs text-fg-subtle">预期工具</div>
                  <pre class="m-0 max-h-44 overflow-auto rounded-md bg-surface-2 p-3 font-mono text-xs text-fg-muted">{{ formatJson(row.expected_tools) }}</pre>
                </div>
                <div>
                  <div class="mb-1.5 text-xs text-fg-subtle">实际工具</div>
                  <pre class="m-0 max-h-44 overflow-auto rounded-md bg-surface-2 p-3 font-mono text-xs text-fg">{{ formatJson(row.actual_tools) }}</pre>
                </div>
              </div>

              <div>
                <div class="mb-1.5 text-xs text-fg-subtle">评审理由</div>
                <p class="m-0 rounded-md bg-surface-2 p-3 text-[13px] leading-6 text-fg-muted whitespace-pre-wrap">
                  {{ row.judge_rationale || '暂无评审理由' }}
                </p>
              </div>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="用例 ID" min-width="140">
          <template #default="{ row }">
            <span class="font-mono text-xs text-fg">{{ row.case_id }}</span>
          </template>
        </el-table-column>

        <el-table-column label="分类" width="120">
          <template #default="{ row }">
            <span class="text-[13px] text-fg-muted">
              {{ categoryLabel(row.case_category).text }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="预期根因" width="120">
          <template #default="{ row }">
            <span class="text-[13px] text-fg-muted">
              {{ categoryLabel(row.expected_root_cause).text }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="预测根因" width="120">
          <template #default="{ row }">
            <span class="text-[13px] text-fg">
              {{ categoryLabel(row.predicted_root_cause).text }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="命中" width="70" align="center">
          <template #default="{ row }">
            <IconOk
              v-if="row.root_cause_hit"
              :size="16"
              :stroke-width="2"
              class="inline-block text-success"
            />
            <IconFail
              v-else
              :size="16"
              :stroke-width="2"
              class="inline-block text-danger"
            />
          </template>
        </el-table-column>

        <el-table-column label="工具 F1" width="90" align="right">
          <template #default="{ row }">
            <span class="font-mono text-xs text-fg-muted tabular-nums">
              {{ formatFixed2(row.tool_f1) }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="评审分" width="85" align="right">
          <template #default="{ row }">
            <span class="font-mono text-xs text-fg-muted tabular-nums">
              {{ formatFixed2(row.judge_score) }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="耗时" width="90" align="right">
          <template #default="{ row }">
            <span class="font-mono text-xs text-fg-muted tabular-nums">
              {{ formatDurationMs(row.latency_ms) }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="会话" width="90" align="right">
          <template #default="{ row }">
            <RouterLink
              v-if="row.thread_id"
              :to="`/incidents/${encodeURIComponent(row.thread_id)}`"
              class="inline-flex items-center gap-0.5 text-xs text-brand no-underline hover:underline"
              @click.stop
            >
              <span>查看</span>
              <IconNext :size="13" :stroke-width="1.75" />
            </RouterLink>
            <span v-else class="text-xs text-fg-subtle">—</span>
          </template>
        </el-table-column>
      </el-table>
    </AppCard>

    <!-- Config Snapshot (Collapsed by Default) -->
    <AppCard title="配置快照" collapsible :default-open="false">
      <pre class="m-0 max-h-80 overflow-auto rounded-md bg-surface-2 p-4 font-mono text-xs text-fg">{{ formatJson(detail.config_snapshot) }}</pre>
    </AppCard>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import AppCard from '@/components/base/AppCard.vue'
import CopyableId from '@/components/base/CopyableId.vue'
import EmptyState from '@/components/base/EmptyState.vue'
import MetricTile from '@/components/base/MetricTile.vue'
import PageHeader from '@/components/base/PageHeader.vue'
import { apiClient, ApiRequestError } from '@/api/client'
import {
  IconFail,
  IconLatency,
  IconNavEval,
  IconNext,
  IconOk,
  IconRefresh,
  IconRootCause,
  IconTokens,
  IconTool,
  IconVerify
} from '@/design/icons'
import { categoryLabel, type Tone } from '@/design/labels'
import type { EvalReportDetail } from '@/types/eval'
import {
  formatDurationMs,
  formatJson,
  formatPercent,
  formatTimestamp,
  formatTokens,
  toPercentNumber
} from '@/utils/formatters'

const route = useRoute()
const router = useRouter()

const runBatchId = computed(() => String(route.params.runBatchId || ''))
const detail = ref<EvalReportDetail | null>(null)
const loading = ref(false)
const loadError = ref('')

function formatFixed2(val?: number | null): string {
  if (val === null || val === undefined || Number.isNaN(Number(val))) return '—'
  return Number(val).toFixed(2)
}

function accuracyTone(val?: number | null): Tone {
  const pct = toPercentNumber(val)
  if (pct >= 80) return 'success'
  if (pct >= 50) return 'warning'
  return 'danger'
}

async function loadDetail() {
  if (!runBatchId.value) return
  loading.value = true
  loadError.value = ''
  try {
    detail.value = await apiClient.getEvalReportDetail(runBatchId.value)
  } catch (err) {
    loadError.value =
      err instanceof ApiRequestError
        ? err.message
        : err instanceof Error
          ? err.message
          : '加载评测报告详情失败'
  } finally {
    loading.value = false
  }
}

watch(
  runBatchId,
  () => {
    void loadDetail()
  },
  { immediate: true }
)
</script>
