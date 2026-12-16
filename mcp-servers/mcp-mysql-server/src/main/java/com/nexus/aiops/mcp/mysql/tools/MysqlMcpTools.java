package com.nexus.aiops.mcp.mysql.tools;

import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.mysql.service.MysqlDiagnosticService;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class MysqlMcpTools {

    private final MysqlDiagnosticService mysqlDiagnosticService;

    public MysqlMcpTools(MysqlDiagnosticService mysqlDiagnosticService) {
        this.mysqlDiagnosticService = mysqlDiagnosticService;
    }

    @Tool(name = "query_slow_sql_records",
          description = "[READ_ONLY] Query recent slow SQL queries from mysql.slow_log, normalized by SQL template with avg/max latency and rows examined.")
    public McpToolEnvelope<Map<String, Object>> querySlowSqlRecords(
            @ToolParam(required = false, description = "Target database name (default: nexus_target_db)") String database,
            @ToolParam(required = false, description = "Lookback window in minutes (default: 15)") Integer windowMinutes,
            @ToolParam(required = false, description = "Minimum query duration in milliseconds (default: 100)") Integer minQueryTimeMs,
            @ToolParam(required = false, description = "Maximum slow SQL templates to return (default: 10)") Integer limit
    ) {
        return mysqlDiagnosticService.querySlowSqlRecords(database, windowMinutes, minQueryTimeMs, limit);
    }

    @Tool(name = "explain_sql_plan",
          description = "[READ_ONLY] Safely run EXPLAIN FORMAT=JSON on a single SELECT statement (AST-validated read-only) to inspect access_type, index usage, and filesort.")
    public McpToolEnvelope<Map<String, Object>> explainSqlPlan(
            @ToolParam(required = false, description = "Target database name (default: nexus_target_db)") String database,
            @ToolParam(description = "Single SELECT SQL statement to explain") String selectSql
    ) {
        return mysqlDiagnosticService.explainSqlPlan(database, selectSql);
    }

    @Tool(name = "inspect_table_schema_and_indexes",
          description = "[READ_ONLY] Inspect table columns, index definitions (SHOW INDEX), and estimated row count.")
    public McpToolEnvelope<Map<String, Object>> inspectTableSchemaAndIndexes(
            @ToolParam(required = false, description = "Target database name (default: nexus_target_db)") String database,
            @ToolParam(description = "Table name to inspect, e.g. t_order") String tableName
    ) {
        return mysqlDiagnosticService.inspectTableSchemaAndIndexes(database, tableName);
    }

    @Tool(name = "inspect_active_db_sessions",
          description = "[READ_ONLY] Inspect active running MySQL connections and long-running queries from PROCESSLIST.")
    public McpToolEnvelope<Map<String, Object>> inspectActiveDbSessions(
            @ToolParam(required = false, description = "Minimum execution time in seconds for long-running filter (default: 1)") Integer minTimeSec
    ) {
        return mysqlDiagnosticService.inspectActiveDbSessions(minTimeSec);
    }

    @Configuration
    static class MysqlToolRegistrationConfig {
        @Bean
        ToolCallbackProvider mysqlToolCallbackProvider(MysqlMcpTools tools) {
            return MethodToolCallbackProvider.builder().toolObjects(tools).build();
        }
    }
}
