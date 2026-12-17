package com.nexus.aiops.core.context;

/**
 * L2 Context Compression: enforces a hard 4,000-character limit on MCP tool outputs
 * before entering specialist LLM context windows (head 2,800 + marker + tail 800).
 */
public final class ToolOutputTruncator {

    public static final int L2_MAX_RESULT_CHARS = 4000;
    public static final int HEAD_CHARS = 2800;
    public static final int TAIL_CHARS = 800;

    public record TruncationResult(
            String content,
            boolean truncated,
            int originalLength
    ) {
    }

    private ToolOutputTruncator() {
    }

    public static TruncationResult truncate(String rawOutput) {
        return truncate(rawOutput, L2_MAX_RESULT_CHARS, HEAD_CHARS, TAIL_CHARS);
    }

    public static TruncationResult truncate(String rawOutput, int maxChars, int headChars, int tailChars) {
        String safe = rawOutput == null ? "{}" : rawOutput;
        int len = safe.length();
        if (len <= maxChars) {
            return new TruncationResult(safe, false, len);
        }
        int safeHead = Math.min(Math.max(0, headChars), len);
        int safeTail = Math.min(Math.max(0, tailChars), Math.max(0, len - safeHead));
        String truncatedContent = safe.substring(0, safeHead)
                + "\n...[TRUNCATED total=" + len + " chars]...\n"
                + safe.substring(len - safeTail);
        return new TruncationResult(truncatedContent, true, len);
    }
}
