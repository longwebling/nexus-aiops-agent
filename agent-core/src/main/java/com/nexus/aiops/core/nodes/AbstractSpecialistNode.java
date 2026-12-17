package com.nexus.aiops.core.nodes;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.event.IncidentEventListener;
import com.nexus.aiops.core.event.SseEventType;
import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.mcp.SpecialistToolProvider;
import com.nexus.aiops.core.react.SpecialistReActRunner;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.StateModels.BranchRunStats;
import com.nexus.aiops.core.state.StateModels.DiagnosticEvidence;
import com.nexus.aiops.core.state.StateModels.EvidenceSource;
import com.nexus.aiops.core.state.StateModels.IncidentTimeWindow;
import com.nexus.aiops.core.state.StateModels.TriageDecision;
import org.springframework.ai.tool.ToolCallback;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Base class for parallel specialist nodes (Log / Sql / Git / Metrics).
 * Short-circuits in 0ms with 0 LLM/MCP cost if not selected by TriageNode;
 * otherwise runs a bounded ReAct loop using only its isolated read-only MCP server.
 */
public abstract class AbstractSpecialistNode implements NodeAction {

    private final SpecialistToolProvider toolProvider;
    private final SpecialistReActRunner reActRunner;
    private final EventListenerRegistry listenerRegistry;

    protected AbstractSpecialistNode(
            SpecialistToolProvider toolProvider,
            SpecialistReActRunner reActRunner,
            EventListenerRegistry listenerRegistry
    ) {
        this.toolProvider = toolProvider;
        this.reActRunner = reActRunner;
        this.listenerRegistry = listenerRegistry;
    }

    protected abstract EvidenceSource evidenceSource();

    protected abstract String nodeName();

    protected abstract String evidenceSlotKey();

    protected abstract String specialistSystemPrompt();

    @Override
    public Map<String, Object> apply(OverAllState state) {
        TriageDecision triage = state.value(GraphStateKeys.TRIAGE_DECISION, TriageDecision.class).orElse(null);
        if (triage != null && triage.activeAgents() != null && !triage.activeAgents().contains(evidenceSource())) {
            // Dynamic subset routing: inactive specialist short-circuits at zero cost
            return Map.of();
        }

        String threadId = state.value(GraphStateKeys.THREAD_ID, String.class).orElse("unknown");
        String rawQuery = state.value(GraphStateKeys.RAW_QUERY, String.class).orElse("");
        IncidentTimeWindow window = state.value(GraphStateKeys.TIME_WINDOW, IncidentTimeWindow.class).orElse(null);
        String targetService = triage != null ? triage.targetService() : "target-demo-service";
        String mcpServer = toolProvider.getServerName(evidenceSource());
        IncidentEventListener listener = listenerRegistry.get(threadId);

        listener.onEvent(IncidentEvent.nodeTransition(
                threadId, SseEventType.AGENT_NODE_STARTED, nodeName(), null,
                nodeName() + " 启动并行取证 (" + mcpServer + ")", 0, 0L,
                Map.of("agentName", nodeName(), "assignedMcpServer", mcpServer, "source", evidenceSource().name())));

        List<ToolCallback> tools = toolProvider.getToolsFor(evidenceSource());
        if (tools.isEmpty()) {
            DiagnosticEvidence unavailable = new DiagnosticEvidence(
                    evidenceSource(), nodeName(), false, 0.0, null,
                    mcpServer + " 当前不可达或未暴露工具，跳过该维度取证",
                    List.of("MCP Server unavailable: " + mcpServer), "");
            return Map.of(evidenceSlotKey(), unavailable);
        }

        String userPrompt = String.format("""
                Incident Query: %s
                Target Service: %s
                Suspect Endpoints: %s
                Time Window: startTime=%s, endTime=%s
                Triage Hypothesis: %s

                Use your available %s tools to collect concrete quantitative evidence, then output a single JSON DiagnosticEvidence object.
                """,
                rawQuery,
                targetService,
                triage == null ? "[]" : triage.suspectEndpoints(),
                window == null ? "" : window.startTime(),
                window == null ? "" : window.endTime(),
                triage == null ? "" : triage.hypothesis(),
                mcpServer
        );

        SpecialistReActRunner.SpecialistRunResult runResult = reActRunner.run(
                threadId,
                nodeName(),
                evidenceSource(),
                mcpServer,
                specialistSystemPrompt(),
                userPrompt,
                tools,
                SpecialistReActRunner.DEFAULT_MAX_TOOL_STEPS,
                listener
        );

        Map<String, Object> updates = new LinkedHashMap<>();
        updates.put(evidenceSlotKey(), runResult.evidence());
        updates.put(statsSlotKey(), new BranchRunStats(
                runResult.stepsExecuted(), runResult.tokensUsed(), runResult.toolFingerprints()));
        return updates;
    }

    private String statsSlotKey() {
        return switch (evidenceSource()) {
            case LOG -> GraphStateKeys.LOG_RUN_STATS;
            case SQL -> GraphStateKeys.SQL_RUN_STATS;
            case GIT -> GraphStateKeys.GIT_RUN_STATS;
            case METRICS -> GraphStateKeys.METRICS_RUN_STATS;
        };
    }
}
