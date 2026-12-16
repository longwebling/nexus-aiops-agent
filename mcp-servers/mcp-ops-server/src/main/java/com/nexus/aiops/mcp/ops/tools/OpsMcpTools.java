package com.nexus.aiops.mcp.ops.tools;

import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.ops.service.OpsExecutionService;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class OpsMcpTools {

    private final OpsExecutionService opsExecutionService;

    public OpsMcpTools(OpsExecutionService opsExecutionService) {
        this.opsExecutionService = opsExecutionService;
    }

    @Tool(name = "rollback_runtime_config",
          description = "[HIGH_RISK_WRITE] Roll back a whitelisted runtime config switch on target-demo-service. Requires a valid single-use HMAC _approvalToken.")
    public McpToolEnvelope<Map<String, Object>> rollbackRuntimeConfig(
            @ToolParam(description = "Target service name, e.g. target-demo-service") String targetService,
            @ToolParam(description = "Whitelisted config key, e.g. order.promo.v2.enabled or order.search.useIndexedQuery") String configKey,
            @ToolParam(description = "Safe rollback value") String rollbackValue,
            @ToolParam(description = "Audit reason for rollback") String reason,
            @ToolParam(description = "Single-use HMAC-SHA256 approval token issued after human approval") String _approvalToken
    ) {
        return opsExecutionService.rollbackRuntimeConfig(targetService, configKey, rollbackValue, reason, _approvalToken);
    }

    @Tool(name = "apply_endpoint_rate_limit",
          description = "[HIGH_RISK_WRITE] Apply a dynamic QPS rate limit to a target service endpoint. Requires a valid single-use HMAC _approvalToken.")
    public McpToolEnvelope<Map<String, Object>> applyEndpointRateLimit(
            @ToolParam(description = "Target service name, e.g. target-demo-service") String targetService,
            @ToolParam(description = "Endpoint URI, e.g. /api/orders/search") String endpoint,
            @ToolParam(description = "QPS limit between 1 and 5000") Integer qpsLimit,
            @ToolParam(required = false, description = "Duration in seconds (default: 600)") Integer durationSeconds,
            @ToolParam(description = "Audit reason for rate limiting") String reason,
            @ToolParam(description = "Single-use HMAC-SHA256 approval token issued after human approval") String _approvalToken
    ) {
        return opsExecutionService.applyEndpointRateLimit(targetService, endpoint, qpsLimit, durationSeconds, reason, _approvalToken);
    }

    @Tool(name = "reset_business_thread_pool",
          description = "[HIGH_RISK_WRITE] Scale or reset a congested target business thread pool and tighten downstream timeout. Requires a valid single-use HMAC _approvalToken.")
    public McpToolEnvelope<Map<String, Object>> resetBusinessThreadPool(
            @ToolParam(description = "Target service name, e.g. target-demo-service") String targetService,
            @ToolParam(description = "Thread pool name, e.g. order-fulfill-pool") String poolName,
            @ToolParam(description = "New max pool size between 4 and 128") Integer newMaxPoolSize,
            @ToolParam(required = false, description = "Downstream timeout in ms (default: 1500)") Integer downstreamTimeoutMs,
            @ToolParam(required = false, description = "Whether to purge queued tasks (default: true)") Boolean purgeQueuedTasks,
            @ToolParam(description = "Audit reason") String reason,
            @ToolParam(description = "Single-use HMAC-SHA256 approval token issued after human approval") String _approvalToken
    ) {
        return opsExecutionService.resetBusinessThreadPool(
                targetService, poolName, newMaxPoolSize, downstreamTimeoutMs, purgeQueuedTasks, reason, _approvalToken);
    }

    @Tool(name = "switch_gateway_degrade_policy",
          description = "[HIGH_RISK_WRITE] Switch target service AI gateway degradation policy (SWITCH_FALLBACK_MODEL or ENABLE_LOCAL_RULE_FALLBACK). Requires a valid single-use HMAC _approvalToken.")
    public McpToolEnvelope<Map<String, Object>> switchGatewayDegradePolicy(
            @ToolParam(description = "Target service name, e.g. target-demo-service") String targetService,
            @ToolParam(description = "Policy mode: SWITCH_FALLBACK_MODEL or ENABLE_LOCAL_RULE_FALLBACK") String policyMode,
            @ToolParam(required = false, description = "Fallback route alias (default: fast-chat)") String fallbackRouteAlias,
            @ToolParam(description = "Audit reason") String reason,
            @ToolParam(description = "Single-use HMAC-SHA256 approval token issued after human approval") String _approvalToken
    ) {
        return opsExecutionService.switchGatewayDegradePolicy(targetService, policyMode, fallbackRouteAlias, reason, _approvalToken);
    }

    @Configuration
    static class OpsToolRegistrationConfig {
        @Bean
        ToolCallbackProvider opsToolCallbackProvider(OpsMcpTools tools) {
            return MethodToolCallbackProvider.builder().toolObjects(tools).build();
        }
    }
}
