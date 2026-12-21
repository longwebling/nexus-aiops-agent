package com.nexus.aiops.mcp.mysql;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.mysql.security.SqlAstSecurityValidator;
import com.nexus.aiops.mcp.mysql.service.MysqlDiagnosticService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MysqlDiagnosticServiceTest {

    @Test
    void returnsGracefulAvailableTablesWhenRequestedTableDoesNotExist() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.queryForList(contains("information_schema.COLUMNS"), eq("nexus_target_db"), eq("t_async_task")))
                .thenReturn(List.of());
        when(jdbcTemplate.queryForList(contains("information_schema.TABLES"), eq(String.class), eq("nexus_target_db")))
                .thenReturn(List.of("t_order", "t_order_item"));

        MysqlDiagnosticService service = new MysqlDiagnosticService(
                jdbcTemplate, new SqlAstSecurityValidator(), new ObjectMapper());

        McpToolEnvelope<Map<String, Object>> result =
                service.inspectTableSchemaAndIndexes("nexus_target_db", "t_async_task");

        assertTrue(result.success(), "Missing table should return graceful ok envelope instead of throwing");
        assertEquals(false, result.data().get("tableExists"));
        assertEquals(List.of("t_order", "t_order_item"), result.data().get("availableTables"));
        assertTrue(result.summary().contains("不存在"));
        verify(jdbcTemplate, never()).queryForList(contains("SHOW INDEX"));
    }
}
