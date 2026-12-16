package com.nexus.aiops.mcp.ops.service;

import com.nexus.aiops.mcp.common.ApprovalTokenService;
import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.common.RiskLevel;
import com.nexus.aiops.mcp.ops.security.OpsApprovalGuard;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class OpsExecutionService {

    private static final String SERVER_NAME = "mcp-ops-server";
    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE = new ParameterizedTypeReference<>() {};

    private final OpsApprovalGuard approvalGuard;
    private final RestClient restClient;

    public OpsExecutionService(
            OpsApprovalGuard approvalGuard,
            RestClient.Builder restClientBuilder,
            @Value("${nexus.mcp.target-service-base-url:http://localhost:8082}") String targetBaseUrl
    ) {
        this.approvalGuard = approvalGuard;
        this.restClient = restClientBuilder.baseUrl(targetBaseUrl).build();
    }

    public McpToolEnvelope<Map<String, Object>> rollbackRuntimeConfig(
            String targetService, String configKey, String rollbackValue, String reason, String approvalToken
    ) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("targetService", targetService);
        params.put("configKey", configKey);
        params.put("rollbackValue", rollbackValue);
        params.put("reason", reason);
        return executeGuarded("rollback_runtime_config", approvalToken, params, "/ops/config/rollback",
                String.format("已回滚 %s 配置 %s -> %s", targetService, configKey, rollbackValue));
    }

    public McpToolEnvelope<Map<String, Object>> applyEndpointRateLimit(
            String targetService, String endpoint, Integer qpsLimit, Integer durationSeconds, String reason, String approvalToken
    ) {
        int qps = qpsLimit == null ? 50 : Math.max(1, Math.min(qpsLimit, 5000));
        int dur = durationSeconds == null ? 600 : durationSeconds;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("targetService", targetService);
        params.put("endpoint", endpoint);
        params.put("qpsLimit", qps);
        params.put("durationSeconds", dur);
        params.put("reason", reason);
        return executeGuarded("apply_endpoint_rate_limit", approvalToken, params, "/ops/ratelimit/apply",
                String.format("已对 %s %s 下发 %d QPS 动态限流（持续 %ds）", targetService, endpoint, qps, dur));
    }

    public McpToolEnvelope<Map<String, Object>> resetBusinessThreadPool(
            String targetService, String poolName, Integer newMaxPoolSize, Integer downstreamTimeoutMs,
            Boolean purgeQueuedTasks, String reason, String approvalToken
    ) {
        int maxSize = newMaxPoolSize == null ? 16 : Math.max(4, Math.min(newMaxPoolSize, 128));
        int timeoutMs = downstreamTimeoutMs == null ? 1500 : downstreamTimeoutMs;
        boolean purge = purgeQueuedTasks == null || purgeQueuedTasks;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("targetService", targetService);
        params.put("poolName", poolName);
        params.put("newMaxPoolSize", maxSize);
        params.put("downstreamTimeoutMs", timeoutMs);
        params.put("purgeQueuedTasks", purge);
        params.put("reason", reason);
        return executeGuarded("reset_business_thread_pool", approvalToken, params, "/ops/threadpool/reset",
                String.format("已重置线程池 %s（newMax=%d, timeout=%dms, purge=%s）", poolName, maxSize, timeoutMs, purge));
    }

    public McpToolEnvelope<Map<String, Object>> switchGatewayDegradePolicy(
            String targetService, String policyMode, String fallbackRouteAlias, String reason, String approvalToken
    ) {
        String fallback = (fallbackRouteAlias == null || fallbackRouteAlias.isBlank()) ? "fast-chat" : fallbackRouteAlias;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("targetService", targetService);
        params.put("policyMode", policyMode);
        params.put("fallbackRouteAlias", fallback);
        params.put("reason", reason);
        return executeGuarded("switch_gateway_degrade_policy", approvalToken, params, "/ops/gateway/degrade",
                String.format("已切换 %s AI 网关降级策略为 %s（fallback=%s）", targetService, policyMode, fallback));
    }

    private McpToolEnvelope<Map<String, Object>> executeGuarded(
            String toolName, String approvalToken, Map<String, Object> businessParams, String opsUri, String okSummary
    ) {
        ApprovalTokenService.VerificationResult auth = approvalGuard.authorizeOrReject(approvalToken, toolName, businessParams);
        if (!auth.valid()) {
            return McpToolEnvelope.fail(SERVER_NAME, toolName, RiskLevel.HIGH_RISK_WRITE, auth.errorMessage());
        }

        try {
            Map<String, Object> resp = restClient.post()
                    .uri(opsUri)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(businessParams)
                    .retrieve()
                    .body(MAP_TYPE);
            Map<String, Object> enriched = new LinkedHashMap<>(resp == null ? Map.of() : resp);
            enriched.put("approvedThreadId", auth.payload().threadId());
            enriched.put("consumedTokenId", auth.payload().tokenId());
            return McpToolEnvelope.ok(SERVER_NAME, toolName, RiskLevel.HIGH_RISK_WRITE, okSummary, enriched);
        } catch (Exception ex) {
            return McpToolEnvelope.fail(SERVER_NAME, toolName, RiskLevel.HIGH_RISK_WRITE,
                    "Remediation call to " + opsUri + " failed: " + ex.getMessage());
        }
    }
}
