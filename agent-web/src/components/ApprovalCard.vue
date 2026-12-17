<template>
  <section
    v-if="approvalRequired || approvalDecided"
    class="rounded-xl border p-4 shadow-lg transition-colors"
    :class="
      isPending
        ? 'border-amber-500/70 bg-gradient-to-br from-amber-950/35 via-slate-900 to-slate-900'
        : approvalDecided?.decision === 'APPROVED'
          ? 'border-emerald-500/50 bg-slate-900/90'
          : 'border-slate-700 bg-slate-900/90'
    "
  >
    <!-- Header -->
    <div class="flex flex-wrap items-center justify-between gap-3 border-b border-slate-800 pb-3">
      <div class="flex items-center gap-3">
        <div
          class="flex h-9 w-9 items-center justify-center rounded-lg"
          :class="isPending ? 'bg-amber-500/20 text-amber-400' : 'bg-emerald-500/15 text-emerald-400'"
        >
          <el-icon :size="20"><WarningFilled /></el-icon>
        </div>
        <div>
          <div class="flex flex-wrap items-center gap-2">
            <h3 class="text-base font-semibold text-slate-100">
              高危运维操作人工审批 (Human-in-the-Loop)
            </h3>
            <el-tag type="danger" size="small" effect="dark">
              {{ approvalRequired?.riskLevel || 'HIGH_RISK_WRITE' }}
            </el-tag>
            <el-tag v-if="approvalRequired?.approvalId" size="small" type="info" class="font-mono">
              审批单 #{{ approvalRequired.approvalId }}
            </el-tag>
            <el-tag v-if="approvalDecided" :type="decisionTagType(approvalDecided.decision)" size="small">
              {{ approvalDecided.decision }}
            </el-tag>
            <el-tag v-else type="warning" size="small" effect="dark">
              WAITING_APPROVAL
            </el-tag>
          </div>
          <p class="mt-0.5 text-xs text-slate-400">
            目标 MCP: <span class="font-mono text-cyan-300">{{ approvalRequired?.mcpServer || 'mcp-ops-server' }}</span>
            · 执行工具: <span class="font-mono text-amber-300">{{ approvalRequired?.toolName }}</span>
          </p>
        </div>
      </div>

      <div class="flex items-center gap-2">
        <el-button
          v-if="isPending"
          size="small"
          plain
          @click="resetToProposed"
        >
          重置为 AI 建议参数
        </el-button>
        <el-switch
          v-if="isPending"
          v-model="rawJsonMode"
          size="small"
          active-text="原始 JSON"
          inactive-text="表单模式"
        />
      </div>
    </div>

    <!-- Error banner (409 Conflict / 410 Gone / validation) -->
    <el-alert
      v-if="submitError"
      class="mt-3"
      type="error"
      show-icon
      :closable="true"
      :title="submitErrorTitle"
      :description="submitError"
      @close="submitError = ''"
    />

    <!-- Impact & Preliminary Root Cause Summary -->
    <div class="mt-3 grid grid-cols-1 gap-3 lg:grid-cols-2">
      <div class="rounded-lg border border-slate-800 bg-slate-950/75 p-3 text-xs">
        <div class="font-semibold text-amber-300">影响评估与风险提示 (impactSummary)</div>
        <p class="mt-1.5 leading-relaxed text-slate-200">
          {{ approvalRequired?.impactSummary || '该操作将修改线上靶机运行态配置或限流/线程池策略，请人工核对参数后确认。' }}
        </p>
      </div>

      <div
        v-if="approvalRequired?.preliminaryReport"
        class="rounded-lg border border-slate-800 bg-slate-950/75 p-3 text-xs"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <span class="font-semibold text-cyan-300">初步根因诊断摘要 (preliminaryReport)</span>
          <el-tag size="small" type="info">
            {{ categoryLabel(approvalRequired.preliminaryReport.rootCauseCategory) }}
          </el-tag>
        </div>
        <div class="mt-1.5 font-medium text-slate-100">
          {{ approvalRequired.preliminaryReport.summaryTitle }}
        </div>
        <p class="mt-1 line-clamp-3 leading-relaxed text-slate-400">
          {{ approvalRequired.preliminaryReport.rootCauseDetail }}
        </p>
      </div>
    </div>

    <!-- Editable Parameters Section (Pending) -->
    <div v-if="isPending" class="mt-4 rounded-lg border border-slate-800 bg-slate-950/80 p-3.5">
      <div class="mb-3 flex items-center justify-between">
        <span class="text-xs font-semibold text-slate-200">
          可执行参数审核与微调 (`modifiedParams` — 默认预填自 `proposedParams`)
        </span>
        <span class="font-mono text-[11px] text-slate-400">
          toolName = {{ approvalRequired?.toolName }}
        </span>
      </div>

      <!-- Raw JSON Override Editor -->
      <div v-if="rawJsonMode" class="space-y-2">
        <el-input
          v-model="rawJsonText"
          type="textarea"
          :rows="8"
          class="font-mono text-xs"
          placeholder="输入合法 JSON 对象作为 modifiedParams"
        />
        <p v-if="rawJsonParseError" class="text-xs text-rose-400">
          JSON 语法错误: {{ rawJsonParseError }}
        </p>
      </div>

      <!-- Structured Form Controls -->
      <div v-else class="grid grid-cols-1 gap-3 md:grid-cols-2">
        <div
          v-for="key in orderedParamKeys"
          :key="key"
          class="flex flex-col gap-1"
          :class="key === 'reason' ? 'md:col-span-2' : ''"
        >
          <label class="flex items-center justify-between text-xs text-slate-300">
            <span class="font-mono font-medium">{{ key }}</span>
            <span class="text-[10px] text-slate-500">{{ paramHint(key) }}</span>
          </label>

          <!-- Boolean switch -->
          <div v-if="isBooleanParam(key)" class="flex h-8 items-center gap-2">
            <el-switch v-model="editableParams[key] as boolean" />
            <span class="font-mono text-xs text-slate-400">
              {{ editableParams[key] ? 'true' : 'false' }}
            </span>
          </div>

          <!-- Numeric inputs -->
          <el-input-number
            v-else-if="isNumericParam(key)"
            v-model="editableParams[key] as number"
            :min="numericBounds(key).min"
            :max="numericBounds(key).max"
            controls-position="right"
            class="!w-full"
          />

          <!-- Whitelisted configKey select -->
          <el-select
            v-else-if="key === 'configKey'"
            v-model="editableParams[key] as string"
            filterable
            allow-create
            default-first-option
            class="w-full"
          >
            <el-option
              v-for="cfg in CONFIG_KEY_OPTIONS"
              :key="cfg"
              :label="cfg"
              :value="cfg"
            />
          </el-select>

          <!-- policyMode select -->
          <el-select
            v-else-if="key === 'policyMode'"
            v-model="editableParams[key] as string"
            filterable
            allow-create
            default-first-option
            class="w-full"
          >
            <el-option label="SWITCH_FALLBACK_MODEL (切换备用路由)" value="SWITCH_FALLBACK_MODEL" />
            <el-option label="ENABLE_LOCAL_RULE_FALLBACK (开启本地规则兜底)" value="ENABLE_LOCAL_RULE_FALLBACK" />
          </el-select>

          <!-- fallbackRouteAlias select -->
          <el-select
            v-else-if="key === 'fallbackRouteAlias'"
            v-model="editableParams[key] as string"
            filterable
            allow-create
            default-first-option
            class="w-full"
          >
            <el-option label="fast-chat" value="fast-chat" />
            <el-option label="reasoning-pro" value="reasoning-pro" />
          </el-select>

          <!-- reason textarea -->
          <el-input
            v-else-if="key === 'reason'"
            v-model="editableParams[key] as string"
            type="textarea"
            :rows="2"
            placeholder="请输入运维审计原因"
          />

          <!-- Default string input -->
          <el-input
            v-else
            v-model="editableParams[key] as string"
          />
        </div>
      </div>

      <!-- Approver & Comment + Submit Buttons -->
      <div class="mt-4 grid grid-cols-1 gap-3 border-t border-slate-800 pt-3 md:grid-cols-3">
        <div class="flex flex-col gap-1">
          <label class="text-xs font-medium text-slate-300">审批人 (approver) *</label>
          <el-input v-model="approver" placeholder="ops-admin" />
        </div>
        <div class="flex flex-col gap-1 md:col-span-2">
          <label class="text-xs font-medium text-slate-300">审批备注 (comment)</label>
          <el-input
            v-model="comment"
            placeholder="确认根因定位准确，同意按上述参数执行止血"
          />
        </div>
      </div>

      <div class="mt-4 flex flex-wrap items-center justify-end gap-2">
        <el-button
          type="info"
          plain
          :disabled="submitting || submittedDecision !== null"
          :loading="submitting && pendingDecision === 'REJECTED'"
          @click="submitDecision('REJECTED')"
        >
          拒绝执行 (REJECT)
        </el-button>
        <el-button
          type="warning"
          :disabled="submitting || submittedDecision !== null"
          :loading="submitting && pendingDecision === 'APPROVED'"
          @click="submitDecision('APPROVED')"
        >
          批准并签发令牌执行 (APPROVE)
        </el-button>
      </div>
    </div>

    <!-- Decided Read-only Summary -->
    <div v-else-if="approvalDecided" class="mt-3 rounded-lg border border-slate-800 bg-slate-950/75 p-3 text-xs">
      <div class="flex flex-wrap items-center gap-3">
        <span class="font-semibold text-slate-200">审批结果已落库:</span>
        <el-tag :type="decisionTagType(approvalDecided.decision)" size="small">
          {{ approvalDecided.decision }}
        </el-tag>
        <span class="text-slate-400">
          审批人: <span class="font-mono text-slate-200">{{ approvalDecided.approver || '—' }}</span>
        </span>
        <span v-if="approvalDecided.comment" class="text-slate-400">
          备注: <span class="text-slate-200">{{ approvalDecided.comment }}</span>
        </span>
      </div>
      <div v-if="approvalDecided.finalParams" class="mt-2">
        <div class="mb-1 text-[11px] text-slate-400">最终下发参数 (finalParams):</div>
        <pre class="max-h-40 overflow-auto rounded bg-slate-900 p-2 font-mono text-[11px] text-cyan-300">{{ formatJson(approvalDecided.finalParams) }}</pre>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { WarningFilled } from '@element-plus/icons-vue'
import { apiClient, ApiRequestError } from '@/api/client'
import type {
  ApprovalDecidedPayload,
  ApprovalRequiredPayload,
  ApprovalResponse
} from '@/types/incident'
import { categoryLabel, formatJson } from '@/utils/formatters'

const props = defineProps<{
  threadId: string
  sessionStatus: string
  approvalRequired: ApprovalRequiredPayload | null
  approvalDecided: ApprovalDecidedPayload | null
}>()

const emit = defineEmits<{
  (e: 'submitted', resp: ApprovalResponse): void
}>()

const CONFIG_KEY_OPTIONS = [
  'order.search.useIndexedQuery',
  'order.promo.v2.enabled',
  'order.search.maxPageSize',
  'order.fulfill.downstreamTimeoutMs',
  'order.ai.policyMode',
  'order.ai.fallbackRoute'
]

const NUMERIC_KEYS = new Set([
  'qpsLimit',
  'durationSeconds',
  'newMaxPoolSize',
  'downstreamTimeoutMs'
])

const BOOLEAN_KEYS = new Set(['purgeQueuedTasks'])

const editableParams = reactive<Record<string, unknown>>({})
const rawJsonMode = ref(false)
const rawJsonText = ref('{}')
const rawJsonParseError = ref('')

const approver = ref('ops-admin')
const comment = ref('已核对诊断证据与参数边界，同意执行受控止血动作')

const submitting = ref(false)
const pendingDecision = ref<'APPROVED' | 'REJECTED' | null>(null)
const submittedDecision = ref<'APPROVED' | 'REJECTED' | null>(null)
const submitError = ref('')
const submitErrorStatus = ref<number | null>(null)

const isPending = computed(() => {
  if (props.sessionStatus === 'FAILED' || props.sessionStatus === 'COMPLETED') return false
  if (props.approvalDecided) return false
  if (submittedDecision.value) return false
  return props.sessionStatus === 'WAITING_APPROVAL' || Boolean(props.approvalRequired)
})

const submitErrorTitle = computed(() => {
  if (submitErrorStatus.value === 409) return '并发/重复审批拦截 (HTTP 409 Conflict)'
  if (submitErrorStatus.value === 410) return '审批 Checkpoint 已过期 (HTTP 410 Gone)'
  return '审批提交失败'
})

function coerceParamValue(key: string, val: unknown): unknown {
  if (NUMERIC_KEYS.has(key)) {
    const n = Number(val)
    if (Number.isFinite(n)) return n
    if (key === 'qpsLimit') return 50
    if (key === 'durationSeconds') return 600
    if (key === 'newMaxPoolSize') return 16
    if (key === 'downstreamTimeoutMs') return 1500
  }
  if (BOOLEAN_KEYS.has(key)) {
    if (typeof val === 'boolean') return val
    return String(val).toLowerCase() !== 'false'
  }
  if (val === null || val === undefined) return ''
  if (typeof val === 'object') return JSON.stringify(val)
  return String(val)
}

function hydrateParamsFromProposed() {
  for (const k of Object.keys(editableParams)) {
    delete editableParams[k]
  }
  const src = props.approvalRequired?.proposedParams ?? {}
  for (const [k, v] of Object.entries(src)) {
    editableParams[k] = coerceParamValue(k, v)
  }
  rawJsonText.value = JSON.stringify(editableParams, null, 2)
  rawJsonParseError.value = ''
}

watch(
  () => [props.threadId, props.approvalRequired] as const,
  () => {
    submittedDecision.value = null
    submitError.value = ''
    submitErrorStatus.value = null
    hydrateParamsFromProposed()
  },
  { immediate: true, deep: true }
)

watch(rawJsonMode, (enabled) => {
  if (enabled) {
    rawJsonText.value = JSON.stringify(editableParams, null, 2)
    rawJsonParseError.value = ''
  } else {
    try {
      const parsed = JSON.parse(rawJsonText.value) as Record<string, unknown>
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        for (const k of Object.keys(editableParams)) delete editableParams[k]
        for (const [k, v] of Object.entries(parsed)) {
          editableParams[k] = coerceParamValue(k, v)
        }
        rawJsonParseError.value = ''
      }
    } catch {
      // Keep current form params if JSON was mid-edit
    }
  }
})

watch(rawJsonText, (txt) => {
  if (!rawJsonMode.value) return
  try {
    const parsed = JSON.parse(txt)
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      rawJsonParseError.value = '必须为 JSON Object'
    } else {
      rawJsonParseError.value = ''
    }
  } catch (err) {
    rawJsonParseError.value = err instanceof Error ? err.message : 'JSON 解析失败'
  }
})

const orderedParamKeys = computed(() => {
  const keys = Object.keys(editableParams)
  return keys.sort((a, b) => {
    if (a === 'targetService') return -1
    if (b === 'targetService') return 1
    if (a === 'reason') return 1
    if (b === 'reason') return -1
    return 0
  })
})

function isNumericParam(key: string): boolean {
  return NUMERIC_KEYS.has(key) || typeof editableParams[key] === 'number'
}

function isBooleanParam(key: string): boolean {
  return BOOLEAN_KEYS.has(key) || typeof editableParams[key] === 'boolean'
}

function numericBounds(key: string): { min: number; max: number } {
  switch (key) {
    case 'qpsLimit':
      return { min: 1, max: 5000 }
    case 'newMaxPoolSize':
      return { min: 4, max: 128 }
    case 'downstreamTimeoutMs':
      return { min: 100, max: 60000 }
    case 'durationSeconds':
      return { min: 10, max: 86400 }
    default:
      return { min: 0, max: 1000000 }
  }
}

function paramHint(key: string): string {
  switch (key) {
    case 'qpsLimit':
      return '范围 1 ~ 5000'
    case 'newMaxPoolSize':
      return '范围 4 ~ 128'
    case 'downstreamTimeoutMs':
      return '单位 ms'
    case 'durationSeconds':
      return '单位秒'
    case 'rollbackValue':
      return '如 true / false / 100'
    default:
      return ''
  }
}

function resetToProposed() {
  hydrateParamsFromProposed()
  ElMessage.info('已恢复为 AI 原始建议参数')
}

function decisionTagType(decision?: string): 'success' | 'danger' | 'warning' | 'info' {
  if (decision === 'APPROVED') return 'success'
  if (decision === 'REJECTED') return 'danger'
  if (decision === 'EXPIRED') return 'info'
  return 'warning'
}

async function submitDecision(decision: 'APPROVED' | 'REJECTED') {
  if (submitting.value || submittedDecision.value !== null) return

  if (!approver.value.trim()) {
    submitError.value = '请填写审批人 (approver)'
    submitErrorStatus.value = null
    return
  }

  let finalParams: Record<string, unknown> | undefined
  if (decision === 'APPROVED') {
    if (rawJsonMode.value) {
      try {
        const parsed = JSON.parse(rawJsonText.value)
        if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
          submitError.value = '原始 JSON 必须是一个对象'
          return
        }
        finalParams = parsed as Record<string, unknown>
      } catch (err) {
        submitError.value = err instanceof Error ? err.message : 'JSON 格式错误'
        return
      }
    } else {
      finalParams = { ...editableParams }
    }
  }

  submitting.value = true
  pendingDecision.value = decision
  submitError.value = ''
  submitErrorStatus.value = null

  try {
    const resp = await apiClient.submitApproval(props.threadId, {
      approvalId: props.approvalRequired?.approvalId,
      decision,
      approver: approver.value.trim(),
      comment: comment.value.trim() || undefined,
      modifiedParams: finalParams
    })
    submittedDecision.value = decision
    ElMessage.success(
      decision === 'APPROVED'
        ? `审批通过，已签发单次 HMAC 令牌并恢复执行 (${resp.currentStatus})`
        : '已拒绝执行高危操作，会话已归档'
    )
    emit('submitted', resp)
  } catch (err) {
    if (err instanceof ApiRequestError) {
      submitErrorStatus.value = err.status
      submitError.value = err.message
    } else {
      submitError.value = err instanceof Error ? err.message : '审批提交异常'
    }
    ElMessage.error(submitError.value)
  } finally {
    submitting.value = false
    pendingDecision.value = null
  }
}
</script>
