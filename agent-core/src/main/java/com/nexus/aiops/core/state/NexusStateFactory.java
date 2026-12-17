package com.nexus.aiops.core.state;

import com.alibaba.cloud.ai.graph.KeyStrategy;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.OverAllStateFactory;
import com.alibaba.cloud.ai.graph.state.strategy.ReplaceStrategy;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Registers all NexusGraphState keys with their concurrency-safe Reducer strategies.
 */
public final class NexusStateFactory {

    private NexusStateFactory() {
    }

    public static OverAllStateFactory create() {
        return () -> {
            OverAllState state = new OverAllState();
            state.registerKeyAndStrategy(strategies());
            return state;
        };
    }

    public static Map<String, KeyStrategy> strategies() {
        Map<String, KeyStrategy> strategies = new LinkedHashMap<>();

        // Overwrite keys (single-writer phases)
        ReplaceStrategy replace = new ReplaceStrategy();
        strategies.put(GraphStateKeys.THREAD_ID, replace);
        strategies.put(GraphStateKeys.TRIGGER_SOURCE, replace);
        strategies.put(GraphStateKeys.TARGET_SERVICE, replace);
        strategies.put(GraphStateKeys.RAW_QUERY, replace);
        strategies.put(GraphStateKeys.ALERT_PAYLOAD, replace);
        strategies.put(GraphStateKeys.TIME_WINDOW, replace);
        strategies.put(GraphStateKeys.TRIAGE_DECISION, replace);
        strategies.put(GraphStateKeys.MERGED_EVIDENCE_BUNDLE, replace);
        strategies.put(GraphStateKeys.ROOT_CAUSE_REPORT, replace);
        strategies.put(GraphStateKeys.APPROVAL_TICKET, replace);
        strategies.put(GraphStateKeys.OPS_EXECUTION_RESULT, replace);
        strategies.put(GraphStateKeys.VERIFICATION_RESULT, replace);

        // Isolated per-specialist evidence slots & stats (ReplaceStrategy prevents duplicate entries on checkpoint resume)
        strategies.put(GraphStateKeys.LOG_EVIDENCES, replace);
        strategies.put(GraphStateKeys.SQL_EVIDENCES, replace);
        strategies.put(GraphStateKeys.GIT_EVIDENCES, replace);
        strategies.put(GraphStateKeys.METRICS_EVIDENCES, replace);

        strategies.put(GraphStateKeys.LOG_RUN_STATS, replace);
        strategies.put(GraphStateKeys.SQL_RUN_STATS, replace);
        strategies.put(GraphStateKeys.GIT_RUN_STATS, replace);
        strategies.put(GraphStateKeys.METRICS_RUN_STATS, replace);

        // Concurrent additive / union trackers
        SumKeyStrategy sum = new SumKeyStrategy();
        strategies.put(GraphStateKeys.GLOBAL_STEP_COUNT, sum);
        strategies.put(GraphStateKeys.TOTAL_TOKENS_USED, sum);
        strategies.put(GraphStateKeys.CALLED_TOOL_FINGERPRINTS, new SetUnionKeyStrategy());

        return strategies;
    }
}
