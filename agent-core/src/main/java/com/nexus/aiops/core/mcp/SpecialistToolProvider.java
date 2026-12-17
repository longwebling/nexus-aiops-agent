package com.nexus.aiops.core.mcp;

import com.nexus.aiops.core.state.StateModels.EvidenceSource;
import org.springframework.ai.tool.ToolCallback;

import java.util.List;

/**
 * Abstraction providing isolated read-only ToolCallbacks per specialist EvidenceSource.
 * Implemented by McpClientRegistry in production and mock/replay providers in tests & eval.
 */
public interface SpecialistToolProvider {

    List<ToolCallback> getToolsFor(EvidenceSource source);

    default String getServerName(EvidenceSource source) {
        return switch (source) {
            case LOG -> "mcp-log-server";
            case SQL -> "mcp-mysql-server";
            case GIT -> "mcp-git-server";
            case METRICS -> "mcp-metrics-server";
        };
    }
}
