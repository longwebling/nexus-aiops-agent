package com.nexus.aiops.core.react;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts and deserializes JSON objects from LLM responses that may contain
 * markdown code fences or <think>...</think> reasoning blocks.
 */
public final class JsonExtractHelper {

    private static final Pattern THINK_BLOCK = Pattern.compile("<think>[\\s\\S]*?</think>", Pattern.CASE_INSENSITIVE);
    private static final Pattern JSON_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)```", Pattern.CASE_INSENSITIVE);

    private JsonExtractHelper() {
    }

    public static String extractJsonObject(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return "{}";
        }
        String cleaned = THINK_BLOCK.matcher(rawText).replaceAll("").trim();
        Matcher fenceMatcher = JSON_FENCE.matcher(cleaned);
        if (fenceMatcher.find()) {
            cleaned = fenceMatcher.group(1).trim();
        }
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return cleaned.substring(start, end + 1);
        }
        return cleaned;
    }

    public static <T> Optional<T> tryParse(ObjectMapper mapper, String rawText, Class<T> targetType) {
        try {
            String json = extractJsonObject(rawText);
            return Optional.of(mapper.readValue(json, targetType));
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
