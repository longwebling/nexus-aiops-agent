package com.nexus.aiops.mcp.mysql.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.common.RiskLevel;
import com.nexus.aiops.mcp.mysql.security.SqlAstSecurityValidator;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class MysqlDiagnosticService {

    private static final String SERVER_NAME = "mcp-mysql-server";
    private static final Set<String> ALLOWED_DATABASES = Set.of("nexus_target_db", "nexus_aiops_db");

    private final JdbcTemplate jdbcTemplate;
    private final SqlAstSecurityValidator validator;
    private final ObjectMapper objectMapper;

    public MysqlDiagnosticService(
            JdbcTemplate jdbcTemplate,
            SqlAstSecurityValidator validator,
            ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.validator = validator;
        this.objectMapper = objectMapper;
    }

    public McpToolEnvelope<Map<String, Object>> querySlowSqlRecords(
            String database, Integer windowMinutes, Integer minQueryTimeMs, Integer limit
    ) {
        String db = resolveDatabase(database);
        int win = Math.max(1, Math.min(windowMinutes == null ? 15 : windowMinutes, 1440));
        int minMs = Math.max(0, minQueryTimeMs == null ? 100 : minQueryTimeMs);
        int topN = Math.max(1, Math.min(limit == null ? 10 : limit, 30));

        String sql = """
                SELECT start_time, db,
                       TIME_TO_SEC(query_time) * 1000 + MICROSECOND(query_time) / 1000.0 AS query_time_ms,
                       rows_sent, rows_examined, sql_text
                FROM mysql.slow_log
                WHERE start_time >= DATE_SUB(NOW(), INTERVAL ? MINUTE)
                  AND (db = ? OR db = '')
                  AND (TIME_TO_SEC(query_time) * 1000 + MICROSECOND(query_time) / 1000.0) >= ?
                ORDER BY start_time DESC
                LIMIT 300
                """;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, win, db, minMs);

        Map<String, SlowSqlBucket> grouped = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            String rawSql = extractSqlText(row.get("sql_text"));
            if (rawSql.isBlank() || rawSql.toUpperCase(Locale.ROOT).startsWith("SET ")) {
                continue;
            }
            String template = normalizeSqlTemplate(rawSql);
            double queryMs = ((Number) row.get("query_time_ms")).doubleValue();
            long rowsExamined = ((Number) row.get("rows_examined")).longValue();
            long rowsSent = ((Number) row.get("rows_sent")).longValue();
            String startTime = String.valueOf(row.get("start_time"));

            SlowSqlBucket bucket = grouped.computeIfAbsent(template, k -> new SlowSqlBucket(template, rawSql, startTime));
            bucket.record(queryMs, rowsExamined, rowsSent, startTime);
        }

        List<Map<String, Object>> groups = grouped.values().stream()
                .sorted(Comparator.comparingDouble((SlowSqlBucket b) -> b.maxQueryMs).reversed())
                .limit(topN)
                .map(SlowSqlBucket::toMap)
                .toList();

        Map<String, Object> data = Map.of(
                "database", db,
                "windowMinutes", win,
                "totalSlowRecords", rows.size(),
                "slowSqlGroups", groups
        );
        String summary = groups.isEmpty()
                ? String.format("最近 %d 分钟内 %s 库未捕获超过 %dms 的慢查询", win, db, minMs)
                : String.format("最近 %d 分钟在 %s 库捕获 %d 条慢查询，归一化为 %d 个 SQL 模板（最慢 %.1fms）",
                win, db, rows.size(), groups.size(), ((Number) groups.get(0).get("maxQueryTimeMs")).doubleValue());
        return McpToolEnvelope.ok(SERVER_NAME, "query_slow_sql_records", RiskLevel.READ_ONLY, summary, data);
    }

    public McpToolEnvelope<Map<String, Object>> explainSqlPlan(String database, String selectSql) {
        String db = resolveDatabase(database);
        String safeSelect;
        try {
            safeSelect = validator.validateReadOnlySelect(selectSql);
        } catch (RuntimeException ex) {
            return McpToolEnvelope.fail(SERVER_NAME, "explain_sql_plan", RiskLevel.READ_ONLY, ex.getMessage());
        }

        try {
            String explainJson = jdbcTemplate.queryForObject("EXPLAIN FORMAT=JSON " + safeSelect, String.class);
            JsonNode root = objectMapper.readTree(explainJson);
            JsonNode queryBlock = root.path("query_block");
            boolean usingFilesort = queryBlock.has("ordering_operation")
                    && queryBlock.path("ordering_operation").path("using_filesort").asBoolean(false);
            boolean usingTemporary = queryBlock.has("ordering_operation")
                    && queryBlock.path("ordering_operation").path("using_temporary_table").asBoolean(false);

            JsonNode tableNode = findFirstTableNode(queryBlock);
            String tableName = tableNode != null ? tableNode.path("table_name").asText("unknown") : "unknown";
            String accessType = tableNode != null ? tableNode.path("access_type").asText("unknown") : "unknown";
            String usedKey = tableNode != null ? tableNode.path("key").asText(null) : null;
            String keyLen = tableNode != null ? tableNode.path("key_length").asText(null) : null;
            long rowsExamined = tableNode != null ? tableNode.path("rows_examined_per_scan").asLong(0) : 0;
            List<String> possibleKeys = new ArrayList<>();
            if (tableNode != null && tableNode.has("possible_keys")) {
                tableNode.path("possible_keys").forEach(n -> possibleKeys.add(n.asText()));
            }

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("database", db);
            data.put("tableName", tableName);
            data.put("accessType", accessType);
            data.put("possibleKeys", possibleKeys);
            data.put("usedKey", usedKey);
            data.put("keyLen", keyLen);
            data.put("rowsExaminedEstimate", rowsExamined);
            data.put("usingFilesort", usingFilesort);
            data.put("usingTemporary", usingTemporary);
            data.put("rawExplainJson", explainJson);

            String summary = String.format("EXPLAIN %s: access_type=%s, usedKey=%s, rows≈%d, filesort=%s",
                    tableName, accessType, usedKey == null ? "NONE" : usedKey, rowsExamined, usingFilesort);
            return McpToolEnvelope.ok(SERVER_NAME, "explain_sql_plan", RiskLevel.READ_ONLY, summary, data);
        } catch (Exception ex) {
            return McpToolEnvelope.fail(SERVER_NAME, "explain_sql_plan", RiskLevel.READ_ONLY,
                    "Failed to execute EXPLAIN: " + ex.getMessage());
        }
    }

    public McpToolEnvelope<Map<String, Object>> inspectTableSchemaAndIndexes(String database, String tableName) {
        String db;
        String safeTable;
        try {
            db = resolveDatabase(database);
            safeTable = validator.validateIdentifier(tableName, "tableName");
        } catch (RuntimeException ex) {
            return McpToolEnvelope.fail(SERVER_NAME, "inspect_table_schema_and_indexes", RiskLevel.READ_ONLY, ex.getMessage());
        }

        try {
            List<Map<String, Object>> columns = jdbcTemplate.queryForList(
                    """
                    SELECT COLUMN_NAME AS columnName, COLUMN_TYPE AS columnType, IS_NULLABLE AS isNullable,
                           COLUMN_KEY AS columnKey, COLUMN_COMMENT AS comment
                    FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?
                    ORDER BY ORDINAL_POSITION ASC
                    """, db, safeTable);

            if (columns.isEmpty()) {
                List<String> availableTables = jdbcTemplate.queryForList(
                        "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? ORDER BY TABLE_NAME ASC",
                        String.class, db);
                Map<String, Object> notFoundData = new LinkedHashMap<>();
                notFoundData.put("database", db);
                notFoundData.put("tableName", safeTable);
                notFoundData.put("tableExists", false);
                notFoundData.put("availableTables", availableTables);
                notFoundData.put("columns", List.of());
                notFoundData.put("indexes", List.of());
                String summary = String.format("表 %s.%s 不存在；当前库可用表: %s", db, safeTable, availableTables);
                return McpToolEnvelope.ok(SERVER_NAME, "inspect_table_schema_and_indexes", RiskLevel.READ_ONLY, summary, notFoundData);
            }

            List<Long> rowCounts = jdbcTemplate.queryForList(
                    "SELECT IFNULL(TABLE_ROWS, 0) FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?",
                    Long.class, db, safeTable);
            long estRows = rowCounts.isEmpty() || rowCounts.get(0) == null ? 0L : rowCounts.get(0);

            List<Map<String, Object>> rawIndexes = jdbcTemplate.queryForList(
                    "SHOW INDEX FROM `" + db + "`.`" + safeTable + "`");
            Map<String, Map<String, Object>> indexMap = new LinkedHashMap<>();
            for (Map<String, Object> idx : rawIndexes) {
                String keyName = String.valueOf(idx.get("Key_name"));
                Map<String, Object> entry = indexMap.computeIfAbsent(keyName, k -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("indexName", keyName);
                    m.put("columnNames", new ArrayList<String>());
                    m.put("nonUnique", idx.get("Non_unique"));
                    m.put("cardinality", idx.get("Cardinality"));
                    return m;
                });
                @SuppressWarnings("unchecked")
                List<String> cols = (List<String>) entry.get("columnNames");
                cols.add(String.valueOf(idx.get("Column_name")));
            }

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("database", db);
            data.put("tableName", safeTable);
            data.put("tableExists", true);
            data.put("estimatedRows", estRows);
            data.put("columns", columns);
            data.put("indexes", new ArrayList<>(indexMap.values()));
            String summary = String.format("表 %s.%s 约 %d 行，含 %d 列、%d 个索引",
                    db, safeTable, estRows, columns.size(), indexMap.size());
            return McpToolEnvelope.ok(SERVER_NAME, "inspect_table_schema_and_indexes", RiskLevel.READ_ONLY, summary, data);
        } catch (Exception ex) {
            return McpToolEnvelope.fail(SERVER_NAME, "inspect_table_schema_and_indexes", RiskLevel.READ_ONLY,
                    "Failed to inspect table schema: " + ex.getMessage());
        }
    }

    public McpToolEnvelope<Map<String, Object>> inspectActiveDbSessions(Integer minTimeSec) {
        int threshold = Math.max(0, minTimeSec == null ? 1 : minTimeSec);
        List<Map<String, Object>> all = jdbcTemplate.queryForList(
                "SELECT ID AS id, USER AS user, DB AS db, COMMAND AS command, TIME AS timeSec, STATE AS state, INFO AS info "
                        + "FROM information_schema.PROCESSLIST");
        List<Map<String, Object>> active = all.stream()
                .filter(r -> !"Sleep".equalsIgnoreCase(String.valueOf(r.get("command"))))
                .toList();
        List<Map<String, Object>> longRunning = active.stream()
                .filter(r -> r.get("timeSec") instanceof Number n && n.intValue() >= threshold)
                .toList();

        Map<String, Object> data = Map.of(
                "totalConnections", all.size(),
                "activeRunningCount", active.size(),
                "longRunningQueries", longRunning
        );
        String summary = String.format("当前总连接 %d，活跃执行 %d，超过 %ds 长查询 %d 条",
                all.size(), active.size(), threshold, longRunning.size());
        return McpToolEnvelope.ok(SERVER_NAME, "inspect_active_db_sessions", RiskLevel.READ_ONLY, summary, data);
    }

    private String resolveDatabase(String database) {
        if (database == null || database.isBlank()) {
            return "nexus_target_db";
        }
        String safe = validator.validateIdentifier(database, "database");
        if (!ALLOWED_DATABASES.contains(safe)) {
            throw new SecurityException("Database not in allowlist: " + safe);
        }
        return safe;
    }

    private static String extractSqlText(Object val) {
        if (val == null) {
            return "";
        }
        if (val instanceof byte[] bytes) {
            return new String(bytes, StandardCharsets.UTF_8).trim();
        }
        return String.valueOf(val).trim();
    }

    private static String normalizeSqlTemplate(String sql) {
        return sql.replaceAll("\\s+", " ")
                .replaceAll("'[^']*'", "?")
                .replaceAll("\\b\\d+\\b", "?");
    }

    private static JsonNode findFirstTableNode(JsonNode node) {
        if (node == null || node.isMissingNode()) {
            return null;
        }
        if (node.has("table")) {
            return node.path("table");
        }
        Iterator<JsonNode> elements = node.elements();
        while (elements.hasNext()) {
            JsonNode found = findFirstTableNode(elements.next());
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static final class SlowSqlBucket {
        final String sqlTemplate;
        final String sampleSql;
        int execCount;
        double sumQueryMs;
        double maxQueryMs;
        long sumRowsExamined;
        long sumRowsSent;
        String firstSeen;
        String lastSeen;

        SlowSqlBucket(String sqlTemplate, String sampleSql, String seen) {
            this.sqlTemplate = sqlTemplate;
            this.sampleSql = sampleSql;
            this.firstSeen = seen;
            this.lastSeen = seen;
        }

        void record(double queryMs, long rowsExamined, long rowsSent, String seen) {
            execCount++;
            sumQueryMs += queryMs;
            if (queryMs > maxQueryMs) {
                maxQueryMs = queryMs;
            }
            sumRowsExamined += rowsExamined;
            sumRowsSent += rowsSent;
            if (seen.compareTo(firstSeen) < 0) {
                firstSeen = seen;
            }
            if (seen.compareTo(lastSeen) > 0) {
                lastSeen = seen;
            }
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sqlTemplate", sqlTemplate);
            m.put("sampleSql", sampleSql);
            m.put("execCount", execCount);
            m.put("avgQueryTimeMs", Math.round((sumQueryMs / execCount) * 10.0) / 10.0);
            m.put("maxQueryTimeMs", Math.round(maxQueryMs * 10.0) / 10.0);
            m.put("avgRowsExamined", sumRowsExamined / execCount);
            m.put("avgRowsSent", sumRowsSent / execCount);
            m.put("firstSeen", firstSeen);
            m.put("lastSeen", lastSeen);
            return m;
        }
    }
}
