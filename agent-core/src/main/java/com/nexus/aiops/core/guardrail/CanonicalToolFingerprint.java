package com.nexus.aiops.core.guardrail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Canonicalizes tool JSON arguments (recursive TreeMap key sorting + compact serialization)
 * and computes SHA-256 digests so logically equivalent invocations with differing whitespace
 * or JSON key ordering produce identical fingerprints.
 */
public final class CanonicalToolFingerprint {

    private static final HexFormat HEX = HexFormat.of();

    private CanonicalToolFingerprint() {
    }

    public static String canonicalizeJson(ObjectMapper objectMapper, String toolInput) {
        if (toolInput == null || toolInput.isBlank()) {
            return "{}";
        }
        String trimmed = toolInput.trim();
        if (objectMapper == null) {
            return trimmed;
        }
        try {
            JsonNode tree = objectMapper.readTree(trimmed);
            if (tree == null || tree.isMissingNode() || tree.isNull()) {
                return "{}";
            }
            Object normalized = normalizeNode(tree);
            return objectMapper.writeValueAsString(normalized);
        } catch (Exception ignored) {
            return trimmed;
        }
    }

    public static String argsSha256(ObjectMapper objectMapper, String toolInput) {
        String canonical = canonicalizeJson(objectMapper, toolInput);
        return sha256Hex(canonical);
    }

    public static String callKey(String toolName, String argsSha256) {
        return (toolName == null ? "" : toolName) + ":" + (argsSha256 == null ? "" : argsSha256);
    }

    public static String agentFingerprint(String agentName, String toolName, String argsSha256) {
        return (agentName == null ? "" : agentName) + ":" + callKey(toolName, argsSha256);
    }

    private static Object normalizeNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isObject()) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                if (entry.getKey() != null) {
                    sorted.put(entry.getKey(), normalizeNode(entry.getValue()));
                }
            }
            return sorted;
        }
        if (node.isArray()) {
            List<Object> list = new ArrayList<>(node.size());
            for (JsonNode child : node) {
                list.add(normalizeNode(child));
            }
            return list;
        }
        if (node.isNumber()) {
            return node.numberValue();
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        return node.asText();
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HEX.formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}
