<template>
  <el-dialog
    :model-value="modelValue"
    title="新建排障"
    width="560px"
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
  >
    <el-form label-position="top" :model="form">
      <el-form-item label="故障现象描述" required>
        <div class="mb-2 flex flex-wrap items-center gap-1 text-xs text-fg-subtle">
          <span>示例：</span>
          <template v-for="(preset, idx) in queryPresets" :key="preset.label">
            <span v-if="idx > 0" class="text-fg-subtle">·</span>
            <el-button
              text
              size="small"
              type="primary"
              class="!px-1 !h-auto"
              @click="applyPreset(preset)"
            >
              {{ preset.label }}
            </el-button>
          </template>
        </div>
        <el-input
          v-model="form.query"
          type="textarea"
          :rows="5"
          placeholder="描述异常接口、报错信息、指标突增现象…"
        />
      </el-form-item>

      <el-form-item label="标题（可选）">
        <el-input
          v-model="form.title"
          placeholder="例如：订单查询接口 P99 延迟突增告警"
        />
      </el-form-item>

      <div class="grid grid-cols-2 gap-4">
        <el-form-item label="目标服务" class="!mb-0">
          <el-input v-model="form.targetService" placeholder="target-demo-service" />
        </el-form-item>

        <el-form-item label="回溯时间（分钟）" class="!mb-0">
          <el-input-number
            v-model="form.lookbackMinutes"
            :min="1"
            :max="180"
            controls-position="right"
            class="!w-full"
          />
        </el-form-item>
      </div>
    </el-form>

    <template #footer>
      <div class="flex justify-end gap-2.5">
        <el-button @click="emit('update:modelValue', false)">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="handleSubmit">
          开始排查
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { apiClient, ApiRequestError } from '@/api/client'

const props = defineProps<{
  modelValue: boolean
  initialQuery?: string
  initialTitle?: string
  initialTargetService?: string
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void
  (e: 'started', payload: { threadId: string; title: string }): void
}>()

const queryPresets = [
  {
    label: '慢 SQL',
    title: '订单查询接口 P99 延迟突增告警',
    query:
      '线上 target-demo-service 的 /api/orders/search 接口最近 10 分钟 P99 从 80ms 飙升到 4.2s，同时出现 HikariCP 连接池获取超时报错，请排查根因并给出止血方案。'
  },
  {
    label: '下单 5xx',
    title: '促销下单接口 500 激增',
    query:
      '线上 /api/orders/checkout 接口 5xx 错误率飙升至 60%+，怀疑与近期代码提交或特性开关有关，请并行排查日志、Git 提交与指标。'
  },
  {
    label: '线程池打满',
    title: '异步履约线程池拒绝告警',
    query:
      'target-demo-service /api/orders/fulfill-async 出现大量 RejectedExecutionException，order-fulfill-pool 队列堆积，请定位根因并给出止血方案。'
  },
  {
    label: 'AI 网关限流',
    title: '智能风控接口上游网关报错',
    query:
      '订单风控接口 /api/orders/ai-risk-check 报错率升高，怀疑上游 aegis-llm-gateway 触发限流或超时，请排查并提出降级策略。'
  }
]

const submitting = ref(false)
const form = reactive({
  title: '',
  targetService: 'target-demo-service',
  lookbackMinutes: 15,
  query: ''
})

watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      form.query = props.initialQuery ?? ''
      form.title = props.initialTitle ?? ''
      form.targetService = props.initialTargetService || 'target-demo-service'
      form.lookbackMinutes = 15
    }
  }
)

function applyPreset(preset: { label: string; title: string; query: string }) {
  form.title = preset.title
  form.query = preset.query
}

async function handleSubmit() {
  if (!form.query.trim()) {
    ElMessage.warning('请填写故障现象描述')
    return
  }
  submitting.value = true
  try {
    const res = await apiClient.startInvestigation({
      title: form.title.trim() || undefined,
      query: form.query.trim(),
      targetService: form.targetService.trim() || 'target-demo-service',
      lookbackMinutes: form.lookbackMinutes
    })
    emit('update:modelValue', false)
    ElMessage.success('排障会话已启动')
    emit('started', {
      threadId: res.threadId,
      title: form.title.trim() || form.query.trim().slice(0, 60)
    })
  } catch (err) {
    const msg = err instanceof ApiRequestError ? err.message : '启动排障失败，请确认后端服务已运行'
    ElMessage.error(msg)
  } finally {
    submitting.value = false
  }
}
</script>
