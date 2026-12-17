package com.nexus.aiops.core.mcp;

import com.nexus.aiops.core.state.StateModels.EvidenceSource;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Per-specialist isolated HTTP/SSE MCP client registry (8091-8094).
 * Strictly excludes mcp-ops-server (8095) so diagnostic agents can never invoke write tools.
 * Supports lazy connection & automatic reconnection if an MCP server restarts.
 */
@Component
@EnableConfigurationProperties(NexusMcpProperties.class)
public class McpClientRegistry implements SpecialistToolProvider {

    private static final Logger log = LoggerFactory.getLogger(McpClientRegistry.class);

    private final NexusMcpProperties properties;
    private final Map<EvidenceSource, McpSyncClient> clients = new EnumMap<>(EvidenceSource.class);

    public McpClientRegistry(NexusMcpProperties properties) {
        this.properties = properties;
    }

    @Override
    public List<ToolCallback> getToolsFor(EvidenceSource source) {
        try {
            McpSyncClient client = getOrConnect(source);
            return SyncMcpToolCallbackProvider.syncToolCallbacks(List.of(client));
        } catch (Exception firstEx) {
            log.warn("MCP tool discovery failed for {}, reconnecting once: {}", source, firstEx.getMessage());
            evict(source);
            try {
                McpSyncClient reconnected = getOrConnect(source);
                return SyncMcpToolCallbackProvider.syncToolCallbacks(List.of(reconnected));
            } catch (Exception retryEx) {
                log.error("MCP server {} unreachable after reconnect: {}", getServerName(source), retryEx.getMessage());
                return List.of();
            }
        }
    }

    private synchronized McpSyncClient getOrConnect(EvidenceSource source) {
        McpSyncClient existing = clients.get(source);
        if (existing != null) {
            return existing;
        }
        String baseUrl = resolveUrl(source);
        log.info("Connecting isolated MCP HTTP/SSE client for {} -> {}", source, baseUrl);
        HttpClientSseClientTransport transport = HttpClientSseClientTransport.builder(baseUrl).build();
        McpSyncClient client = McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(Math.max(5, properties.getRequestTimeoutSeconds())))
                .build();
        client.initialize();
        clients.put(source, client);
        return client;
    }

    private synchronized void evict(EvidenceSource source) {
        McpSyncClient old = clients.remove(source);
        if (old != null) {
            try {
                old.close();
            } catch (Exception ignored) {
            }
        }
    }

    private String resolveUrl(EvidenceSource source) {
        return switch (source) {
            case LOG -> properties.getLogUrl();
            case SQL -> properties.getMysqlUrl();
            case GIT -> properties.getGitUrl();
            case METRICS -> properties.getMetricsUrl();
        };
    }

    @PreDestroy
    public synchronized void closeAll() {
        clients.values().forEach(client -> {
            try {
                client.close();
            } catch (Exception ignored) {
            }
        });
        clients.clear();
    }
}
