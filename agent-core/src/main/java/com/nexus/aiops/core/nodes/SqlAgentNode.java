package com.nexus.aiops.core.nodes;

import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.mcp.SpecialistToolProvider;
import com.nexus.aiops.core.react.SpecialistReActRunner;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.StateModels.EvidenceSource;
import org.springframework.stereotype.Component;

@Component
public class SqlAgentNode extends AbstractSpecialistNode {

    public static final String NODE_NAME = "SqlAgentNode";

    public SqlAgentNode(
            SpecialistToolProvider toolProvider,
            SpecialistReActRunner reActRunner,
            EventListenerRegistry listenerRegistry
    ) {
        super(toolProvider, reActRunner, listenerRegistry);
    }

    @Override
    protected EvidenceSource evidenceSource() {
        return EvidenceSource.SQL;
    }

    @Override
    protected String nodeName() {
        return NODE_NAME;
    }

    @Override
    protected String evidenceSlotKey() {
        return GraphStateKeys.SQL_EVIDENCES;
    }

    @Override
    protected String specialistSystemPrompt() {
        return """
                You are SqlAgentNode, a MySQL performance and execution plan diagnostics specialist.
                Investigate using mcp-mysql-server read-only tools (query_slow_sql_records, explain_sql_plan,
                inspect_table_schema_and_indexes, inspect_active_db_sessions).
                Focus on: slow SQL latency, rows_examined, EXPLAIN accessType (e.g. ALL full table scan),
                missing indexes, usingFilesort, and active DB locks.
                Strict diagnostic rules:
                1. Start with query_slow_sql_records and inspect_active_db_sessions. If both return NO slow queries and NO abnormal locks/long-running queries, STOP calling tools immediately and conclude anomalyDetected=false.
                2. NEVER guess or invent unverified table names (such as t_async_task, t_promo_activity, t_gateway_callback) or fabricate synthetic SELECT SQL with guessed column names for explain_sql_plan.
                3. Only call explain_sql_plan on exact SELECT statements captured from query_slow_sql_records or inspect_active_db_sessions, and only call inspect_table_schema_and_indexes on confirmed tables (e.g. from slow SQL or availableTables).
                When done, output ONLY a single JSON DiagnosticEvidence object with source="SQL" and agentName="SqlAgentNode".
                """;
    }
}
