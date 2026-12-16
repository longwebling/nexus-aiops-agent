package com.nexus.aiops.target.config;

import com.nexus.aiops.target.chaos.FaultScenarioCode;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe dynamic runtime configuration, fault scenario flags, and endpoint rate limiters.
 */
@Component
public class TargetRuntimeConfig {

    public static final String KEY_USE_INDEXED_QUERY = "order.search.useIndexedQuery";
    public static final String KEY_PROMO_V2_ENABLED = "order.promo.v2.enabled";
    public static final String KEY_MAX_PAGE_SIZE = "order.search.maxPageSize";
    public static final String KEY_DOWNSTREAM_TIMEOUT_MS = "order.fulfill.downstreamTimeoutMs";
    public static final String KEY_AI_POLICY_MODE = "order.ai.policyMode";
    public static final String KEY_AI_FALLBACK_ROUTE = "order.ai.fallbackRoute";

    public static final Set<String> WHITELISTED_CONFIG_KEYS = Set.of(
            KEY_USE_INDEXED_QUERY,
            KEY_PROMO_V2_ENABLED,
            KEY_MAX_PAGE_SIZE,
            KEY_DOWNSTREAM_TIMEOUT_MS,
            KEY_AI_POLICY_MODE,
            KEY_AI_FALLBACK_ROUTE
    );

    private final ConcurrentHashMap<String, String> configValues = new ConcurrentHashMap<>();
    private final Set<FaultScenarioCode> activeScenarios = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, FixedWindowLimiter> rateLimiters = new ConcurrentHashMap<>();
    private volatile long logisticsDownstreamDelayMs = 30L;

    public TargetRuntimeConfig() {
        resetDefaults();
    }

    public void resetDefaults() {
        activeScenarios.clear();
        rateLimiters.clear();
        configValues.clear();
        configValues.put(KEY_USE_INDEXED_QUERY, "true");
        configValues.put(KEY_PROMO_V2_ENABLED, "false");
        configValues.put(KEY_MAX_PAGE_SIZE, "100");
        configValues.put(KEY_DOWNSTREAM_TIMEOUT_MS, "1500");
        configValues.put(KEY_AI_POLICY_MODE, "NORMAL");
        configValues.put(KEY_AI_FALLBACK_ROUTE, "fast-chat");
        logisticsDownstreamDelayMs = 30L;
    }

    public void activateScenario(FaultScenarioCode scenario) {
        activeScenarios.add(scenario);
        switch (scenario) {
            case SCENARIO_01_SLOW_SQL -> configValues.put(KEY_USE_INDEXED_QUERY, "false");
            case SCENARIO_02_PROMO_NPE_COMMIT -> configValues.put(KEY_PROMO_V2_ENABLED, "true");
            case SCENARIO_03_ASYNC_POOL_EXHAUSTED -> {
                configValues.put(KEY_DOWNSTREAM_TIMEOUT_MS, "15000");
                logisticsDownstreamDelayMs = 12000L;
            }
            case SCENARIO_04_COMPOUND_CONFIG_AND_SQL -> {
                configValues.put(KEY_MAX_PAGE_SIZE, "50000");
                configValues.put(KEY_USE_INDEXED_QUERY, "false");
            }
            case SCENARIO_05_GATEWAY_RATE_LIMIT -> configValues.put(KEY_AI_POLICY_MODE, "NORMAL");
        }
    }

    public String updateWhitelistedConfig(String configKey, String newValue) {
        if (!WHITELISTED_CONFIG_KEYS.contains(configKey)) {
            throw new IllegalArgumentException("Config key not in whitelist: " + configKey);
        }
        String previous = configValues.put(configKey, newValue);
        if (KEY_USE_INDEXED_QUERY.equals(configKey) && "true".equalsIgnoreCase(newValue)) {
            activeScenarios.remove(FaultScenarioCode.SCENARIO_01_SLOW_SQL);
            if (getMaxPageSize() <= 200) {
                activeScenarios.remove(FaultScenarioCode.SCENARIO_04_COMPOUND_CONFIG_AND_SQL);
            }
        } else if (KEY_PROMO_V2_ENABLED.equals(configKey) && "false".equalsIgnoreCase(newValue)) {
            activeScenarios.remove(FaultScenarioCode.SCENARIO_02_PROMO_NPE_COMMIT);
        } else if (KEY_MAX_PAGE_SIZE.equals(configKey)) {
            int parsed = Integer.parseInt(newValue);
            if (parsed <= 200) {
                configValues.put(KEY_USE_INDEXED_QUERY, "true");
                activeScenarios.remove(FaultScenarioCode.SCENARIO_04_COMPOUND_CONFIG_AND_SQL);
            }
        }
        return previous;
    }

    public Instant applyRateLimit(String endpoint, int qpsLimit, int durationSeconds) {
        Instant expiresAt = Instant.now().plusSeconds(Math.max(10, durationSeconds));
        rateLimiters.put(endpoint, new FixedWindowLimiter(qpsLimit, expiresAt));
        return expiresAt;
    }

    public boolean tryAcquireRateLimit(String endpoint) {
        FixedWindowLimiter limiter = rateLimiters.get(endpoint);
        if (limiter == null) {
            return true;
        }
        if (Instant.now().isAfter(limiter.expiresAt)) {
            rateLimiters.remove(endpoint, limiter);
            return true;
        }
        return limiter.tryAcquire();
    }

    public String switchGatewayPolicy(String policyMode, String fallbackRoute) {
        String prev = configValues.put(KEY_AI_POLICY_MODE, policyMode);
        if (fallbackRoute != null && !fallbackRoute.isBlank()) {
            configValues.put(KEY_AI_FALLBACK_ROUTE, fallbackRoute);
        }
        if ("SWITCH_FALLBACK_MODEL".equalsIgnoreCase(policyMode)
                || "ENABLE_LOCAL_RULE_FALLBACK".equalsIgnoreCase(policyMode)) {
            activeScenarios.remove(FaultScenarioCode.SCENARIO_05_GATEWAY_RATE_LIMIT);
        }
        return prev;
    }

    public void recoverThreadPoolDownstreamTimeout(int downstreamTimeoutMs) {
        configValues.put(KEY_DOWNSTREAM_TIMEOUT_MS, String.valueOf(downstreamTimeoutMs));
        this.logisticsDownstreamDelayMs = Math.min(200L, downstreamTimeoutMs / 4L);
        activeScenarios.remove(FaultScenarioCode.SCENARIO_03_ASYNC_POOL_EXHAUSTED);
    }

    public boolean isUseIndexedQuery() {
        return Boolean.parseBoolean(configValues.getOrDefault(KEY_USE_INDEXED_QUERY, "true"));
    }

    public boolean isPromoV2Enabled() {
        return Boolean.parseBoolean(configValues.getOrDefault(KEY_PROMO_V2_ENABLED, "false"));
    }

    public int getMaxPageSize() {
        return Integer.parseInt(configValues.getOrDefault(KEY_MAX_PAGE_SIZE, "100"));
    }

    public int getDownstreamTimeoutMs() {
        return Integer.parseInt(configValues.getOrDefault(KEY_DOWNSTREAM_TIMEOUT_MS, "1500"));
    }

    public long getLogisticsDownstreamDelayMs() {
        return logisticsDownstreamDelayMs;
    }

    public String getAiPolicyMode() {
        return configValues.getOrDefault(KEY_AI_POLICY_MODE, "NORMAL");
    }

    public String getAiFallbackRoute() {
        return configValues.getOrDefault(KEY_AI_FALLBACK_ROUTE, "fast-chat");
    }

    public boolean isScenarioActive(FaultScenarioCode code) {
        return activeScenarios.contains(code);
    }

    public Set<FaultScenarioCode> getActiveScenarios() {
        return Set.copyOf(activeScenarios);
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("activeScenarios", activeScenarios.stream().map(Enum::name).sorted().toList());
        result.put("configs", new LinkedHashMap<>(configValues));
        Map<String, Object> activeLimits = new LinkedHashMap<>();
        rateLimiters.forEach((ep, lim) -> {
            if (Instant.now().isBefore(lim.expiresAt)) {
                activeLimits.put(ep, Map.of("qpsLimit", lim.qpsLimit, "expiresAt", lim.expiresAt.toString()));
            }
        });
        result.put("rateLimits", activeLimits);
        return result;
    }

    private static final class FixedWindowLimiter {
        private final int qpsLimit;
        private final Instant expiresAt;
        private final AtomicLong currentSecond = new AtomicLong(0);
        private final AtomicInteger counter = new AtomicInteger(0);

        FixedWindowLimiter(int qpsLimit, Instant expiresAt) {
            this.qpsLimit = qpsLimit;
            this.expiresAt = expiresAt;
        }

        boolean tryAcquire() {
            long sec = Instant.now().getEpochSecond();
            long prev = currentSecond.get();
            if (sec != prev && currentSecond.compareAndSet(prev, sec)) {
                counter.set(0);
            }
            return counter.incrementAndGet() <= qpsLimit;
        }
    }
}
