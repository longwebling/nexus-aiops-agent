package com.nexus.aiops.mcp.mysql;

import com.nexus.aiops.mcp.mysql.security.SqlAstSecurityValidator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SqlAstSecurityValidatorTest {

    private final SqlAstSecurityValidator validator = new SqlAstSecurityValidator();

    @Test
    void allowsLegitimateSelectQueries() {
        String sql = "SELECT id, order_no, buyer_phone FROM t_order WHERE buyer_phone LIKE '%952%' ORDER BY created_at DESC LIMIT 20;";
        String validated = validator.validateReadOnlySelect(sql);
        assertFalse(validated.endsWith(";"));
        assertEquals("t_order", validator.validateIdentifier("t_order", "tableName"));
    }

    @Test
    void blocksAllDangerousOrNonSelectStatements() {
        assertThrows(SecurityException.class, () -> validator.validateReadOnlySelect("DELETE FROM t_order WHERE id = 1"));
        assertThrows(SecurityException.class, () -> validator.validateReadOnlySelect("DROP TABLE t_order"));
        assertThrows(SecurityException.class, () -> validator.validateReadOnlySelect("UPDATE t_order SET order_status='CANCELLED'"));
        assertThrows(SecurityException.class, () -> validator.validateReadOnlySelect("SELECT * FROM t_order; DROP TABLE t_order"));
        assertThrows(SecurityException.class, () -> validator.validateReadOnlySelect("SELECT SLEEP(10) FROM t_order"));
        assertThrows(SecurityException.class, () -> validator.validateReadOnlySelect("SELECT * FROM t_order INTO OUTFILE '/tmp/dump.txt'"));
        assertThrows(SecurityException.class, () -> validator.validateReadOnlySelect("SELECT * FROM t_order FOR UPDATE"));
        assertThrows(SecurityException.class, () -> validator.validateIdentifier("t_order; DROP TABLE t_order", "tableName"));
    }
}
