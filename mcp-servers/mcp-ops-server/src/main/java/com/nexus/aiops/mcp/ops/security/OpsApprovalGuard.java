package com.nexus.aiops.mcp.ops.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.mcp.common.ApprovalTokenService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Enforces HMAC-SHA256 signature verification, parameter hash integrity, expiration,
 * and Redis SET NX single-use anti-replay before allowing any high-risk remediation action.
 */
@Component
public class OpsApprovalGuard {

    private final ApprovalTokenService tokenService;
    private final TokenReplayStore replayStore;

    @Autowired
    public OpsApprovalGuard(
            @Value("${nexus.mcp.approval-hmac-secret:nexus-dev-32byte-hmac-secret-key-2026!}") String hmacSecret,
            ObjectMapper objectMapper,
            TokenReplayStore replayStore
    ) {
        this.tokenService = new ApprovalTokenService(hmacSecret, objectMapper);
        this.replayStore = replayStore;
    }

    public OpsApprovalGuard(ApprovalTokenService tokenService, TokenReplayStore replayStore) {
        this.tokenService = tokenService;
        this.replayStore = replayStore;
    }

    public ApprovalTokenService.VerificationResult authorizeOrReject(
            String approvalToken, String toolName, Map<String, Object> businessParams
    ) {
        ApprovalTokenService.VerificationResult res = tokenService.verifyToken(approvalToken, toolName, businessParams);
        if (!res.valid()) {
            return ApprovalTokenService.VerificationResult.fail("403 UNAUTHORIZED_HIGH_RISK_ACTION: " + res.errorMessage());
        }

        long remainingSec = Math.max(60L, res.payload().expiresAtEpochSec() - Instant.now().getEpochSecond() + 60L);
        boolean claimed = replayStore.claimOnce(res.payload().tokenId(), Duration.ofSeconds(remainingSec));
        if (!claimed) {
            return ApprovalTokenService.VerificationResult.fail(
                    "403 UNAUTHORIZED_HIGH_RISK_ACTION: Approval token already consumed (replay blocked)");
        }
        return res;
    }
}
