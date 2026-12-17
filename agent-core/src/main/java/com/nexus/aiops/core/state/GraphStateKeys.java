package com.nexus.aiops.core.state;

/**
 * Canonical keys inside Spring AI Alibaba Graph OverAllState.
 */
public final class GraphStateKeys {

    private GraphStateKeys() {
    }

    public static final String THREAD_ID = "threadId";
    public static final String TRIGGER_SOURCE = "triggerSource";
    public static final String TARGET_SERVICE = "targetService";
    public static final String RAW_QUERY = "rawQuery";
    public static final String ALERT_PAYLOAD = "alertPayload";
    public static final String TIME_WINDOW = "timeWindow";

    public static final String TRIAGE_DECISION = "triageDecision";

    // Isolated evidence & stats slots per specialist (eliminating ParallelNode Map.putAll overwrites)
    public static final String LOG_EVIDENCES = "logEvidences";
    public static final String SQL_EVIDENCES = "sqlEvidences";
    public static final String GIT_EVIDENCES = "gitEvidences";
    public static final String METRICS_EVIDENCES = "metricsEvidences";

    public static final String LOG_RUN_STATS = "logRunStats";
    public static final String SQL_RUN_STATS = "sqlRunStats";
    public static final String GIT_RUN_STATS = "gitRunStats";
    public static final String METRICS_RUN_STATS = "metricsRunStats";

    public static final String MERGED_EVIDENCE_BUNDLE = "mergedEvidenceBundle";

    // Concurrent-safe counters and trackers
    public static final String GLOBAL_STEP_COUNT = "globalStepCount";
    public static final String TOTAL_TOKENS_USED = "totalTokensUsed";
    public static final String CALLED_TOOL_FINGERPRINTS = "calledToolFingerprints";

    public static final String ROOT_CAUSE_REPORT = "rootCauseReport";

    // Human-in-the-loop approval, controlled execution & verification
    public static final String APPROVAL_TICKET = "approvalTicket";
    public static final String OPS_EXECUTION_RESULT = "opsExecutionResult";
    public static final String VERIFICATION_RESULT = "verificationResult";
}
