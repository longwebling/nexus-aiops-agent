package com.nexus.aiops.target.service;

import com.nexus.aiops.target.chaos.FaultScenarioCode;
import com.nexus.aiops.target.config.TargetRuntimeConfig;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Dual-mode AI risk check client:
 * - Calls real aegis-llm-gateway when liveCallEnabled=true;
 * - Supports deterministic local fault simulation for SCENARIO_05_GATEWAY_RATE_LIMIT
 *   while emitting compatible aegis_gateway_* Micrometer metrics for Prometheus.
 */
@Service
public class AiRiskCheckService {

    private static final Logger log = LoggerFactory.getLogger(AiRiskCheckService.class);

    private final TargetRuntimeConfig runtimeConfig;
    private final MeterRegistry meterRegistry;
    private final RestClient restClient;
    private final String gatewayApiKey;
    private final boolean liveCallEnabled;

    public AiRiskCheckService(
            TargetRuntimeConfig runtimeConfig,
            MeterRegistry meterRegistry,
            @Value("${nexus.target.gateway.base-url:http://localhost:8080/v1}") String gatewayBaseUrl,
            @Value("${nexus.target.gateway.api-key:ag-nexus-internal-key}") String gatewayApiKey,
            @Value("${nexus.target.gateway.live-call-enabled:false}") boolean liveCallEnabled
    ) {
        this.runtimeConfig = runtimeConfig;
        this.meterRegistry = meterRegistry;
        this.gatewayApiKey = gatewayApiKey;
        this.liveCallEnabled = liveCallEnabled;
        this.restClient = RestClient.builder().baseUrl(gatewayBaseUrl).build();
    }

    public Map<String, Object> evaluateOrderRisk(String orderNo, double amount) {
        String policyMode = runtimeConfig.getAiPolicyMode();
        if ("ENABLE_LOCAL_RULE_FALLBACK".equalsIgnoreCase(policyMode)) {
            boolean highRisk = amount > 10000.0;
            return Map.of(
                    "orderNo", orderNo,
                    "riskLevel", highRisk ? "MEDIUM" : "LOW",
                    "decision", "ALLOW",
                    "provider", "LOCAL_RULE_FALLBACK"
            );
        }

        String route = "SWITCH_FALLBACK_MODEL".equalsIgnoreCase(policyMode)
                ? runtimeConfig.getAiFallbackRoute()
                : "reasoning-pro";

        // When SCENARIO_05 is injected and still on primary route, emit 429 rate-limit fault
        if (runtimeConfig.isScenarioActive(FaultScenarioCode.SCENARIO_05_GATEWAY_RATE_LIMIT)
                && "NORMAL".equalsIgnoreCase(policyMode)) {
            recordGatewayMetric(route, "429", 35);
            log.error("AI gateway call rejected: route={} status=429 orderNo={}", route, orderNo);
            throw new LlmGatewayClientException(429,
                    "aegis-llm-gateway returned 429 Too Many Requests on route [" + route + "]: quota exceeded");
        }

        if (liveCallEnabled) {
            long start = System.currentTimeMillis();
            try {
                Map<String, Object> body = Map.of(
                        "model", route,
                        "messages", List.of(Map.of("role", "user",
                                "content", "Risk check order " + orderNo + " amount=" + amount))
                );
                restClient.post()
                        .uri("/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + gatewayApiKey)
                        .body(body)
                        .retrieve()
                        .toBodilessEntity();
                long cost = System.currentTimeMillis() - start;
                recordGatewayMetric(route, "200", cost);
                return Map.of("orderNo", orderNo, "riskLevel", "LOW", "decision", "ALLOW", "provider", "AEGIS_GATEWAY:" + route);
            } catch (Exception ex) {
                long cost = System.currentTimeMillis() - start;
                recordGatewayMetric(route, "504", cost);
                throw new LlmGatewayClientException(504, "aegis-llm-gateway live call failed: " + ex.getMessage());
            }
        }

        recordGatewayMetric(route, "200", 85);
        return Map.of(
                "orderNo", orderNo,
                "riskLevel", amount > 10000.0 ? "MEDIUM" : "LOW",
                "decision", "ALLOW",
                "provider", "AEGIS_GATEWAY_SIM:" + route
        );
    }

    private void recordGatewayMetric(String route, String status, long ttftMs) {
        Counter.builder("aegis_gateway_requests_total")
                .tag("route", route)
                .tag("status", status)
                .register(meterRegistry)
                .increment();
        Timer.builder("aegis_gateway_ttft_seconds")
                .tag("route", route)
                .register(meterRegistry)
                .record(Duration.ofMillis(ttftMs));
    }
}
