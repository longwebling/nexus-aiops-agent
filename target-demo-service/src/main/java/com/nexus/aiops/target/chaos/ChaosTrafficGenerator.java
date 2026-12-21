package com.nexus.aiops.target.chaos;

import com.nexus.aiops.target.config.TargetRuntimeConfig;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight background traffic generator that fires realistic loopback HTTP workload while a fault
 * scenario is active so slow SQL logs, JSONL stack traces, dynamic rate limits, and Micrometer/Prometheus
 * http_server_requests_seconds_* curves populate automatically for Prometheus Alertmanager & Watchdog.
 */
@Component
public class ChaosTrafficGenerator {

    private static final Logger log = LoggerFactory.getLogger(ChaosTrafficGenerator.class);

    private final TargetRuntimeConfig runtimeConfig;
    private final RestClient localClient;
    private final AtomicBoolean trafficEnabled = new AtomicBoolean(false);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "chaos-traffic-gen");
        t.setDaemon(true);
        return t;
    });

    public ChaosTrafficGenerator(
            TargetRuntimeConfig runtimeConfig,
            @Value("${server.port:8082}") int serverPort
    ) {
        this.runtimeConfig = runtimeConfig;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.localClient = RestClient.builder()
                .baseUrl("http://127.0.0.1:" + serverPort)
                .requestFactory(factory)
                .build();
        this.scheduler.scheduleAtFixedRate(this::tick, 1, 2, TimeUnit.SECONDS);
    }

    public void enableTraffic(boolean enabled) {
        trafficEnabled.set(enabled);
    }

    public boolean isTrafficEnabled() {
        return trafficEnabled.get();
    }

    private void tick() {
        if (!trafficEnabled.get()) {
            return;
        }
        Set<FaultScenarioCode> active = runtimeConfig.getActiveScenarios();
        if (active.isEmpty()) {
            trafficEnabled.set(false);
            return;
        }

        for (FaultScenarioCode scenario : active) {
            String traceId = "chaos-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
            try {
                switch (scenario) {
                    case SCENARIO_01_SLOW_SQL -> sendGet(
                            "/api/orders/search?userId=1001&buyerPhone=952&pageSize=50", traceId);
                    case SCENARIO_02_PROMO_NPE_COMMIT -> sendPost(
                            "/api/orders/checkout",
                            Map.of("orderNo", "ORD-AUTO-" + traceId, "rawAmount", "299.00"),
                            traceId);
                    case SCENARIO_03_ASYNC_POOL_EXHAUSTED -> {
                        for (int i = 0; i < 8; i++) {
                            sendPost("/api/orders/fulfill-async",
                                    Map.of("orderNo", "ORD-POOL-" + i),
                                    traceId + "-" + i);
                        }
                    }
                    case SCENARIO_04_COMPOUND_CONFIG_AND_SQL -> sendGet(
                            "/api/orders/search?userId=1001&buyerPhone=888&pageSize=50000", traceId);
                    case SCENARIO_05_GATEWAY_RATE_LIMIT -> sendPost(
                            "/api/orders/ai-risk-check",
                            Map.of("orderNo", "ORD-AI-" + traceId, "amount", 880.0),
                            traceId);
                }
            } catch (Exception ex) {
                log.debug("Chaos loopback request completed with client exception for scenario={}: {}",
                        scenario, ex.getMessage());
            }
        }
    }

    private void sendGet(String uri, String traceId) {
        localClient.get()
                .uri(uri)
                .header("X-Trace-Id", traceId)
                .retrieve()
                .onStatus(status -> true, (req, res) -> {
                    // Fault scenarios intentionally produce 4xx/5xx responses; controller logs & metrics record them.
                })
                .toBodilessEntity();
    }

    private void sendPost(String uri, Map<String, Object> body, String traceId) {
        localClient.post()
                .uri(uri)
                .header("X-Trace-Id", traceId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .onStatus(status -> true, (req, res) -> {
                    // Fault scenarios intentionally produce 4xx/5xx responses; controller logs & metrics record them.
                })
                .toBodilessEntity();
    }

    @PreDestroy
    public void shutdown() {
        scheduler.shutdownNow();
    }
}
