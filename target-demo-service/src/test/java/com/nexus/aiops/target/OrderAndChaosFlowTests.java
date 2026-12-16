package com.nexus.aiops.target;

import com.nexus.aiops.target.chaos.FaultScenarioCode;
import com.nexus.aiops.target.config.TargetRuntimeConfig;
import com.nexus.aiops.target.config.TargetThreadPoolConfig;
import com.nexus.aiops.target.service.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OrderAndChaosFlowTests {

    private TargetRuntimeConfig runtimeConfig;
    private TargetThreadPoolConfig threadPoolConfig;
    private OrderBusinessService orderBusinessService;

    @BeforeEach
    void setUp() {
        runtimeConfig = new TargetRuntimeConfig();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        threadPoolConfig = new TargetThreadPoolConfig(registry);
        OrderRepository mockRepo = Mockito.mock(OrderRepository.class);
        Mockito.when(mockRepo.searchByUserIndexed(Mockito.anyLong(), Mockito.anyInt())).thenReturn(List.of());
        Mockito.when(mockRepo.searchByPhoneFullScan(Mockito.anyString(), Mockito.anyInt())).thenReturn(List.of());
        Mockito.when(mockRepo.searchCompoundLargePage(Mockito.anyInt())).thenReturn(List.of());

        AiRiskCheckService aiService = new AiRiskCheckService(
                runtimeConfig, registry, "http://localhost:8080/v1", "test-key", false);
        orderBusinessService = new OrderBusinessService(
                mockRepo, new PromoPriceCalculator(), runtimeConfig, threadPoolConfig, aiService);
    }

    @AfterEach
    void tearDown() {
        threadPoolConfig.shutdown();
    }

    @Test
    void scenario02PromoV2TriggersNullPointerAtLine48AndRecoversAfterRollback() {
        runtimeConfig.activateScenario(FaultScenarioCode.SCENARIO_02_PROMO_NPE_COMMIT);
        NullPointerException ex = assertThrows(NullPointerException.class,
                () -> orderBusinessService.checkout("ORD-1", new BigDecimal("199.00"), null));
        assertEquals(48, ex.getStackTrace()[0].getLineNumber(),
                "NPE must occur on PromoPriceCalculator line 48 to match JGit blame fixture");

        // Rollback via ops config
        runtimeConfig.updateWhitelistedConfig(TargetRuntimeConfig.KEY_PROMO_V2_ENABLED, "false");
        Map<String, Object> ok = orderBusinessService.checkout("ORD-1", new BigDecimal("199.00"), null);
        assertEquals("CONFIRMED", ok.get("status"));
        assertFalse(runtimeConfig.isScenarioActive(FaultScenarioCode.SCENARIO_02_PROMO_NPE_COMMIT));
    }

    @Test
    void scenario05GatewayRateLimitFailsWith429AndRecoversWithDegradePolicy() {
        runtimeConfig.activateScenario(FaultScenarioCode.SCENARIO_05_GATEWAY_RATE_LIMIT);
        LlmGatewayClientException ex = assertThrows(LlmGatewayClientException.class,
                () -> orderBusinessService.aiRiskCheck("ORD-5", 500.0));
        assertEquals(429, ex.getHttpStatus());

        runtimeConfig.switchGatewayPolicy("ENABLE_LOCAL_RULE_FALLBACK", "fast-chat");
        Map<String, Object> recovered = orderBusinessService.aiRiskCheck("ORD-5", 500.0);
        assertEquals("LOCAL_RULE_FALLBACK", recovered.get("provider"));
        assertEquals("ALLOW", recovered.get("decision"));
    }

    @Test
    void scenario01And04SwitchQueryModesAndRecoverCleanly() {
        runtimeConfig.activateScenario(FaultScenarioCode.SCENARIO_01_SLOW_SQL);
        Map<String, Object> slowRes = orderBusinessService.searchOrders(1001L, "952", 20);
        assertEquals("UNINDEXED_PHONE_FULL_SCAN", slowRes.get("queryMode"));

        runtimeConfig.updateWhitelistedConfig(TargetRuntimeConfig.KEY_USE_INDEXED_QUERY, "true");
        Map<String, Object> fastRes = orderBusinessService.searchOrders(1001L, "952", 20);
        assertEquals("INDEXED_USER_CREATED", fastRes.get("queryMode"));

        runtimeConfig.activateScenario(FaultScenarioCode.SCENARIO_04_COMPOUND_CONFIG_AND_SQL);
        assertEquals(50000, runtimeConfig.getMaxPageSize());
        runtimeConfig.updateWhitelistedConfig(TargetRuntimeConfig.KEY_MAX_PAGE_SIZE, "100");
        assertEquals(100, runtimeConfig.getMaxPageSize());
        assertTrue(runtimeConfig.isUseIndexedQuery());
    }

    @Test
    void threadPoolScaleAndRateLimiterEnforceLimits() {
        Map<String, Object> scaled = threadPoolConfig.resetOrScale(16, true);
        assertEquals(16, scaled.get("newMaxSize"));

        runtimeConfig.applyRateLimit("/api/orders/search", 2, 60);
        assertTrue(runtimeConfig.tryAcquireRateLimit("/api/orders/search"));
        assertTrue(runtimeConfig.tryAcquireRateLimit("/api/orders/search"));
        assertFalse(runtimeConfig.tryAcquireRateLimit("/api/orders/search"));
    }
}
