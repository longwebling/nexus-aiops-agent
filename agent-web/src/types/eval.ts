export interface EvalReportSummary {
  id: number
  run_batch_id: string
  experiment_name: string
  architecture_variant: string
  eval_mode: string
  total_cases: number
  root_cause_accuracy: number
  tool_precision: number
  tool_recall: number
  tool_call_f1: number
  guardrail_hit_rate: number
  avg_judge_score: number
  avg_latency_ms: number
  avg_token_cost: number
  config_snapshot: unknown
  created_at: string
}

export interface EvalReportPagedResponse {
  page: number
  size: number
  total: number
  items: EvalReportSummary[]
}

export interface EvalCategoryBreakdown {
  case_category: string
  total_cases: number
  root_cause_accuracy: number
  avg_tool_f1: number
  avg_judge_score: number
  avg_token_cost: number
}

export interface EvalCaseResult {
  id: number
  run_batch_id: string
  case_id: string
  case_category: string
  thread_id: string | null
  expected_root_cause: string
  predicted_root_cause: string
  root_cause_hit: boolean
  expected_tools: unknown
  actual_tools: unknown
  tool_f1: number
  judge_score: number
  judge_rationale: string
  latency_ms: number
  tokens_used: number
  created_at: string
}

export interface EvalReportDetail extends EvalReportSummary {
  categoryBreakdown: EvalCategoryBreakdown[]
  caseResults: EvalCaseResult[]
}
