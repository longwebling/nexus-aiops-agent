package com.nexus.aiops.core;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Live end-to-end verification test connecting via official MCP HTTP/SSE client
 * to all 5 running MCP servers (8091-8095) and verifying dynamic discovery of all 17 tools.
 * Run explicitly with: mvn test -pl agent-core -Dtest=McpClusterLiveDiscoveryIT -Dmcp.live.test=true
 */
@EnabledIfSystemProperty(named = "mcp.live.test", matches = "true")
class McpClusterLiveDiscoveryIT {

    @Test
    void discoversAll17ToolsAcrossFiveRunningMcpServers() {
        Map<String, List<String>> expectedByServer = new LinkedHashMap<>();
        expectedByServer.put("http://localhost:8091", List.of(
                "query_error_logs", "get_logs_by_trace_id", "aggregate_exception_stats"));
        expectedByServer.put("http://localhost:8092", List.of(
                "query_slow_sql_records", "explain_sql_plan", "inspect_table_schema_and_indexes", "inspect_active_db_sessions"));
        expectedByServer.put("http://localhost:8093", List.of(
                "list_recent_commits", "get_commit_diff", "blame_source_lines"));
        expectedByServer.put("http://localhost:8094", List.of(
                "query_endpoint_red_metrics", "query_jvm_and_thread_pool_metrics", "query_llm_gateway_metrics"));
        expectedByServer.put("http://localhost:8095", List.of(
                "rollback_runtime_config", "apply_endpoint_rate_limit", "reset_business_thread_pool", "switch_gateway_degrade_policy"));

        Set<String> allDiscovered = new LinkedHashSet<>();

        for (Map.Entry<String, List<String>> entry : expectedByServer.entrySet()) {
            String baseUrl = entry.getKey();
            HttpClientSseClientTransport transport = HttpClientSseClientTransport.builder(baseUrl).build();
            try (McpSyncClient client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(10)).build()) {
                client.initialize();
                McpSchema.ListToolsResult listResult = client.listTools();
                Set<String> discovered = new LinkedHashSet<>();
                listResult.tools().forEach(t -> discovered.add(t.name()));
                allDiscovered.addAll(discovered);

                for (String expectedTool : entry.getValue()) {
                    assertTrue(discovered.contains(expectedTool),
                            "Server " + baseUrl + " missing expected tool: " + expectedTool + " (found: " + discovered + ")");
                }
            }
        }

        assertEquals(17, allDiscovered.size(), "Expected exactly 17 unique MCP tools across 5 servers");
    }
}
