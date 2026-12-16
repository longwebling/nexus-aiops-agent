package com.nexus.aiops.mcp.log;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.log.service.LogQueryService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LogQueryServiceTest {

    @TempDir
    Path tempDir;

    @Test
    @SuppressWarnings("unchecked")
    void queriesDeduplicatesFoldsAndAggregatesJsonlLogs() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Instant now = Instant.now();
        String stack = """
                java.lang.NullPointerException: coupon is null
                \tat com.nexus.aiops.target.service.PromoPriceCalculator.calculateVipV2(PromoPriceCalculator.java:48)
                \tat org.springframework.web.servlet.DispatcherServlet.doDispatch(DispatcherServlet.java:1089)
                \tat org.apache.catalina.core.ApplicationFilterChain.doFilter(ApplicationFilterChain.java:140)
                """;

        List<String> lines = List.of(
                mapper.writeValueAsString(Map.of("timestamp", now.minusSeconds(30).toString(), "level", "INFO",
                        "service", "target-demo-service", "traceId", "tr-101", "endpoint", "/api/orders/checkout",
                        "logger", "OrderController", "message", "Checkout started")),
                mapper.writeValueAsString(Map.of("timestamp", now.minusSeconds(29).toString(), "level", "ERROR",
                        "service", "target-demo-service", "traceId", "tr-101", "endpoint", "/api/orders/checkout",
                        "logger", "OrderController", "message", "Checkout failed",
                        "exceptionClass", "java.lang.NullPointerException", "stackTrace", stack)),
                mapper.writeValueAsString(Map.of("timestamp", now.minusSeconds(10).toString(), "level", "ERROR",
                        "service", "target-demo-service", "traceId", "tr-102", "endpoint", "/api/orders/checkout",
                        "logger", "OrderController", "message", "Checkout failed again",
                        "exceptionClass", "java.lang.NullPointerException", "stackTrace", stack))
        );
        Files.write(tempDir.resolve("target-demo-service.jsonl"), lines);

        LogQueryService service = new LogQueryService(tempDir.toString(), mapper);

        McpToolEnvelope<Map<String, Object>> errRes = service.queryErrorLogs(
                "target-demo-service", now.minusSeconds(120).toString(), now.plusSeconds(10).toString(), "ERROR", "checkout", 10);
        assertTrue(errRes.success());
        assertEquals(2, errRes.data().get("totalMatchedLines"));
        assertEquals(1, errRes.data().get("uniqueFingerprintCount"));
        List<Map<String, Object>> groups = (List<Map<String, Object>>) errRes.data().get("groups");
        assertEquals(2, groups.get(0).get("count"));
        assertTrue(String.valueOf(groups.get(0).get("foldedStackTrace")).contains("framework frames omitted"));

        McpToolEnvelope<Map<String, Object>> traceRes = service.getLogsByTraceId("tr-101", 20);
        assertTrue(traceRes.success());
        assertEquals(2, traceRes.data().get("totalCount"));

        McpToolEnvelope<Map<String, Object>> statsRes = service.aggregateExceptionStats("target-demo-service", 15, 5);
        assertTrue(statsRes.success());
        assertEquals(2, statsRes.data().get("totalErrorLogs"));
    }
}
