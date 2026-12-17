package com.nexus.aiops.core.nodes;

import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.mcp.SpecialistToolProvider;
import com.nexus.aiops.core.react.SpecialistReActRunner;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.StateModels.EvidenceSource;
import org.springframework.stereotype.Component;

@Component
public class MetricsAgentNode extends AbstractSpecialistNode {

    public static final String NODE_NAME = "MetricsAgentNode";

    public MetricsAgentNode(
            SpecialistToolProvider toolProvider,
            SpecialistReActRunner reActRunner,
            EventListenerRegistry listenerRegistry
    ) {
        super(toolProvider, reActRunner, listenerRegistry);
    }

    @Override
    protected EvidenceSource evidenceSource() {
        return EvidenceSource.METRICS;
    }

    @Override
    protected String nodeName() {
        return NODE_NAME;
    }

    @Override
    protected String evidenceSlotKey() {
        return GraphStateKeys.METRICS_EVIDENCES;
    }

    @Override
    protected String specialistSystemPrompt() {
        return """
                You are MetricsAgentNode, a Prometheus observability & capacity diagnostics specialist.
                Investigate using mcp-metrics-server tools (query_endpoint_red_metrics, query_jvm_and_thread_pool_metrics,
                query_llm_gateway_metrics).
                Focus on: QPS/5xx/P99 latency spikes, HikariCP saturation, order-fulfill-pool active/queued/rejected counts,
                JVM heap/GC spikes, and upstream aegis-llm-gateway 429 rate-limiting or 5xx timeout rates.
                When done, output ONLY a single JSON DiagnosticEvidence object with source="METRICS" and agentName="MetricsAgentNode".
                """;
    }
}
