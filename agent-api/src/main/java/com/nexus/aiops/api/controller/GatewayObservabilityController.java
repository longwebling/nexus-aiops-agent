package com.nexus.aiops.api.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.api.dto.ApiResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.*;

/**
 * Read-only observability bridge to Project 1 (aegis-llm-gateway) Admin APIs.
 * Allows querying live gateway routing summary, Resilience4j channel states, and
 * per-incident LLM trace/cost breakdowns correlated by X-Trace-Id ({threadId}:{agentNode}).
 */
@RestController
@RequestMapping("/api/v1/gateway")
@CrossOrigin(origins = "*")
public class GatewayObservabilityController {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String gatewayAdminBaseUrl;

    @Autowired
    public GatewayObservabilityController(
            ObjectMapper objectMapper,
            @Value("${nexus.gateway.admin-base-url:http://localhost:8080}") String gatewayAdminBaseUrl
    ) {
        this.gatewayAdminBaseUrl = gatewayAdminBaseUrl;
        this.objectMapper = objectMapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(4));
        this.restClient = RestClient.builder()
                .baseUrl(gatewayAdminBaseUrl)
                .requestFactory(factory)
                .build();
    }

    public GatewayObservabilityController(
            RestClient.Builder builder,
            ObjectMapper objectMapper,
            String gatewayAdminBaseUrl
    ) {
        this.gatewayAdminBaseUrl = gatewayAdminBaseUrl;
        this.objectMapper = objectMapper;
        this.restClient = builder
                .baseUrl(gatewayAdminBaseUrl)
                .build();
    }

    @GetMapping("/observability")
    public ApiResponse<Map<String, Object>> getGatewayObservability(
            @RequestParam(required = false) String threadId,
            @RequestParam(defaultValue = "100") int limit
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("gatewayAdminUrl", gatewayAdminBaseUrl);

        Map<String, Object> summary = fetchMap("/admin/metrics/summary");
        Map<String, Object> overview = fetchMap("/admin/config/overview");
        List<Map<String, Object>> recent = fetchList("/admin/metrics/recent?limit=" + safeLimit);

        boolean connected = summary != null || overview != null || recent != null;
        result.put("connected", connected);
        if (!connected) {
            result.put("message", "aegis-llm-gateway is unreachable (normal when running in standalone profile)");
            return ApiResponse.ok(result);
        }

        if (summary != null) {
            result.put("summary", summary);
        }
        if (overview != null) {
            result.put("routes", overview.getOrDefault("routes", List.of()));
            result.put("channels", overview.getOrDefault("channels", List.of()));
            result.put("rateLimitMode", overview.get("rateLimitMode"));
            result.put("semanticCacheEnabled", overview.get("semanticCacheEnabled"));
        }

        List<Map<String, Object>> allEvents = recent == null ? List.of() : recent;
        if (threadId != null && !threadId.isBlank()) {
            String tid = threadId.trim();
            List<Map<String, Object>> matched = allEvents.stream()
                    .filter(ev -> {
                        String traceId = String.valueOf(ev.getOrDefault("traceId", ""));
                        return traceId.equals(tid) || traceId.startsWith(tid + ":");
                    })
                    .toList();
            result.put("threadId", tid);
            result.put("incidentTrace", summarizeIncidentCalls(matched));
        } else {
            result.put("recentCalls", allEvents.stream().limit(20).toList());
        }

        return ApiResponse.ok(result);
    }

    private Map<String, Object> summarizeIncidentCalls(List<Map<String, Object>> calls) {
        int promptTokens = 0;
        int completionTokens = 0;
        long ttftSum = 0;
        int ttftCount = 0;
        BigDecimal totalCost = BigDecimal.ZERO;
        Map<String, Integer> modelCounts = new LinkedHashMap<>();

        for (Map<String, Object> c : calls) {
            promptTokens += toInt(c.get("promptTokens"));
            completionTokens += toInt(c.get("completionTokens"));
            long ttft = toLong(c.get("ttftMs"));
            if (ttft >= 0) {
                ttftSum += ttft;
                ttftCount++;
            }
            Object costObj = c.get("costAmount");
            if (costObj != null) {
                try {
                    totalCost = totalCost.add(new BigDecimal(String.valueOf(costObj)));
                } catch (NumberFormatException ignored) {
                }
            }
            String model = String.valueOf(c.getOrDefault("logicalModel", "unknown"));
            modelCounts.merge(model, 1, Integer::sum);
        }

        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("callCount", calls.size());
        trace.put("totalPromptTokens", promptTokens);
        trace.put("totalCompletionTokens", completionTokens);
        trace.put("totalTokens", promptTokens + completionTokens);
        trace.put("totalCostAmount", totalCost.setScale(6, RoundingMode.HALF_UP));
        trace.put("avgTtftMs", ttftCount > 0 ? Math.round((double) ttftSum / ttftCount) : 0L);
        trace.put("modelBreakdown", modelCounts);
        trace.put("calls", calls);
        return trace;
    }

    private Map<String, Object> fetchMap(String path) {
        try {
            String body = restClient.get().uri(path).retrieve().body(String.class);
            if (body == null || body.isBlank()) {
                return null;
            }
            return objectMapper.readValue(body, new TypeReference<>() {});
        } catch (Exception ignored) {
            return null;
        }
    }

    private List<Map<String, Object>> fetchList(String path) {
        try {
            String body = restClient.get().uri(path).retrieve().body(String.class);
            if (body == null || body.isBlank()) {
                return null;
            }
            return objectMapper.readValue(body, new TypeReference<>() {});
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int toInt(Object val) {
        return val instanceof Number n ? n.intValue() : 0;
    }

    private static long toLong(Object val) {
        return val instanceof Number n ? n.longValue() : -1L;
    }
}
