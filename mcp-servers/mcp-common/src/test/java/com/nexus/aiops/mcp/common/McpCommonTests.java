package com.nexus.aiops.mcp.common;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class McpCommonTests {

    @Test
    void stackTraceFolderCollapsesFrameworkFramesAndExtractsBusinessFingerprint() {
        String raw = """
                java.lang.NullPointerException: Cannot invoke "Coupon.getDiscountRate()" because "coupon" is null
                \tat com.nexus.aiops.target.service.PromoPriceCalculator.calculateFinalPrice(PromoPriceCalculator.java:48)
                \tat com.nexus.aiops.target.service.OrderBusinessService.checkout(OrderBusinessService.java:92)
                \tat org.springframework.web.method.support.InvocableHandlerMethod.doInvoke(InvocableHandlerMethod.java:255)
                \tat org.springframework.web.servlet.DispatcherServlet.doDispatch(DispatcherServlet.java:1089)
                \tat org.apache.catalina.core.ApplicationFilterChain.internalDoFilter(ApplicationFilterChain.java:164)
                \tat org.apache.tomcat.util.net.NioEndpoint.processSocket(NioEndpoint.java:1100)
                """;

        StackTraceFolder.FoldedStackResult result = StackTraceFolder.fold(null, raw);
        assertEquals("java.lang.NullPointerException", result.exceptionClass());
        assertEquals("com.nexus.aiops.target.service.PromoPriceCalculator.calculateFinalPrice(PromoPriceCalculator.java:48)",
                result.topBusinessFrame());
        assertTrue(result.fingerprint().contains("PromoPriceCalculator.java:48"));
        assertTrue(result.foldedStackTrace().contains("[4 framework frames omitted]"));
        assertFalse(result.foldedStackTrace().contains("DispatcherServlet"));
    }

    @Test
    void approvalTokenSignsAndVerifiesRegardlessOfKeyOrder() {
        ApprovalTokenService service = new ApprovalTokenService("nexus-test-secret-key-32bytes-long!");
        Map<String, Object> signParams = new LinkedHashMap<>();
        signParams.put("targetService", "target-demo-service");
        signParams.put("configKey", "order.promo.v2.enabled");
        signParams.put("rollbackValue", "false");

        String token = service.signToken("inc_001", "rollback_runtime_config", signParams, Duration.ofSeconds(60));

        // Different insertion order should still verify cleanly
        Map<String, Object> verifyParams = new LinkedHashMap<>();
        verifyParams.put("rollbackValue", "false");
        verifyParams.put("configKey", "order.promo.v2.enabled");
        verifyParams.put("targetService", "target-demo-service");

        ApprovalTokenService.VerificationResult ok = service.verifyToken(token, "rollback_runtime_config", verifyParams);
        assertTrue(ok.valid());
        assertEquals("inc_001", ok.payload().threadId());
    }

    @Test
    void approvalTokenRejectsTamperedParamsWrongToolAndExpiredToken() {
        ApprovalTokenService service = new ApprovalTokenService("nexus-test-secret-key-32bytes-long!");
        Map<String, Object> params = Map.of("endpoint", "/api/orders/search", "qpsLimit", 50);

        String token = service.signToken("inc_002", "apply_endpoint_rate_limit", params, Duration.ofSeconds(60));

        // Tampered parameter
        ApprovalTokenService.VerificationResult tampered = service.verifyToken(
                token, "apply_endpoint_rate_limit", Map.of("endpoint", "/api/orders/search", "qpsLimit", 5000));
        assertFalse(tampered.valid());
        assertTrue(tampered.errorMessage().contains("tampered"));

        // Wrong tool name
        ApprovalTokenService.VerificationResult wrongTool = service.verifyToken(
                token, "rollback_runtime_config", params);
        assertFalse(wrongTool.valid());

        // Expired token
        String expiredToken = service.signToken("inc_003", "apply_endpoint_rate_limit", params, Duration.ofSeconds(-5));
        ApprovalTokenService.VerificationResult expired = service.verifyToken(
                expiredToken, "apply_endpoint_rate_limit", params);
        assertFalse(expired.valid());
        assertTrue(expired.errorMessage().contains("expired"));
    }
}
