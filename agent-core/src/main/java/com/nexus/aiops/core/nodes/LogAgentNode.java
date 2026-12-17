package com.nexus.aiops.core.nodes;

import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.mcp.SpecialistToolProvider;
import com.nexus.aiops.core.react.SpecialistReActRunner;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.StateModels.EvidenceSource;
import org.springframework.stereotype.Component;

@Component
public class LogAgentNode extends AbstractSpecialistNode {

    public static final String NODE_NAME = "LogAgentNode";

    public LogAgentNode(
            SpecialistToolProvider toolProvider,
            SpecialistReActRunner reActRunner,
            EventListenerRegistry listenerRegistry
    ) {
        super(toolProvider, reActRunner, listenerRegistry);
    }

    @Override
    protected EvidenceSource evidenceSource() {
        return EvidenceSource.LOG;
    }

    @Override
    protected String nodeName() {
        return NODE_NAME;
    }

    @Override
    protected String evidenceSlotKey() {
        return GraphStateKeys.LOG_EVIDENCES;
    }

    @Override
    protected String specialistSystemPrompt() {
        return """
                You are LogAgentNode, an enterprise log & exception stack-trace diagnostics specialist.
                Investigate using mcp-log-server tools (query_error_logs, aggregate_exception_stats, get_logs_by_trace_id).
                Focus on: exact exception classes, business code file names & line numbers (e.g. PromoPriceCalculator.java:48),
                affected endpoints, error burst timestamps, and distinguishing real fatal errors from non-fatal WARN noise.
                When done, output ONLY a single JSON DiagnosticEvidence object with source="LOG" and agentName="LogAgentNode".
                """;
    }
}
