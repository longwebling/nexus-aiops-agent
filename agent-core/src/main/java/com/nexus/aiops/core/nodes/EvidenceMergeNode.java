package com.nexus.aiops.core.nodes;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.event.SseEventType;
import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.StateModels.*;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;

/**
 * 2. EvidenceMergeNode (pure deterministic Java Fan-in node):
 * Collects all specialist evidences from isolated state slots and builds a chronologically
 * aligned multi-source timeline before invoking SummaryNode.
 */
@Component
public class EvidenceMergeNode implements NodeAction {

    public static final String NODE_NAME = "EvidenceMergeNode";
    private final EventListenerRegistry listenerRegistry;

    public EvidenceMergeNode(EventListenerRegistry listenerRegistry) {
        this.listenerRegistry = listenerRegistry;
    }

    @Override
    public Map<String, Object> apply(OverAllState state) {
        String threadId = state.value(GraphStateKeys.THREAD_ID, String.class).orElse("unknown");
        String targetService = state.value(GraphStateKeys.TARGET_SERVICE, String.class).orElse("target-demo-service");
        IncidentTimeWindow window = state.value(GraphStateKeys.TIME_WINDOW, IncidentTimeWindow.class).orElse(null);
        TriageDecision triage = state.value(GraphStateKeys.TRIAGE_DECISION, TriageDecision.class).orElse(null);

        List<DiagnosticEvidence> merged = new ArrayList<>();
        collectSlot(state, GraphStateKeys.LOG_EVIDENCES, merged);
        collectSlot(state, GraphStateKeys.SQL_EVIDENCES, merged);
        collectSlot(state, GraphStateKeys.GIT_EVIDENCES, merged);
        collectSlot(state, GraphStateKeys.METRICS_EVIDENCES, merged);

        List<TimelineEvent> alignedTimeline = merged.stream()
                .filter(DiagnosticEvidence::anomalyDetected)
                .sorted(Comparator.comparing(
                        e -> e.firstAnomalyTime() != null ? e.firstAnomalyTime() : Instant.MAX))
                .map(e -> new TimelineEvent(
                        e.firstAnomalyTime() != null ? e.firstAnomalyTime().toString() : "unknown",
                        e.source().name(),
                        e.headline()))
                .toList();

        EvidenceBundle bundle = new EvidenceBundle(
                threadId,
                triage != null ? triage.targetService() : targetService,
                window,
                triage,
                List.copyOf(merged),
                alignedTimeline
        );

        List<String> anomalySources = merged.stream()
                .filter(DiagnosticEvidence::anomalyDetected)
                .map(e -> e.source().name())
                .distinct()
                .toList();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("evidenceCount", merged.size());
        payload.put("anomalySources", anomalySources);
        payload.put("alignedTimelinePreview", alignedTimeline);

        listenerRegistry.get(threadId).onEvent(IncidentEvent.nodeTransition(
                threadId, SseEventType.EVIDENCE_MERGED, NODE_NAME, null,
                String.format("已汇聚 %d 路专家证据，其中 %d 路检测到明确异常 %s", merged.size(), anomalySources.size(), anomalySources),
                0, 0L, payload));

        int branchSteps = 0;
        int branchTokens = 0;
        Set<String> branchFingerprints = new LinkedHashSet<>();
        for (String statsKey : List.of(
                GraphStateKeys.LOG_RUN_STATS,
                GraphStateKeys.SQL_RUN_STATS,
                GraphStateKeys.GIT_RUN_STATS,
                GraphStateKeys.METRICS_RUN_STATS)) {
            Optional<BranchRunStats> statsOpt = state.value(statsKey, BranchRunStats.class);
            if (statsOpt.isPresent()) {
                BranchRunStats s = statsOpt.get();
                branchSteps += s.stepsExecuted();
                branchTokens += s.tokensUsed();
                if (s.toolFingerprints() != null) {
                    branchFingerprints.addAll(s.toolFingerprints());
                }
            }
        }

        int prevSteps = state.value(GraphStateKeys.GLOBAL_STEP_COUNT, Integer.class).orElse(0);
        int prevTokens = state.value(GraphStateKeys.TOTAL_TOKENS_USED, Integer.class).orElse(0);
        Set<String> allFingerprints = new LinkedHashSet<>(branchFingerprints);
        state.value(GraphStateKeys.CALLED_TOOL_FINGERPRINTS).ifPresent(v -> {
            if (v instanceof Collection<?> col) {
                col.forEach(item -> allFingerprints.add(String.valueOf(item)));
            }
        });

        Map<String, Object> updates = new LinkedHashMap<>();
        updates.put(GraphStateKeys.MERGED_EVIDENCE_BUNDLE, bundle);
        updates.put(GraphStateKeys.GLOBAL_STEP_COUNT, prevSteps + branchSteps);
        updates.put(GraphStateKeys.TOTAL_TOKENS_USED, prevTokens + branchTokens);
        updates.put(GraphStateKeys.CALLED_TOOL_FINGERPRINTS, allFingerprints);
        return updates;
    }

    private static void collectSlot(OverAllState state, String key, List<DiagnosticEvidence> out) {
        state.value(key).ifPresent(val -> {
            if (val instanceof DiagnosticEvidence single) {
                out.add(single);
            } else if (val instanceof Collection<?> col) {
                for (Object item : col) {
                    if (item instanceof DiagnosticEvidence ev) {
                        out.add(ev);
                    }
                }
            }
        });
    }
}
