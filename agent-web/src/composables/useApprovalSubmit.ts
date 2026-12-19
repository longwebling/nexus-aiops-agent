import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { apiClient, ApiRequestError } from '@/api/client'
import type { ApprovalRequest, ApprovalResponse } from '@/types/incident'

const APPROVER_STORAGE_KEY = 'nexus.approver'

export function getSavedApprover(): string {
  try {
    return localStorage.getItem(APPROVER_STORAGE_KEY)?.trim() || 'ops-admin'
  } catch {
    return 'ops-admin'
  }
}

export function saveApprover(name: string) {
  try {
    if (name.trim()) {
      localStorage.setItem(APPROVER_STORAGE_KEY, name.trim())
    }
  } catch {
    // Ignore storage errors
  }
}

export function useApprovalSubmit() {
  const submitting = ref(false)
  const pendingDecision = ref<'APPROVED' | 'REJECTED' | null>(null)
  const submitError = ref('')
  const submitErrorStatus = ref<number | null>(null)

  const submitErrorTitle = computed(() => {
    if (submitErrorStatus.value === 409) return '该审批已被处理（可能是重复提交）'
    if (submitErrorStatus.value === 410) return '审批已过期，请重新发起排查'
    return '审批提交失败'
  })

  function clearError() {
    submitError.value = ''
    submitErrorStatus.value = null
  }

  async function submit(
    threadId: string,
    req: ApprovalRequest
  ): Promise<ApprovalResponse | null> {
    if (submitting.value) return null
    const approverName = req.approver.trim()
    if (!approverName) {
      submitError.value = '请填写审批人'
      submitErrorStatus.value = null
      return null
    }

    saveApprover(approverName)
    submitting.value = true
    pendingDecision.value = req.decision
    submitError.value = ''
    submitErrorStatus.value = null

    try {
      const resp = await apiClient.submitApproval(threadId, {
        ...req,
        approver: approverName
      })
      ElMessage.success(
        req.decision === 'APPROVED'
          ? '审批已通过，正在执行修复与复检'
          : '已拒绝执行该高风险操作'
      )
      return resp
    } catch (err) {
      if (err instanceof ApiRequestError) {
        submitErrorStatus.value = err.status
        submitError.value = err.message
      } else {
        submitError.value = err instanceof Error ? err.message : '审批提交异常'
      }
      ElMessage.error(submitError.value)
      return null
    } finally {
      submitting.value = false
      pendingDecision.value = null
    }
  }

  return {
    submitting,
    pendingDecision,
    submitError,
    submitErrorStatus,
    submitErrorTitle,
    clearError,
    submit
  }
}
