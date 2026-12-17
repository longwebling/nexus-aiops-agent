package com.nexus.aiops.core.checkpoint;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Signs single-use HMAC-SHA256 approval tokens byte-for-byte compatible with
 * mcp-common's ApprovalTokenService and mcp-ops-server's OpsExecutionService
 * without introducing any Maven dependency on mcp-common or mcp-ops-server.
 */
@Component
public class ApprovalTokenSigner {

    private static final String HMAC_ALGO = "HmacSHA256";
    private static final Duration DEFAULT_TTL = Duration.ofSeconds(60);
    private static final Base64.Encoder B64_URL_ENC = Base64.getUrlEncoder().withoutPadding();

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

    public ApprovalTokenSigner(String hmacSecret) {
        this(hmacSecret, new ObjectMapper());
    }

    @Autowired
    public ApprovalTokenSigner(
            @Value("${nexus.approval.hmac-secret:${NEXUS_APPROVAL_HMAC_SECRET:nexus-dev-32byte-hmac-secret-key-2026!}}") String hmacSecret,
            ObjectMapper objectMapper
    ) {
        if (hmacSecret == null || hmacSecret.length() < 16) {
            throw new IllegalArgumentException("Approval HMAC secret must be at least 16 characters");
        }
        this.secretBytes = hmacSecret.getBytes(StandardCharsets.UTF_8);
        this.objectMapper = objectMapper;
    }

    public String signToken(String threadId, String toolName, Map<String, Object> businessParams) {
        return signToken(threadId, toolName, businessParams, DEFAULT_TTL);
    }

    public String signToken(String threadId, String toolName, Map<String, Object> businessParams, Duration ttl) {
        Map<String, Object> normalizedParams = normalizeBusinessParams(toolName, businessParams);
        String tokenId = UUID.randomUUID().toString().replace("-", "");
        long expiresAt = Instant.now().plus(ttl == null ? DEFAULT_TTL : ttl).getEpochSecond();
        String paramsHash = computeParamsHash(normalizedParams);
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

    /**
     * Normalizes business parameters to match OpsExecutionService.java defaults and types
     * and strips any pre-existing _approvalToken entry.
     */
    public Map<String, Object> normalizeBusinessParams(String toolName, Map<String, Object> rawParams) {
        Map<String, Object> source = new LinkedHashMap<>();
        if (rawParams != null) {
            for (Map.Entry<String, Object> entry : rawParams.entrySet()) {
                if (entry.getKey() != null && !"_approvalToken".equals(entry.getKey()) && entry.getValue() != null) {
                    source.put(entry.getKey(), entry.getValue());
                }
            }
        }
        if (toolName == null) {
            return source;
        }

        Map<String, Object> normalized = new LinkedHashMap<>();
        switch (toolName) {
            case "rollback_runtime_config" -> {
                putIfNotNull(normalized, "targetService", strOrDefault(source, "targetService", "target-demo-service"));
                putIfNotNull(normalized, "configKey", strOrNull(source.get("configKey")));
                putIfNotNull(normalized, "rollbackValue", strOrNull(source.get("rollbackValue")));
                putIfNotNull(normalized, "reason", strOrNull(source.get("reason")));
            }
            case "apply_endpoint_rate_limit" -> {
                Integer qpsRaw = toInt(source.get("qpsLimit"));
                Integer durRaw = toInt(source.get("durationSeconds"));
                int qps = qpsRaw == null ? 50 : Math.max(1, Math.min(qpsRaw, 5000));
                int dur = durRaw == null ? 600 : durRaw;

                putIfNotNull(normalized, "targetService", strOrDefault(source, "targetService", "target-demo-service"));
                putIfNotNull(normalized, "endpoint", strOrNull(source.get("endpoint")));
                normalized.put("qpsLimit", qps);
                normalized.put("durationSeconds", dur);
                putIfNotNull(normalized, "reason", strOrNull(source.get("reason")));
            }
            case "reset_business_thread_pool" -> {
                Integer maxRaw = toInt(source.get("newMaxPoolSize"));
                Integer timeoutRaw = toInt(source.get("downstreamTimeoutMs"));
                Boolean purgeRaw = toBoolean(source.get("purgeQueuedTasks"));
                int maxSize = maxRaw == null ? 16 : Math.max(4, Math.min(maxRaw, 128));
                int timeoutMs = timeoutRaw == null ? 1500 : timeoutRaw;
                boolean purge = purgeRaw == null || purgeRaw;

                putIfNotNull(normalized, "targetService", strOrDefault(source, "targetService", "target-demo-service"));
                putIfNotNull(normalized, "poolName", strOrNull(source.get("poolName")));
                normalized.put("newMaxPoolSize", maxSize);
                normalized.put("downstreamTimeoutMs", timeoutMs);
                normalized.put("purgeQueuedTasks", purge);
                putIfNotNull(normalized, "reason", strOrNull(source.get("reason")));
            }
            case "switch_gateway_degrade_policy" -> {
                String fallback = strOrNull(source.get("fallbackRouteAlias"));
                if (fallback == null || fallback.isBlank()) {
                    fallback = "fast-chat";
                }
                putIfNotNull(normalized, "targetService", strOrDefault(source, "targetService", "target-demo-service"));
                putIfNotNull(normalized, "policyMode", strOrNull(source.get("policyMode")));
                normalized.put("fallbackRouteAlias", fallback);
                putIfNotNull(normalized, "reason", strOrNull(source.get("reason")));
            }
            default -> normalized.putAll(source);
        }
        return normalized;
    }

    public String computeParamsHash(Map<String, Object> businessParams) {
        Map<String, Object> cleaned = new LinkedHashMap<>();
        if (businessParams != null) {
            for (Map.Entry<String, Object> entry : businessParams.entrySet()) {
                if (entry.getKey() != null && !"_approvalToken".equals(entry.getKey()) && entry.getValue() != null) {
                    cleaned.put(entry.getKey(), entry.getValue());
                }
            }
        }
        Object normalized = normalizeValue(cleaned);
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

    private Object normalizeValue(Object value) {
        if (value instanceof Map<?, ?> rawMap) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    sorted.put(String.valueOf(entry.getKey()), normalizeValue(entry.getValue()));
                }
            }
            return sorted;
        }
        if (value instanceof List<?> rawList) {
            return rawList.stream().map(this::normalizeValue).toList();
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

    private static void putIfNotNull(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private static String strOrDefault(Map<String, Object> source, String key, String defaultVal) {
        String s = strOrNull(source.get(key));
        return (s == null || s.isBlank()) ? defaultVal : s;
    }

    private static String strOrNull(Object val) {
        return val == null ? null : String.valueOf(val);
    }

    private static Integer toInt(Object val) {
        if (val == null) {
            return null;
        }
        if (val instanceof Number n) {
            return n.intValue();
        }
        try {
            String s = String.valueOf(val).trim();
            return s.isEmpty() ? null : Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Boolean toBoolean(Object val) {
        if (val == null) {
            return null;
        }
        if (val instanceof Boolean b) {
            return b;
        }
        String s = String.valueOf(val).trim();
        if ("true".equalsIgnoreCase(s)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(s)) {
            return Boolean.FALSE;
        }
        return null;
    }
}
