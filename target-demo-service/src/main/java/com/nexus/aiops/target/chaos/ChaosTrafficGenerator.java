package com.nexus.aiops.target.chaos;

import com.nexus.aiops.target.config.TargetRuntimeConfig;
import com.nexus.aiops.target.service.OrderBusinessService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight background traffic generator that fires realistic workload while a fault
 * scenario is active so slow SQL logs, JSONL stack traces, and Prometheus curves populate automatically.
 */
@Component
public class ChaosTrafficGenerator {

    private static final Logger log = LoggerFactory.getLogger(ChaosTrafficGenerator.class);

    private final TargetRuntimeConfig runtimeConfig;
    private final OrderBusinessService orderBusinessService;
    private final AtomicBoolean trafficEnabled = new AtomicBoolean(false);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "chaos-traffic-gen");
        t.setDaemon(true);
        return t;
    });

    public ChaosTrafficGenerator(TargetRuntimeConfig runtimeConfig, OrderBusinessService orderBusinessService) {
        this.runtimeConfig = runtimeConfig;
        this.orderBusinessService = orderBusinessService;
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
            MDC.put("traceId", traceId);
            try {
                switch (scenario) {
                    case SCENARIO_01_SLOW_SQL -> {
                        MDC.put("endpoint", "/api/orders/search");
                        orderBusinessService.searchOrders(1001L, "952", 50);
                    }
                    case SCENARIO_02_PROMO_NPE_COMMIT -> {
                        MDC.put("endpoint", "/api/orders/checkout");
                        orderBusinessService.checkout("ORD-AUTO-" + traceId, new BigDecimal("299.00"), null);
                    }
                    case SCENARIO_03_ASYNC_POOL_EXHAUSTED -> {
                        MDC.put("endpoint", "/api/orders/fulfill-async");
                        for (int i = 0; i < 8; i++) {
                            orderBusinessService.fulfillAsync("ORD-POOL-" + i);
                        }
                    }
                    case SCENARIO_04_COMPOUND_CONFIG_AND_SQL -> {
                        MDC.put("endpoint", "/api/orders/search");
                        orderBusinessService.searchOrders(1001L, "888", 50000);
                    }
                    case SCENARIO_05_GATEWAY_RATE_LIMIT -> {
                        MDC.put("endpoint", "/api/orders/ai-risk-check");
                        orderBusinessService.aiRiskCheck("ORD-AI-" + traceId, 880.0);
                    }
                }
            } catch (Exception ex) {
                log.error("Chaos workload failed for scenario={}: {}", scenario, ex.getMessage(), ex);
            } finally {
                MDC.clear();
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        scheduler.shutdownNow();
    }
}
