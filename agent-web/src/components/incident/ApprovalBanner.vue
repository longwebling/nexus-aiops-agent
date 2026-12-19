<template>
  <section class="rounded-lg border border-line border-l-4 border-l-warning bg-surface p-6">
    <!-- Header -->
    <div class="flex items-center justify-between gap-4">
      <div class="flex items-center gap-2.5">
        <IconApprovalPending :size="20" :stroke-width="1.75" class="shrink-0 text-warning" />
        <h2 class="m-0 text-base font-semibold text-fg">
          需要你的批准才能继续
        </h2>
      </div>

      <StatusBadge :label="riskLabel(approvalRequired.riskLevel)" />
    </div>

    <!-- Error Alert -->
    <el-alert
      v-if="submitError"
      class="mt-4"
      type="error"
      show-icon
      :closable="true"
      :title="submitErrorTitle"
      :description="submitError"
      @close="emit('clear-error')"
    />

    <!-- Summary Details -->
    <div class="mt-5 space-y-3 text-sm">
      <div v-if="approvalRequired.preliminaryReport" class="flex items-baseline gap-4">
        <span class="w-24 shrink-0 text-[13px] text-fg-muted">初步诊断</span>
        <span class="min-w-0 flex-1 text-fg">
          <span class="font-medium">
            {{ categoryLabel(approvalRequired.preliminaryReport.rootCauseCategory).text }}
          </span>
          <span class="mx-1.5 text-fg-subtle">·</span>
          <span>{{ approvalRequired.preliminaryReport.summaryTitle }}</span>
        </span>
      </div>

      <div class="flex items-baseline gap-4">
        <span class="w-24 shrink-0 text-[13px] text-fg-muted">拟执行操作</span>
        <div class="min-w-0 flex-1">
          <div class="font-medium text-fg">
            {{ describeOpsAction(approvalRequired.toolName, approvalRequired.proposedParams) }}
          </div>
          <div class="mt-0.5 font-mono text-xs text-fg-subtle">
            {{ approvalRequired.mcpServer || 'mcp-ops-server' }} / {{ approvalRequired.toolName }}
          </div>
        </div>
      </div>

      <div class="flex items-baseline gap-4">
        <span class="w-24 shrink-0 text-[13px] text-fg-muted">影响评估</span>
        <p class="m-0 min-w-0 flex-1 leading-6 text-fg-muted">
          {{
            approvalRequired.impactSummary ||
            '该操作将修改线上靶机运行态配置或限流、线程池策略，请人工核对参数后确认。'
          }}
        </p>
      </div>
    </div>

    <!-- Action Footer -->
    <div class="mt-6 flex items-center justify-end gap-3 border-t border-line pt-4">
      <el-button
        plain
        :disabled="submitting"
        :loading="submitting && pendingDecision === 'REJECTED'"
        @click="handleReject"
      >
        拒绝
      </el-button>

      <el-button
        plain
        :disabled="submitting"
        @click="emit('open-params')"
      >
        调整参数
      </el-button>

      <el-button
        type="primary"
        :disabled="submitting"
        :loading="submitting && pendingDecision === 'APPROVED'"
        @click="handleApproveDirect"
      >
        批准执行
      </el-button>
    </div>
  </section>
</template>

<script setup lang="ts">
import { ElMessageBox } from 'element-plus'
import StatusBadge from '@/components/base/StatusBadge.vue'
import { IconApprovalPending } from '@/design/icons'
import { categoryLabel, describeOpsAction, riskLabel } from '@/design/labels'
import type { ApprovalRequiredPayload } from '@/types/incident'
import { formatJson } from '@/utils/formatters'

const props = defineProps<{
  approvalRequired: ApprovalRequiredPayload
  submitting: boolean
  pendingDecision: 'APPROVED' | 'REJECTED' | null
  submitError: string
  submitErrorTitle: string
}>()

const emit = defineEmits<{
  (e: 'approve-direct'): void
  (e: 'open-params'): void
  (e: 'reject', comment: string): void
  (e: 'clear-error'): void
}>()

async function handleApproveDirect() {
  const actionDesc = describeOpsAction(
    props.approvalRequired.toolName,
    props.approvalRequired.proposedParams
  )
  const paramsPreview = formatJson(props.approvalRequired.proposedParams)
  try {
    await ElMessageBox.confirm(
      `即将执行「${actionDesc}」，参数：\n${paramsPreview}`,
      '确认执行该操作？',
      {
        confirmButtonText: '批准并执行',
        cancelButtonText: '取消',
        type: 'warning'
      }
    )
    emit('approve-direct')
  } catch {
    // User cancelled
  }
}

async function handleReject() {
  try {
    const res = await ElMessageBox.prompt('可填写拒绝原因以便后续审计（可选）', '拒绝执行操作', {
      confirmButtonText: '确认拒绝',
      cancelButtonText: '取消',
      inputPlaceholder: '例如：需进一步人工确认后再变更'
    })
    emit('reject', res.value?.trim() || '')
  } catch {
    // User cancelled
  }
}
</script>
