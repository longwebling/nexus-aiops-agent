package com.nexus.aiops.target.controller;

import com.nexus.aiops.target.config.TargetRuntimeConfig;
import com.nexus.aiops.target.config.TargetThreadPoolConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Controlled remediation endpoints invoked exclusively by mcp-ops-server (port 8095)
 * after Human-in-the-loop approval and single-use HMAC token verification.
 */
@RestController
@RequestMapping("/ops")
public class OpsRemediationController {

    private static final Logger log = LoggerFactory.getLogger(OpsRemediationController.class);

    private final TargetRuntimeConfig runtimeConfig;
    private final TargetThreadPoolConfig threadPoolConfig;

    public OpsRemediationController(TargetRuntimeConfig runtimeConfig, TargetThreadPoolConfig threadPoolConfig) {
        this.runtimeConfig = runtimeConfig;
        this.threadPoolConfig = threadPoolConfig;
    }

    public record ConfigRollbackRequest(String configKey, String rollbackValue, String reason) {
    }

    public record RateLimitRequest(String endpoint, int qpsLimit, Integer durationSeconds, String reason) {
    }

    public record ThreadPoolResetRequest(String poolName, int newMaxPoolSize, Integer downstreamTimeoutMs,
                                         Boolean purgeQueuedTasks, String reason) {
    }

    public record GatewayDegradeRequest(String policyMode, String fallbackRouteAlias, String reason) {
    }

    @PostMapping("/config/rollback")
    public Map<String, Object> rollbackConfig(@RequestBody ConfigRollbackRequest req) {
        String previous = runtimeConfig.updateWhitelistedConfig(req.configKey(), req.rollbackValue());
        log.warn("OPS rollback_runtime_config applied: key={} {} -> {} reason={}",
                req.configKey(), previous, req.rollbackValue(), req.reason());
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("configKey", req.configKey());
        res.put("previousValue", previous);
        res.put("currentValue", req.rollbackValue());
        res.put("appliedAt", Instant.now().toString());
        return res;
    }

    @PostMapping("/ratelimit/apply")
    public Map<String, Object> applyRateLimit(@RequestBody RateLimitRequest req) {
        int duration = req.durationSeconds() == null ? 600 : req.durationSeconds();
        Instant expiresAt = runtimeConfig.applyRateLimit(req.endpoint(), req.qpsLimit(), duration);
        log.warn("OPS apply_endpoint_rate_limit applied: endpoint={} qps={} durationSec={} reason={}",
                req.endpoint(), req.qpsLimit(), duration, req.reason());
        return Map.of(
                "endpoint", req.endpoint(),
                "activeQpsLimit", req.qpsLimit(),
                "expiresAt", expiresAt.toString()
        );
    }

    @PostMapping("/threadpool/reset")
    public Map<String, Object> resetThreadPool(@RequestBody ThreadPoolResetRequest req) {
        int timeoutMs = req.downstreamTimeoutMs() == null ? 1500 : req.downstreamTimeoutMs();
        boolean purge = req.purgeQueuedTasks() == null || req.purgeQueuedTasks();
        runtimeConfig.recoverThreadPoolDownstreamTimeout(timeoutMs);
        Map<String, Object> result = threadPoolConfig.resetOrScale(req.newMaxPoolSize(), purge);
        log.warn("OPS reset_business_thread_pool applied: pool={} newMax={} timeoutMs={} purge={} reason={}",
                req.poolName(), req.newMaxPoolSize(), timeoutMs, purge, req.reason());
        return result;
    }

    @PostMapping("/gateway/degrade")
    public Map<String, Object> switchGatewayDegrade(@RequestBody GatewayDegradeRequest req) {
        String fallback = (req.fallbackRouteAlias() == null || req.fallbackRouteAlias().isBlank())
                ? "fast-chat" : req.fallbackRouteAlias();
        String previous = runtimeConfig.switchGatewayPolicy(req.policyMode(), fallback);
        log.warn("OPS switch_gateway_degrade_policy applied: {} -> {} fallback={} reason={}",
                previous, req.policyMode(), fallback, req.reason());
        return Map.of(
                "previousMode", previous == null ? "NORMAL" : previous,
                "currentMode", req.policyMode(),
                "fallbackRouteAlias", fallback,
                "appliedAt", Instant.now().toString()
        );
    }
}
