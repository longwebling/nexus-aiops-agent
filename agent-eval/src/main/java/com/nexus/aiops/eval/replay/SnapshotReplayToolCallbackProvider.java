package com.nexus.aiops.eval.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.mcp.SpecialistToolProvider;
import com.nexus.aiops.core.state.StateModels.EvidenceSource;
import com.nexus.aiops.eval.model.EvalModels.EvalCase;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deterministic offline snapshot replay ToolCallback provider.
 * Implements SpecialistToolProvider without touching agent-core, supporting both:
 * - compressL1 = false (RAW baseline with realistic inflated Spring/Tomcat/JDK framework stacks & noise)
 * - compressL1 = true  (L1 framework stack folding + deduplication matching production MCP servers)
 */
public class SnapshotReplayToolCallbackProvider implements SpecialistToolProvider {

    public static final Set<String> CANONICAL_READ_ONLY_TOOLS = Set.of(
            "query_error_logs",
            "get_logs_by_trace_id",
            "aggregate_exception_stats",
            "query_slow_sql_records",
            "explain_sql_plan",
            "inspect_table_schema_and_indexes",
            "inspect_active_db_sessions",
            "list_recent_commits",
            "get_commit_diff",
            "blame_source_lines",
            "query_endpoint_red_metrics",
            "query_jvm_and_thread_pool_metrics",
            "query_llm_gateway_metrics"
    );

    private static final List<String> FRAMEWORK_STACK_TEMPLATES = List.of(
            "org.springframework.web.servlet.FrameworkServlet.service(FrameworkServlet.java:885)",
            "org.springframework.web.servlet.DispatcherServlet.doDispatch(DispatcherServlet.java:1089)",
            "org.springframework.web.servlet.mvc.method.AbstractHandlerMethodAdapter.handle(AbstractHandlerMethodAdapter.java:87)",
            "org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter.invokeHandlerMethod(RequestMappingHandlerAdapter.java:926)",
            "org.springframework.web.method.support.InvocableHandlerMethod.doInvoke(InvocableHandlerMethod.java:255)",
            "org.springframework.aop.framework.CglibAopProxy$DynamicAdvisedInterceptor.intercept(CglibAopProxy.java:724)",
            "org.springframework.transaction.interceptor.TransactionInterceptor.invoke(TransactionInterceptor.java:119)",
            "org.apache.catalina.core.ApplicationFilterChain.internalDoFilter(ApplicationFilterChain.java:164)",
            "org.apache.catalina.core.StandardWrapperValve.invoke(StandardWrapperValve.java:167)",
            "org.apache.catalina.core.StandardContextValve.invoke(StandardContextValve.java:90)",
            "org.apache.catalina.core.StandardHostValve.invoke(StandardHostValve.java:115)",
            "org.apache.tomcat.util.threads.ThreadPoolExecutor.runWorker(ThreadPoolExecutor.java:1190)",
            "jdk.internal.reflect.DirectMethodHandleAccessor.invoke(DirectMethodHandleAccessor.java:103)",
            "java.lang.reflect.Method.invoke(Method.java:580)"
    );

    private record ToolSpec(EvidenceSource source, String name, String description, String inputSchema) {
    }

    private static final List<ToolSpec> TOOL_SPECS = List.of(
            new ToolSpec(EvidenceSource.LOG, "query_error_logs",
                    "Query ERROR/WARN application logs for a service within the incident time window.",
                    "{\"type\":\"object\",\"properties\":{\"service\":{\"type\":\"string\"},\"keyword\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\"}}}"),
            new ToolSpec(EvidenceSource.LOG, "get_logs_by_trace_id",
                    "Fetch full distributed log timeline for a specific traceId.",
                    "{\"type\":\"object\",\"properties\":{\"traceId\":{\"type\":\"string\"}}}"),
            new ToolSpec(EvidenceSource.LOG, "aggregate_exception_stats",
                    "Aggregate top exception classes, frequencies, and first-seen timestamps.",
                    "{\"type\":\"object\",\"properties\":{\"service\":{\"type\":\"string\"},\"windowMinutes\":{\"type\":\"integer\"}}}"),

            new ToolSpec(EvidenceSource.SQL, "query_slow_sql_records",
                    "Query MySQL slow_log records grouped by normalized SQL template.",
                    "{\"type\":\"object\",\"properties\":{\"service\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\"}}}"),
            new ToolSpec(EvidenceSource.SQL, "explain_sql_plan",
                    "Run read-only EXPLAIN on a candidate slow SELECT statement.",
                    "{\"type\":\"object\",\"properties\":{\"sql\":{\"type\":\"string\"}}}"),
            new ToolSpec(EvidenceSource.SQL, "inspect_table_schema_and_indexes",
                    "Inspect table columns, row estimates, and secondary indexes.",
                    "{\"type\":\"object\",\"properties\":{\"tableName\":{\"type\":\"string\"}}}"),
            new ToolSpec(EvidenceSource.SQL, "inspect_active_db_sessions",
                    "Inspect active MySQL sessions, long-running queries, and lock waits.",
                    "{\"type\":\"object\",\"properties\":{\"database\":{\"type\":\"string\"}}}"),

            new ToolSpec(EvidenceSource.GIT, "list_recent_commits",
                    "List recent Git commits with author, timestamp, message, and changed files.",
                    "{\"type\":\"object\",\"properties\":{\"limit\":{\"type\":\"integer\"},\"path\":{\"type\":\"string\"}}}"),
            new ToolSpec(EvidenceSource.GIT, "get_commit_diff",
                    "Inspect unified diff for a given commitId.",
                    "{\"type\":\"object\",\"properties\":{\"commitId\":{\"type\":\"string\"}}}"),
            new ToolSpec(EvidenceSource.GIT, "blame_source_lines",
                    "Run git blame on a source file around an exception line number.",
                    "{\"type\":\"object\",\"properties\":{\"filePath\":{\"type\":\"string\"},\"startLine\":{\"type\":\"integer\"},\"endLine\":{\"type\":\"integer\"}}}"),

            new ToolSpec(EvidenceSource.METRICS, "query_endpoint_red_metrics",
                    "Query Prometheus RED metrics (QPS, 5xx error rate, P95/P99 latency) for service endpoints.",
                    "{\"type\":\"object\",\"properties\":{\"service\":{\"type\":\"string\"},\"endpoint\":{\"type\":\"string\"}}}"),
            new ToolSpec(EvidenceSource.METRICS, "query_jvm_and_thread_pool_metrics",
                    "Query JVM heap, GC pause, HikariCP pool, and business thread pool saturation metrics.",
                    "{\"type\":\"object\",\"properties\":{\"service\":{\"type\":\"string\"}}}"),
            new ToolSpec(EvidenceSource.METRICS, "query_llm_gateway_metrics",
                    "Query upstream aegis-llm-gateway QPS, 429 rate-limit ratio, 504 timeout ratio, circuit breaker, and fallback status.",
                    "{\"type\":\"object\",\"properties\":{\"service\":{\"type\":\"string\"}}}")
    );

    private final EvalCase evalCase;
    private final boolean compressL1;
    private final ObjectMapper objectMapper;
    private final Set<String> calledTools = ConcurrentHashMap.newKeySet();
    private final AtomicInteger totalToolCalls = new AtomicInteger(0);
    private final Map<EvidenceSource, List<ToolCallback>> toolsBySource;
    private final List<ToolCallback> allTools;

    public SnapshotReplayToolCallbackProvider(EvalCase evalCase, boolean compressL1, ObjectMapper objectMapper) {
        this.evalCase = Objects.requireNonNull(evalCase, "evalCase must not be null");
        this.compressL1 = compressL1;
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");

        Map<EvidenceSource, List<ToolCallback>> grouped = new EnumMap<>(EvidenceSource.class);
        for (EvidenceSource src : EvidenceSource.values()) {
            grouped.put(src, new ArrayList<>());
        }
        List<ToolCallback> flat = new ArrayList<>();
        for (ToolSpec spec : TOOL_SPECS) {
            ToolCallback cb = new ReplayToolCallback(spec);
            grouped.get(spec.source()).add(cb);
            flat.add(cb);
        }
        grouped.replaceAll((k, v) -> List.copyOf(v));
        this.toolsBySource = Map.copyOf(grouped);
        this.allTools = List.copyOf(flat);
    }

    @Override
    public List<ToolCallback> getToolsFor(EvidenceSource source) {
        return toolsBySource.getOrDefault(source, List.of());
    }

    public List<ToolCallback> getAllTools() {
        return allTools;
    }

    public Set<String> getCalledTools() {
        return Set.copyOf(calledTools);
    }

    public int getTotalToolCalls() {
        return totalToolCalls.get();
    }

    public boolean isCompressL1() {
        return compressL1;
    }

    /**
     * Deterministically renders the snapshot response for the given tool.
     * Public for direct unit testing of L1 compression ratios.
     */
    public String renderToolResponse(String toolName, String rawInputJson) {
        Map<String, Object> fixtures = evalCase.mcpFixtures() == null ? Map.of() : evalCase.mcpFixtures();
        Object fixture = fixtures.get(toolName);
        if (fixture == null) {
            return serializeQuietly(Map.of(
                    "success", true,
                    "toolName", toolName,
                    "status", "NO_ANOMALY",
                    "summary", "No anomaly records found in snapshot for " + toolName,
                    "data", Map.of()
            ));
        }

        if (compressL1) {
            return renderCompressedFixture(toolName, fixture);
        }
        return renderRawUncompressedFixture(toolName, fixture);
    }

    private String renderCompressedFixture(String toolName, Object fixture) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("success", true);
        envelope.put("toolName", toolName);
        envelope.put("compression", Map.of(
                "l1Folded", true,
                "omittedFrameworkFrames", Math.max(0, evalCase.noisePaddingFrames())
        ));
        envelope.put("data", fixture);
        if (isLogTool(toolName) && evalCase.noisePaddingFrames() > 0) {
            envelope.put("foldedStackNote", "... [" + evalCase.noisePaddingFrames()
                    + " framework frames omitted by mcp-log-server L1 stack folder]");
        }
        return serializeQuietly(envelope);
    }

    private String renderRawUncompressedFixture(String toolName, Object fixture) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("success", true);
        envelope.put("toolName", toolName);
        envelope.put("compression", Map.of("l1Folded", false));
        envelope.put("data", fixture);

        int paddingFrames = Math.max(0, evalCase.noisePaddingFrames());
        if (isLogTool(toolName) && paddingFrames > 0) {
            envelope.put("rawStackTraceDump", buildVerboseFrameworkStack(paddingFrames, evalCase.caseId()));
            envelope.put("rawNoiseWarnLines", buildBenignNoiseLogs(Math.min(45, Math.max(8, paddingFrames / 4)), evalCase.caseId()));
        } else if (paddingFrames >= 100) {
            // Simulate raw uncompressed diagnostic dump overhead (e.g., verbose SQL headers / raw git stat / raw metric labels)
            envelope.put("rawVerboseMetadataDump", buildVerboseRawMetadata(toolName, paddingFrames / 3));
        }
        return serializeQuietly(envelope);
    }

    private static boolean isLogTool(String toolName) {
        return "query_error_logs".equals(toolName)
                || "get_logs_by_trace_id".equals(toolName)
                || "aggregate_exception_stats".equals(toolName);
    }

    private static String buildVerboseFrameworkStack(int frameCount, String caseId) {
        StringBuilder sb = new StringBuilder(frameCount * 96);
        sb.append("Raw uncompressed JVM stacktrace dump [case=").append(caseId).append("]:\n");
        for (int i = 0; i < frameCount; i++) {
            String frame = FRAMEWORK_STACK_TEMPLATES.get(i % FRAMEWORK_STACK_TEMPLATES.size());
            sb.append("\tat ").append(frame)
                    .append(" [spring-boot-3.4.5.jar!/:frame-").append(i).append("]\n");
        }
        return sb.toString();
    }

    private static List<String> buildBenignNoiseLogs(int count, String caseId) {
        List<String> lines = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            lines.add(String.format(
                    "2026-12-19T14:%02d:%02d.%03dZ WARN [http-nio-8082-exec-%d] o.s.b.a.m.e.PrometheusScrapeEndpoint - "
                            + "[case=%s] benign background healthcheck/cache-refresh heartbeat retry #%d completed in %dms",
                    i % 60, (i * 7) % 60, (i * 37) % 1000, (i % 16) + 1, caseId, i + 1, 12 + (i % 25)
            ));
        }
        return lines;
    }

    private static List<String> buildVerboseRawMetadata(String toolName, int linesCount) {
        List<String> meta = new ArrayList<>(linesCount);
        for (int i = 0; i < linesCount; i++) {
            meta.add("raw_uncompressed_sample[" + toolName + "]#entry=" + i
                    + " host=target-demo-pod-" + (i % 3) + " instance=10.244.0." + (10 + (i % 8))
                    + " scrape_interval=15s extra_debug_label=unfiltered_verbose_payload_padding_" + i);
        }
        return meta;
    }

    private String serializeQuietly(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "{\"success\":false,\"errorMessage\":\"Serialization error: " + e.getMessage() + "\"}";
        }
    }

    private final class ReplayToolCallback implements ToolCallback {

        private final ToolDefinition toolDefinition;
        private final ToolMetadata toolMetadata;

        private ReplayToolCallback(ToolSpec spec) {
            this.toolDefinition = ToolDefinition.builder()
                    .name(spec.name())
                    .description(spec.description())
                    .inputSchema(spec.inputSchema())
                    .build();
            this.toolMetadata = ToolMetadata.builder().build();
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return toolDefinition;
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return toolMetadata;
        }

        @Override
        public String call(String toolInput) {
            calledTools.add(toolDefinition.name());
            totalToolCalls.incrementAndGet();
            return renderToolResponse(toolDefinition.name(), toolInput);
        }
    }
}
