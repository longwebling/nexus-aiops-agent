package com.nexus.aiops.target.service;

import com.nexus.aiops.target.chaos.FaultScenarioCode;
import com.nexus.aiops.target.config.TargetRuntimeConfig;
import com.nexus.aiops.target.config.TargetThreadPoolConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Service
public class OrderBusinessService {

    private static final Logger log = LoggerFactory.getLogger(OrderBusinessService.class);

    private final OrderRepository orderRepository;
    private final PromoPriceCalculator promoPriceCalculator;
    private final TargetRuntimeConfig runtimeConfig;
    private final TargetThreadPoolConfig threadPoolConfig;
    private final AiRiskCheckService aiRiskCheckService;

    public OrderBusinessService(
            OrderRepository orderRepository,
            PromoPriceCalculator promoPriceCalculator,
            TargetRuntimeConfig runtimeConfig,
            TargetThreadPoolConfig threadPoolConfig,
            AiRiskCheckService aiRiskCheckService
    ) {
        this.orderRepository = orderRepository;
        this.promoPriceCalculator = promoPriceCalculator;
        this.runtimeConfig = runtimeConfig;
        this.threadPoolConfig = threadPoolConfig;
        this.aiRiskCheckService = aiRiskCheckService;
    }

    public Map<String, Object> searchOrders(Long userId, String buyerPhone, Integer requestedPageSize) {
        int maxPage = runtimeConfig.getMaxPageSize();
        int effectiveLimit = Math.min(requestedPageSize == null ? 20 : Math.max(1, requestedPageSize), maxPage);
        long start = System.currentTimeMillis();

        List<Map<String, Object>> rows;
        String queryMode;
        if (runtimeConfig.isScenarioActive(FaultScenarioCode.SCENARIO_04_COMPOUND_CONFIG_AND_SQL) && maxPage > 500) {
            log.warn("Redis cache minor reconnect jitter detected (noise warning, non-fatal)");
            queryMode = "COMPOUND_LARGE_PAGE_FILESORT";
            rows = orderRepository.searchCompoundLargePage(Math.min(effectiveLimit, 10000));
        } else if (!runtimeConfig.isUseIndexedQuery()) {
            queryMode = "UNINDEXED_PHONE_FULL_SCAN";
            String fragment = (buyerPhone == null || buyerPhone.isBlank()) ? "952" : buyerPhone;
            rows = orderRepository.searchByPhoneFullScan(fragment, effectiveLimit);
        } else {
            queryMode = "INDEXED_USER_CREATED";
            long uid = userId == null ? 1001L : userId;
            rows = orderRepository.searchByUserIndexed(uid, effectiveLimit);
        }

        long costMs = System.currentTimeMillis() - start;
        if (costMs > 500) {
            log.error("Slow order query detected: mode={} limit={} latencyMs={}", queryMode, effectiveLimit, costMs);
        }
        return Map.of(
                "queryMode", queryMode,
                "effectiveLimit", effectiveLimit,
                "returnedCount", rows.size(),
                "latencyMs", costMs,
                "items", rows.size() > 5 ? rows.subList(0, 5) : rows
        );
    }

    public Map<String, Object> checkout(String orderNo, BigDecimal rawAmount, String promoCode) {
        PromoPriceCalculator.Coupon coupon = (promoCode != null && !promoCode.isBlank())
                ? new PromoPriceCalculator.Coupon(promoCode, 0.85)
                : null;
        BigDecimal finalPrice = promoPriceCalculator.calculateFinalPrice(
                rawAmount == null ? new BigDecimal("199.00") : rawAmount,
                coupon,
                runtimeConfig.isPromoV2Enabled()
        );
        return Map.of(
                "orderNo", orderNo == null ? "ORD-CHECKOUT-DEMO" : orderNo,
                "promoV2Enabled", runtimeConfig.isPromoV2Enabled(),
                "finalPrice", finalPrice,
                "status", "CONFIRMED"
        );
    }

    public Map<String, Object> fulfillAsync(String orderNo) {
        String effectiveOrderNo = (orderNo == null || orderNo.isBlank()) ? "ORD-FULFILL-DEMO" : orderNo;
        long delayMs = runtimeConfig.getLogisticsDownstreamDelayMs();
        int timeoutMs = runtimeConfig.getDownstreamTimeoutMs();

        CompletableFuture<String> future = CompletableFuture.supplyAsync(() -> {
            try {
                Thread.sleep(Math.min(delayMs, timeoutMs));
                return "DISPATCHED:" + effectiveOrderNo;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "INTERRUPTED";
            }
        }, threadPoolConfig.getExecutor());

        // For synchronous probe / fast path return status cleanly when delay is small
        if (delayMs <= 300) {
            try {
                String res = future.get(Math.max(500, timeoutMs), TimeUnit.MILLISECONDS);
                return Map.of("orderNo", effectiveOrderNo, "fulfillStatus", res, "pool", TargetThreadPoolConfig.POOL_NAME);
            } catch (Exception e) {
                throw new IllegalStateException("Fulfillment failed: " + e.getMessage(), e);
            }
        }
        return Map.of(
                "orderNo", effectiveOrderNo,
                "fulfillStatus", "QUEUED_SLOW_DOWNSTREAM",
                "poolActive", threadPoolConfig.getExecutor().getActiveCount(),
                "poolQueueSize", threadPoolConfig.getExecutor().getQueue().size()
        );
    }

    public Map<String, Object> aiRiskCheck(String orderNo, double amount) {
        String effectiveOrderNo = (orderNo == null || orderNo.isBlank()) ? "ORD-RISK-DEMO" : orderNo;
        return aiRiskCheckService.evaluateOrderRisk(effectiveOrderNo, amount);
    }
}
