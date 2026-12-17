package com.nexus.aiops.core.graph;

import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.action.AsyncNodeAction;
import com.alibaba.cloud.ai.graph.exception.GraphStateException;
import com.alibaba.cloud.ai.graph.serializer.plain_text.PlainTextStateSerializer;
import com.alibaba.cloud.ai.graph.serializer.plain_text.jackson.JacksonStateSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.core.event.IncidentEventListener;
import com.nexus.aiops.core.nodes.*;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.NexusStateFactory;
import com.nexus.aiops.core.state.StateModels.*;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Compiles and executes the Spring AI Alibaba StateGraph:
 * START -> TriageNode -> Parallel(Log, Sql, Git, Metrics) -> EvidenceMergeNode -> SummaryNode -> END
 */
@Service
public class TroubleshootingGraphService {

    public record InvestigationCommand(
            String threadId,
            TriggerSource triggerSource,
            String targetService,
            String rawQuery,
            Map<String, Object> alertPayload,
            int lookbackMinutes
    ) {
    }

    public record TroubleshootingRunResult(
            String threadId,
            TriageDecision triageDecision,
            EvidenceBundle evidenceBundle,
            RootCauseReport rootCauseReport,
            int totalSteps,
            int totalTokens,
            long totalLatencyMs,
            Set<String> calledToolFingerprints
    ) {
    }

    private final CompiledGraph compiledGraph;
    private final EventListenerRegistry listenerRegistry;

    public TroubleshootingGraphService(
            TriageNode triageNode,
            LogAgentNode logAgentNode,
            SqlAgentNode sqlAgentNode,
            GitAgentNode gitAgentNode,
            MetricsAgentNode metricsAgentNode,
            EvidenceMergeNode evidenceMergeNode,
            SummaryNode summaryNode,
            EventListenerRegistry listenerRegistry
    ) throws GraphStateException {
        this.listenerRegistry = listenerRegistry;

        ObjectMapper graphMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        PlainTextStateSerializer serializer = new JacksonStateSerializer(
                data -> new OverAllState(data).registerKeyAndStrategy(NexusStateFactory.strategies()),
                graphMapper
        ) {};
        StateGraph graph = new StateGraph("nexus-aiops-troubleshooting", NexusStateFactory.create(), serializer);
        graph.addNode(TriageNode.NODE_NAME, AsyncNodeAction.node_async(triageNode));
        graph.addNode(LogAgentNode.NODE_NAME, AsyncNodeAction.node_async(logAgentNode));
        graph.addNode(SqlAgentNode.NODE_NAME, AsyncNodeAction.node_async(sqlAgentNode));
        graph.addNode(GitAgentNode.NODE_NAME, AsyncNodeAction.node_async(gitAgentNode));
        graph.addNode(MetricsAgentNode.NODE_NAME, AsyncNodeAction.node_async(metricsAgentNode));
        graph.addNode(EvidenceMergeNode.NODE_NAME, AsyncNodeAction.node_async(evidenceMergeNode));
        graph.addNode(SummaryNode.NODE_NAME, AsyncNodeAction.node_async(summaryNode));

        graph.addEdge(StateGraph.START, TriageNode.NODE_NAME);

        // Native Spring AI Alibaba Graph Parallel Fan-out (1..4 active specialists run concurrently)
        graph.addEdge(TriageNode.NODE_NAME, LogAgentNode.NODE_NAME);
        graph.addEdge(TriageNode.NODE_NAME, SqlAgentNode.NODE_NAME);
        graph.addEdge(TriageNode.NODE_NAME, GitAgentNode.NODE_NAME);
        graph.addEdge(TriageNode.NODE_NAME, MetricsAgentNode.NODE_NAME);

        // Fan-in convergence
        graph.addEdge(LogAgentNode.NODE_NAME, EvidenceMergeNode.NODE_NAME);
        graph.addEdge(SqlAgentNode.NODE_NAME, EvidenceMergeNode.NODE_NAME);
        graph.addEdge(GitAgentNode.NODE_NAME, EvidenceMergeNode.NODE_NAME);
        graph.addEdge(MetricsAgentNode.NODE_NAME, EvidenceMergeNode.NODE_NAME);

        graph.addEdge(EvidenceMergeNode.NODE_NAME, SummaryNode.NODE_NAME);
        graph.addEdge(SummaryNode.NODE_NAME, StateGraph.END);

        this.compiledGraph = graph.compile();
    }

    @SuppressWarnings("unchecked")
    public TroubleshootingRunResult execute(InvestigationCommand command, IncidentEventListener listener) {
        long startMs = System.currentTimeMillis();
        Instant end = Instant.now();
        Instant start = end.minus(Math.max(1, command.lookbackMinutes()), ChronoUnit.MINUTES);

        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put(GraphStateKeys.THREAD_ID, command.threadId());
        inputs.put(GraphStateKeys.TRIGGER_SOURCE, command.triggerSource());
        inputs.put(GraphStateKeys.TARGET_SERVICE,
                (command.targetService() == null || command.targetService().isBlank())
                        ? "target-demo-service" : command.targetService());
        inputs.put(GraphStateKeys.RAW_QUERY, command.rawQuery());
        inputs.put(GraphStateKeys.ALERT_PAYLOAD, command.alertPayload() == null ? Map.of() : command.alertPayload());
        inputs.put(GraphStateKeys.TIME_WINDOW, new IncidentTimeWindow(start, end));
        inputs.put(GraphStateKeys.GLOBAL_STEP_COUNT, 0);
        inputs.put(GraphStateKeys.TOTAL_TOKENS_USED, 0);
        inputs.put(GraphStateKeys.CALLED_TOOL_FINGERPRINTS, new LinkedHashSet<String>());

        listenerRegistry.register(command.threadId(), listener);
        try {
            RunnableConfig config = RunnableConfig.builder().threadId(command.threadId()).build();
            OverAllState finalState = compiledGraph.invoke(inputs, config)
                    .orElseThrow(() -> new IllegalStateException("Graph execution returned empty state"));
            long totalLatencyMs = System.currentTimeMillis() - startMs;

            TriageDecision triage = finalState.value(GraphStateKeys.TRIAGE_DECISION, TriageDecision.class).orElse(null);
            EvidenceBundle bundle = finalState.value(GraphStateKeys.MERGED_EVIDENCE_BUNDLE, EvidenceBundle.class).orElse(null);
            RootCauseReport report = finalState.value(GraphStateKeys.ROOT_CAUSE_REPORT, RootCauseReport.class).orElse(null);
            int totalSteps = finalState.value(GraphStateKeys.GLOBAL_STEP_COUNT, Integer.class).orElse(0);
            int totalTokens = finalState.value(GraphStateKeys.TOTAL_TOKENS_USED, Integer.class).orElse(0);
            Set<String> fps = new LinkedHashSet<>();
            finalState.value(GraphStateKeys.CALLED_TOOL_FINGERPRINTS).ifPresent(v -> {
                if (v instanceof Collection<?> col) {
                    col.forEach(item -> fps.add(String.valueOf(item)));
                }
            });

            return new TroubleshootingRunResult(
                    command.threadId(), triage, bundle, report, totalSteps, totalTokens, totalLatencyMs, Set.copyOf(fps));
        } finally {
            listenerRegistry.unregister(command.threadId());
        }
    }
}
