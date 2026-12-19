<template>
  <el-drawer
    :model-value="modelValue"
    title="审核并调整执行参数"
    size="520px"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div v-if="approvalRequired" class="flex h-full flex-col">
      <div class="flex-1 space-y-5 overflow-y-auto pr-1">
        <!-- Action Context -->
        <div class="rounded-md bg-surface-2 p-4">
          <div class="text-sm font-semibold text-fg">
            {{ opsActionLabel(approvalRequired.toolName) }}
          </div>
          <div class="mt-1 font-mono text-xs text-fg-subtle">
            {{ approvalRequired.mcpServer || 'mcp-ops-server' }} / {{ approvalRequired.toolName }}
          </div>
        </div>

        <!-- Mode & Reset Controls -->
        <div class="flex items-center justify-between gap-3">
          <el-button plain size="small" @click="resetToProposed">
            重置为 AI 建议
          </el-button>

          <el-switch
            v-model="rawJsonMode"
            size="small"
            active-text="原始 JSON"
            inactive-text="表单模式"
          />
        </div>

        <el-alert
          v-if="submitError"
          type="error"
          show-icon
          :closable="true"
          :title="submitErrorTitle"
          :description="submitError"
          @close="emit('clear-error')"
        />

        <!-- Raw JSON Editor -->
        <div v-if="rawJsonMode" class="space-y-2">
          <el-input
            v-model="rawJsonText"
            type="textarea"
            :rows="10"
            class="font-mono text-xs"
            placeholder="输入合法 JSON 对象"
          />
          <p v-if="rawJsonParseError" class="m-0 text-xs text-danger">
            JSON 语法错误：{{ rawJsonParseError }}
          </p>
        </div>

        <!-- Structured Form Controls -->
        <div v-else class="space-y-4">
          <div
            v-for="key in orderedParamKeys"
            :key="key"
            class="space-y-1.5"
          >
            <div class="flex items-center justify-between gap-2 text-[13px]">
              <label class="font-medium text-fg">{{ opsParamLabel(key) }}</label>
              <span class="font-mono text-xs text-fg-subtle">{{ key }}</span>
            </div>

            <div v-if="isBooleanParam(key)" class="flex h-8 items-center gap-2.5">
              <el-switch v-model="editableParams[key] as boolean" />
              <span class="font-mono text-xs text-fg-muted">
                {{ editableParams[key] ? 'true' : 'false' }}
              </span>
            </div>

            <el-input-number
              v-else-if="isNumericParam(key)"
              v-model="editableParams[key] as number"
              :min="numericBounds(key).min"
              :max="numericBounds(key).max"
              controls-position="right"
              class="!w-full"
            />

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

            <el-select
              v-else-if="key === 'policyMode'"
              v-model="editableParams[key] as string"
              filterable
              allow-create
              default-first-option
              class="w-full"
            >
              <el-option label="切换备用路由" value="SWITCH_FALLBACK_MODEL" />
              <el-option label="开启本地规则兜底" value="ENABLE_LOCAL_RULE_FALLBACK" />
            </el-select>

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

            <el-input
              v-else-if="key === 'reason'"
              v-model="editableParams[key] as string"
              type="textarea"
              :rows="3"
              placeholder="请输入运维审计原因"
            />

            <el-input
              v-else
              v-model="editableParams[key] as string"
            />

            <div v-if="paramHint(key)" class="text-xs text-fg-subtle">
              {{ paramHint(key) }}
            </div>
          </div>
        </div>

        <!-- Approver & Comment -->
        <div class="space-y-4 border-t border-line pt-5">
          <div class="space-y-1.5">
            <label class="block text-[13px] font-medium text-fg">审批人 *</label>
            <el-input v-model="approver" placeholder="ops-admin" />
          </div>

          <div class="space-y-1.5">
            <label class="block text-[13px] font-medium text-fg">审批备注</label>
            <el-input
              v-model="comment"
              placeholder="已核对诊断证据与参数边界，同意执行"
            />
          </div>
        </div>
      </div>

      <!-- Footer -->
      <div class="mt-6 flex justify-end gap-2.5 border-t border-line pt-4">
        <el-button :disabled="submitting" @click="emit('update:modelValue', false)">
          取消
        </el-button>
        <el-button
          type="primary"
          :loading="submitting"
          @click="handleSubmit"
        >
          批准执行
        </el-button>
      </div>
    </div>
  </el-drawer>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getSavedApprover } from '@/composables/useApprovalSubmit'
import { opsActionLabel, opsParamLabel } from '@/design/labels'
import type { ApprovalRequiredPayload } from '@/types/incident'
import {
  BOOLEAN_KEYS,
  CONFIG_KEY_OPTIONS,
  NUMERIC_KEYS,
  coerceParamValue,
  numericBounds,
  paramHint
} from '@/utils/approval'

const props = defineProps<{
  modelValue: boolean
  approvalRequired: ApprovalRequiredPayload | null
  submitting: boolean
  submitError: string
  submitErrorTitle: string
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', val: boolean): void
  (
    e: 'submit',
    payload: {
      approver: string
      comment?: string
      modifiedParams: Record<string, unknown>
    }
  ): void
  (e: 'clear-error'): void
}>()

const editableParams = reactive<Record<string, unknown>>({})
const rawJsonMode = ref(false)
const rawJsonText = ref('{}')
const rawJsonParseError = ref('')

const approver = ref(getSavedApprover())
const comment = ref('已核对诊断证据与参数边界，同意执行')

function hydrateParams() {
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
  () => [props.modelValue, props.approvalRequired] as const,
  ([open]) => {
    if (open) {
      approver.value = getSavedApprover()
      rawJsonMode.value = false
      hydrateParams()
    }
  },
  { deep: true }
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
      rawJsonParseError.value = '必须为 JSON 对象'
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

function resetToProposed() {
  hydrateParams()
  ElMessage.info('已恢复为 AI 原始建议参数')
}

function handleSubmit() {
  if (!approver.value.trim()) {
    ElMessage.warning('请填写审批人')
    return
  }

  let finalParams: Record<string, unknown>
  if (rawJsonMode.value) {
    try {
      const parsed = JSON.parse(rawJsonText.value)
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        ElMessage.error('原始 JSON 必须是一个对象')
        return
      }
      finalParams = parsed as Record<string, unknown>
    } catch (err) {
      ElMessage.error(err instanceof Error ? err.message : 'JSON 格式错误')
      return
    }
  } else {
    finalParams = { ...editableParams }
  }

  emit('submit', {
    approver: approver.value.trim(),
    comment: comment.value.trim() || undefined,
    modifiedParams: finalParams
  })
}
</script>
