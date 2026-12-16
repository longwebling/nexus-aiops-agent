package com.nexus.aiops.mcp.ops;

import com.nexus.aiops.mcp.common.ApprovalTokenService;
import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.ops.security.OpsApprovalGuard;
import com.nexus.aiops.mcp.ops.security.TokenReplayStore;
import com.nexus.aiops.mcp.ops.service.OpsExecutionService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpsMcpSecurityAndExecutionTest {

    @Test
    void enforcesMissingTamperedReplayAndValidTokenPaths() {
        ApprovalTokenService signer = new ApprovalTokenService("nexus-dev-32byte-hmac-secret-key-2026!");
        Set<String> consumed = ConcurrentHashMap.newKeySet();
        TokenReplayStore inMemoryStore = (tokenId, ttl) -> consumed.add(tokenId);
        OpsApprovalGuard guard = new OpsApprovalGuard(signer, inMemoryStore);

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer mockTarget = MockRestServiceServer.bindTo(builder).build();
        mockTarget.expect(requestTo("http://target.local:8082/ops/config/rollback"))
                .andRespond(withSuccess("{\"configKey\":\"order.promo.v2.enabled\",\"currentValue\":\"false\"}",
                        MediaType.APPLICATION_JSON));

        OpsExecutionService service = new OpsExecutionService(guard, builder, "http://target.local:8082");

        // 1. Missing token -> rejected 403
        McpToolEnvelope<Map<String, Object>> missing = service.rollbackRuntimeConfig(
                "target-demo-service", "order.promo.v2.enabled", "false", "rollback bug", null);
        assertFalse(missing.success());
        assertTrue(missing.errorMessage().contains("403 UNAUTHORIZED_HIGH_RISK_ACTION"));

        // Sign valid token for exact parameters
        Map<String, Object> signedParams = Map.of(
                "targetService", "target-demo-service",
                "configKey", "order.promo.v2.enabled",
                "rollbackValue", "false",
                "reason", "rollback bug"
        );
        String token = signer.signToken("inc_999", "rollback_runtime_config", signedParams, Duration.ofSeconds(60));

        // 2. Tampered parameter -> rejected 403
        McpToolEnvelope<Map<String, Object>> tampered = service.rollbackRuntimeConfig(
                "target-demo-service", "order.promo.v2.enabled", "true", "rollback bug", token);
        assertFalse(tampered.success());
        assertTrue(tampered.errorMessage().contains("tampered"));

        // 3. Valid single-use token -> succeeds and invokes target /ops/config/rollback
        McpToolEnvelope<Map<String, Object>> ok = service.rollbackRuntimeConfig(
                "target-demo-service", "order.promo.v2.enabled", "false", "rollback bug", token);
        assertTrue(ok.success());
        assertEquals("inc_999", ok.data().get("approvedThreadId"));
        mockTarget.verify();

        // 4. Replaying the same token -> blocked!
        McpToolEnvelope<Map<String, Object>> replay = service.rollbackRuntimeConfig(
                "target-demo-service", "order.promo.v2.enabled", "false", "rollback bug", token);
        assertFalse(replay.success());
        assertTrue(replay.errorMessage().contains("replay blocked"));
    }
}
