package com.nexus.aiops.core.graph;

import com.alibaba.cloud.ai.graph.CompileConfig;
import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.action.AsyncEdgeAction;
import com.alibaba.cloud.ai.graph.action.AsyncNodeAction;
import com.alibaba.cloud.ai.graph.checkpoint.BaseCheckpointSaver;
import com.alibaba.cloud.ai.graph.checkpoint.Checkpoint;
import com.alibaba.cloud.ai.graph.checkpoint.config.SaverConfig;
import com.alibaba.cloud.ai.graph.checkpoint.savers.MemorySaver;
import com.alibaba.cloud.ai.graph.exception.GraphStateException;
import com.alibaba.cloud.ai.graph.serializer.plain_text.PlainTextStateSerializer;
import com.alibaba.cloud.ai.graph.serializer.plain_text.jackson.JacksonStateSerializer;
import com.alibaba.cloud.ai.graph.state.StateSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.core.event.IncidentEventListener;
import com.nexus.aiops.core.nodes.*;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.NexusStateFactory;
import com.nexus.aiops.core.state.StateModels.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Compiles and executes the Spring AI Alibaba StateGraph:
 * START -> TriageNode -> Parallel(Log, Sql, Git, Metrics) -> EvidenceMergeNode -> SummaryNode
 *       -> [high-risk] (Interrupt before OpsExecuteNode) -> OpsExecuteNode -> VerifyNode -> END
 *       -> [no high-risk] -> END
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
            Set<String> calledToolFingerprints,
            boolean interruptedForApproval,
            OpsExecutionResult opsExecutionResult,
            VerificationResult verificationResult
    ) {
        public TroubleshootingRunResult(
                String threadId,
                TriageDecision triageDecision,
                EvidenceBundle evidenceBundle,
                RootCauseReport rootCauseReport,
                int totalSteps,
                int totalTokens,
                long totalLatencyMs,
                Set<String> calledToolFingerprints
        ) {
            this(threadId, triageDecision, evidenceBundle, rootCauseReport,
                    totalSteps, totalTokens, totalLatencyMs, calledToolFingerprints,
                    false, null, null);
        }
    }

    private final TriageNode triageNode;
    private final LogAgentNode logAgentNode;
    private final SqlAgentNode sqlAgentNode;
    private final GitAgentNode gitAgentNode;
    private final MetricsAgentNode metricsAgentNode;
    private final EvidenceMergeNode evidenceMergeNode;
    private final SummaryNode summaryNode;
    private final OpsExecuteNode opsExecuteNode;
    private final VerifyNode verifyNode;
    private final BaseCheckpointSaver checkpointSaver;
    private final EventListenerRegistry listenerRegistry;
    private final CompiledGraph defaultCompiledGraph;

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
        this(triageNode, logAgentNode, sqlAgentNode, gitAgentNode, metricsAgentNode,
                evidenceMergeNode, summaryNode, null, null, new MemorySaver(), listenerRegistry);
    }

    @Autowired
    public TroubleshootingGraphService(
            TriageNode triageNode,
            LogAgentNode logAgentNode,
            SqlAgentNode sqlAgentNode,
            GitAgentNode gitAgentNode,
            MetricsAgentNode metricsAgentNode,
            EvidenceMergeNode evidenceMergeNode,
            SummaryNode summaryNode,
            OpsExecuteNode opsExecuteNode,
            VerifyNode verifyNode,
            BaseCheckpointSaver checkpointSaver,
            EventListenerRegistry listenerRegistry
    ) throws GraphStateException {
        this.triageNode = triageNode;
        this.logAgentNode = logAgentNode;
        this.sqlAgentNode = sqlAgentNode;
        this.gitAgentNode = gitAgentNode;
        this.metricsAgentNode = metricsAgentNode;
        this.evidenceMergeNode = evidenceMergeNode;
        this.summaryNode = summaryNode;
        this.opsExecuteNode = opsExecuteNode;
        this.verifyNode = verifyNode;
        this.checkpointSaver = checkpointSaver != null ? checkpointSaver : new MemorySaver();
        this.listenerRegistry = listenerRegistry;
        this.defaultCompiledGraph = buildCompiledGraph();
    }

    private CompiledGraph buildCompiledGraph() throws GraphStateException {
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

        SaverConfig saverConfig = SaverConfig.builder()
                .type("redis")
                .register("redis", this.checkpointSaver)
                .build();

        if (opsExecuteNode != null && verifyNode != null) {
            graph.addNode(OpsExecuteNode.NODE_NAME, AsyncNodeAction.node_async(opsExecuteNode));
            graph.addNode(VerifyNode.NODE_NAME, AsyncNodeAction.node_async(verifyNode));

            graph.addConditionalEdges(
                    SummaryNode.NODE_NAME,
                    AsyncEdgeAction.edge_async(state -> {
                        RootCauseReport report = state.value(GraphStateKeys.ROOT_CAUSE_REPORT, RootCauseReport.class).orElse(null);
                        if (report != null && report.requiresHighRiskAction() && report.proposedAction() != null) {
                            return OpsExecuteNode.NODE_NAME;
                        }
                        return StateGraph.END;
                    }),
                    Map.of(OpsExecuteNode.NODE_NAME, OpsExecuteNode.NODE_NAME, StateGraph.END, StateGraph.END)
            );
            graph.addEdge(OpsExecuteNode.NODE_NAME, VerifyNode.NODE_NAME);
            graph.addEdge(VerifyNode.NODE_NAME, StateGraph.END);

            CompileConfig compileConfig = CompileConfig.builder()
                    .saverConfig(saverConfig)
                    .interruptBefore(OpsExecuteNode.NODE_NAME)
                    .build();
            return graph.compile(compileConfig);
        } else {
            graph.addEdge(SummaryNode.NODE_NAME, StateGraph.END);
            CompileConfig compileConfig = CompileConfig.builder()
                    .saverConfig(saverConfig)
                    .build();
            return graph.compile(compileConfig);
        }
    }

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
            // Compile an isolated graph instance per execution so concurrent runs do not share CompiledGraph.overAllState
            CompiledGraph compiledGraph = buildCompiledGraph();
            RunnableConfig config = RunnableConfig.builder().threadId(command.threadId()).build();
            OverAllState finalState = compiledGraph.invoke(inputs, config)
                    .orElseThrow(() -> new IllegalStateException("Graph execution returned empty state"));
            long totalLatencyMs = System.currentTimeMillis() - startMs;

            boolean interrupted = compiledGraph.stateOf(config)
                    .map(snapshot -> OpsExecuteNode.NODE_NAME.equals(snapshot.next()))
                    .orElse(false);

            return buildRunResult(command.threadId(), finalState, totalLatencyMs, interrupted);
        } catch (GraphStateException ex) {
            throw new IllegalStateException("Failed to build troubleshooting graph: " + ex.getMessage(), ex);
        } finally {
            listenerRegistry.unregister(command.threadId());
        }
    }

    public TroubleshootingRunResult resumeAfterApproval(
            String threadId,
            ApprovalTicket ticket,
            IncidentEventListener listener
    ) {
        long startMs = System.currentTimeMillis();
        RunnableConfig config = RunnableConfig.builder().threadId(threadId).build();

        if (ticket == null
                || ticket.decision() == ApprovalDecisionStatus.REJECTED
                || ticket.decision() == ApprovalDecisionStatus.EXPIRED) {
            Optional<StateSnapshot> snapshotOpt = defaultCompiledGraph.stateOf(config);
            checkpointSaver.clear(config);
            long latencyMs = System.currentTimeMillis() - startMs;
            if (snapshotOpt.isPresent() && snapshotOpt.get().state() != null) {
                return buildRunResult(threadId, snapshotOpt.get().state(), latencyMs, false);
            }
            return new TroubleshootingRunResult(
                    threadId, null, null, null, 0, 0, latencyMs, Set.of(), false, null, null);
        }

        listenerRegistry.register(threadId, listener);
        try {
            // Compile an isolated graph instance and seed its overAllState from the persisted checkpoint
            // because AsyncNodeGenerator.next() passes CompiledGraph.overAllState() to resumed nodes.
            CompiledGraph resumeGraph = buildCompiledGraph();
            RunnableConfig updatedConfig = resumeGraph.updateState(
                    config, Map.of(GraphStateKeys.APPROVAL_TICKET, ticket));

            Checkpoint hydratedCheckpoint = checkpointSaver.get(updatedConfig)
                    .orElseThrow(() -> new IllegalStateException("Checkpoint not found for threadId=" + threadId));
            if (hydratedCheckpoint.getState() != null && !hydratedCheckpoint.getState().isEmpty()) {
                resumeGraph.overAllState().input(hydratedCheckpoint.getState());
            }

            resumeGraph.resume(
                    new OverAllState.HumanFeedback(Map.of(), OpsExecuteNode.NODE_NAME),
                    updatedConfig
            ).orElseThrow(() -> new IllegalStateException("Graph resume returned empty state for threadId=" + threadId));

            long totalLatencyMs = System.currentTimeMillis() - startMs;
            return buildRunResult(threadId, resumeGraph.overAllState(), totalLatencyMs, false);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to resume graph after approval for threadId=" + threadId + ": " + ex.getMessage(), ex);
        } finally {
            listenerRegistry.unregister(threadId);
        }
    }

    public boolean hasCheckpoint(String threadId) {
        if (threadId == null || threadId.isBlank()) {
            return false;
        }
        return checkpointSaver.get(RunnableConfig.builder().threadId(threadId).build()).isPresent();
    }

    private TroubleshootingRunResult buildRunResult(
            String threadId,
            OverAllState finalState,
            long totalLatencyMs,
            boolean interrupted
    ) {
        TriageDecision triage = finalState.value(GraphStateKeys.TRIAGE_DECISION, TriageDecision.class).orElse(null);
        EvidenceBundle bundle = finalState.value(GraphStateKeys.MERGED_EVIDENCE_BUNDLE, EvidenceBundle.class).orElse(null);
        RootCauseReport report = finalState.value(GraphStateKeys.ROOT_CAUSE_REPORT, RootCauseReport.class).orElse(null);
        int totalSteps = finalState.value(GraphStateKeys.GLOBAL_STEP_COUNT, Integer.class).orElse(0);
        int totalTokens = finalState.value(GraphStateKeys.TOTAL_TOKENS_USED, Integer.class).orElse(0);
        OpsExecutionResult opsResult = finalState.value(GraphStateKeys.OPS_EXECUTION_RESULT, OpsExecutionResult.class).orElse(null);
        VerificationResult verifyResult = finalState.value(GraphStateKeys.VERIFICATION_RESULT, VerificationResult.class).orElse(null);

        Set<String> fps = new LinkedHashSet<>();
        finalState.value(GraphStateKeys.CALLED_TOOL_FINGERPRINTS).ifPresent(v -> {
            if (v instanceof Collection<?> col) {
                col.forEach(item -> fps.add(String.valueOf(item)));
            }
        });

        return new TroubleshootingRunResult(
                threadId, triage, bundle, report, totalSteps, totalTokens, totalLatencyMs,
                Set.copyOf(fps), interrupted, opsResult, verifyResult);
    }
}
