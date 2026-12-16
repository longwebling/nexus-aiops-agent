package com.nexus.aiops.mcp.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * HMAC-SHA256 single-use approval token signer & verifier shared by agent-core and mcp-ops-server.
 * Binds (tokenId, threadId, toolName, canonicalParamsHash, expiresAtEpochSec) so any tampering
 * with parameters or tool name after human approval is rejected immediately.
 */
public class ApprovalTokenService {

    private static final String HMAC_ALGO = "HmacSHA256";
    private static final Base64.Encoder B64_URL_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_URL_DEC = Base64.getUrlDecoder();

    private final byte[] secretBytes;
    private final ObjectMapper objectMapper;

    public record TokenPayload(
            String tokenId,
            String threadId,
            String toolName,
            String paramsHash,
            long expiresAtEpochSec
    ) {
    }

    public record VerificationResult(
            boolean valid,
            TokenPayload payload,
            String errorMessage
    ) {
        public static VerificationResult ok(TokenPayload payload) {
            return new VerificationResult(true, payload, null);
        }

        public static VerificationResult fail(String errorMessage) {
            return new VerificationResult(false, null, errorMessage);
        }
    }

    public ApprovalTokenService(String hmacSecret) {
        this(hmacSecret, new ObjectMapper());
    }

    public ApprovalTokenService(String hmacSecret, ObjectMapper objectMapper) {
        if (hmacSecret == null || hmacSecret.length() < 16) {
            throw new IllegalArgumentException("Approval HMAC secret must be at least 16 characters");
        }
        this.secretBytes = hmacSecret.getBytes(StandardCharsets.UTF_8);
        this.objectMapper = objectMapper;
    }

    public String signToken(String threadId, String toolName, Map<String, Object> businessParams, Duration ttl) {
        String tokenId = UUID.randomUUID().toString().replace("-", "");
        long expiresAt = Instant.now().plus(ttl).getEpochSecond();
        String paramsHash = computeParamsHash(businessParams);
        TokenPayload payload = new TokenPayload(tokenId, threadId, toolName, paramsHash, expiresAt);
        try {
            String payloadJson = objectMapper.writeValueAsString(payload);
            String encodedPayload = B64_URL_ENC.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
            String signature = B64_URL_ENC.encodeToString(hmacSha256(encodedPayload));
            return encodedPayload + "." + signature;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize approval token payload", e);
        }
    }

    public VerificationResult verifyToken(String token, String expectedToolName, Map<String, Object> actualBusinessParams) {
        if (token == null || token.isBlank()) {
            return VerificationResult.fail("Missing _approvalToken");
        }
        String[] parts = token.split("\\.");
        if (parts.length != 2) {
            return VerificationResult.fail("Malformed _approvalToken format");
        }

        String encodedPayload = parts[0];
        byte[] providedSig;
        try {
            providedSig = B64_URL_DEC.decode(parts[1]);
        } catch (IllegalArgumentException e) {
            return VerificationResult.fail("Invalid signature encoding in _approvalToken");
        }

        byte[] expectedSig = hmacSha256(encodedPayload);
        if (!MessageDigest.isEqual(expectedSig, providedSig)) {
            return VerificationResult.fail("Invalid HMAC signature in _approvalToken");
        }

        TokenPayload payload;
        try {
            byte[] payloadBytes = B64_URL_DEC.decode(encodedPayload);
            payload = objectMapper.readValue(payloadBytes, TokenPayload.class);
        } catch (Exception e) {
            return VerificationResult.fail("Failed to decode _approvalToken payload");
        }

        if (payload.tokenId() == null || payload.tokenId().isBlank()) {
            return VerificationResult.fail("Token payload missing tokenId");
        }
        if (Instant.now().getEpochSecond() > payload.expiresAtEpochSec()) {
            return VerificationResult.fail("Approval token has expired");
        }
        if (!expectedToolName.equals(payload.toolName())) {
            return VerificationResult.fail("Approval token tool mismatch: expected " + expectedToolName);
        }

        String actualHash = computeParamsHash(actualBusinessParams);
        if (!actualHash.equals(payload.paramsHash())) {
            return VerificationResult.fail("Approval token parameter hash mismatch (parameters tampered)");
        }

        return VerificationResult.ok(payload);
    }

    public String computeParamsHash(Map<String, Object> businessParams) {
        Object normalized = normalize(businessParams == null ? Map.of() : businessParams);
        try {
            String canonicalJson = objectMapper.writeValueAsString(normalized);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compute canonical params hash", e);
        }
    }

    @SuppressWarnings("unchecked")
    private Object normalize(Object value) {
        if (value instanceof Map<?, ?> rawMap) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    sorted.put(String.valueOf(entry.getKey()), normalize(entry.getValue()));
                }
            }
            return sorted;
        }
        if (value instanceof List<?> rawList) {
            return rawList.stream().map(this::normalize).toList();
        }
        if (value instanceof Number num) {
            return num.toString();
        }
        return value;
    }

    private byte[] hmacSha256(String data) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGO);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALGO));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 calculation failed", e);
        }
    }
}
