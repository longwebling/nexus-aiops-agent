package com.nexus.aiops.core.nodes;

import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.mcp.SpecialistToolProvider;
import com.nexus.aiops.core.react.SpecialistReActRunner;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.StateModels.EvidenceSource;
import org.springframework.stereotype.Component;

@Component
public class GitAgentNode extends AbstractSpecialistNode {

    public static final String NODE_NAME = "GitAgentNode";

    public GitAgentNode(
            SpecialistToolProvider toolProvider,
            SpecialistReActRunner reActRunner,
            EventListenerRegistry listenerRegistry
    ) {
        super(toolProvider, reActRunner, listenerRegistry);
    }

    @Override
    protected EvidenceSource evidenceSource() {
        return EvidenceSource.GIT;
    }

    @Override
    protected String nodeName() {
        return NODE_NAME;
    }

    @Override
    protected String evidenceSlotKey() {
        return GraphStateKeys.GIT_EVIDENCES;
    }

    @Override
    protected String specialistSystemPrompt() {
        return """
                You are GitAgentNode, a code & configuration change tracking specialist.
                Investigate using mcp-git-server tools (list_recent_commits, get_commit_diff, blame_source_lines).
                Focus on: suspicious recent commits modifying business code or runtime configs (e.g. maxPageSize,
                promo switches, missing null checks), exact commit IDs, authors, timestamps, and risky diffs.
                Ignore benign documentation or changelog commits.
                When done, output ONLY a single JSON DiagnosticEvidence object with source="GIT" and agentName="GitAgentNode".
                """;
    }
}
