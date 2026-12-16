package com.nexus.aiops.mcp.common;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * L1 stack-trace folder and exception fingerprint extractor.
 * Retains exception headers, Caused-by chains, and com.nexus.* business frames while
 * collapsing repetitive framework frames to preserve high signal-to-noise ratio.
 */
public final class StackTraceFolder {

    private static final int DEFAULT_MAX_CHARS = 2400;
    private static final List<String> BUSINESS_PREFIXES = List.of("com.nexus.");
    private static final List<String> FRAMEWORK_PREFIXES = List.of(
            "org.springframework.",
            "org.apache.",
            "jakarta.servlet.",
            "javax.servlet.",
            "java.base/",
            "jdk.internal.",
            "sun.reflect.",
            "io.netty.",
            "reactor.",
            "org.hibernate.",
            "com.zaxxer.",
            "com.mysql."
    );
    private static final Pattern STACK_FRAME_PATTERN = Pattern.compile("^\\s*at\\s+([^\\s(]+\\([^)]*\\)).*$");
    private static final Pattern EXCEPTION_HEADER_PATTERN = Pattern.compile("^(?:Caused by:\\s+)?([a-zA-Z0-9_.$]+(?:Exception|Error|Throwable))(?::.*)?$");

    private StackTraceFolder() {
    }

    public record FoldedStackResult(
            String exceptionClass,
            String topBusinessFrame,
            String fingerprint,
            String foldedStackTrace,
            boolean truncated
    ) {
    }

    public static FoldedStackResult fold(String fallbackExceptionClass, String rawStackTrace) {
        return fold(fallbackExceptionClass, rawStackTrace, DEFAULT_MAX_CHARS);
    }

    public static FoldedStackResult fold(String fallbackExceptionClass, String rawStackTrace, int maxChars) {
        if (rawStackTrace == null || rawStackTrace.isBlank()) {
            String exClass = (fallbackExceptionClass != null && !fallbackExceptionClass.isBlank())
                    ? fallbackExceptionClass : "UnknownException";
            return new FoldedStackResult(exClass, "unknown", exClass + "@unknown", "", false);
        }

        String[] lines = rawStackTrace.replace("\r\n", "\n").split("\n");
        String detectedExClass = fallbackExceptionClass;
        String topBusinessFrame = null;
        String firstFrame = null;

        StringBuilder sb = new StringBuilder();
        int omittedFrameworkCount = 0;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }

            if (detectedExClass == null || detectedExClass.isBlank()) {
                Matcher headerMatcher = EXCEPTION_HEADER_PATTERN.matcher(trimmed);
                if (headerMatcher.matches()) {
                    detectedExClass = headerMatcher.group(1);
                }
            }

            boolean isStackFrame = trimmed.startsWith("at ");
            if (isStackFrame) {
                String frameText = extractFrame(trimmed);
                if (firstFrame == null) {
                    firstFrame = frameText;
                }
                boolean isBusiness = isBusinessFrame(frameText);
                if (isBusiness && topBusinessFrame == null) {
                    topBusinessFrame = frameText;
                }

                if (!isBusiness && isFrameworkFrame(frameText)) {
                    omittedFrameworkCount++;
                    continue;
                }
            }

            if (omittedFrameworkCount > 0) {
                sb.append("\t... [").append(omittedFrameworkCount).append(" framework frames omitted]\n");
                omittedFrameworkCount = 0;
            }
            sb.append(line).append("\n");
        }

        if (omittedFrameworkCount > 0) {
            sb.append("\t... [").append(omittedFrameworkCount).append(" framework frames omitted]\n");
        }

        String exClass = (detectedExClass != null && !detectedExClass.isBlank())
                ? detectedExClass : "UnknownException";
        String keyFrame = topBusinessFrame != null ? topBusinessFrame : (firstFrame != null ? firstFrame : "unknown");
        String fingerprint = exClass + "@" + keyFrame;

        String folded = sb.toString().trim();
        boolean truncated = false;
        if (maxChars > 100 && folded.length() > maxChars) {
            int head = (int) (maxChars * 0.72);
            int tail = Math.max(40, maxChars - head - 48);
            folded = folded.substring(0, head)
                    + "\n... [TRUNCATED total=" + folded.length() + " chars] ...\n"
                    + folded.substring(folded.length() - tail);
            truncated = true;
        }

        return new FoldedStackResult(exClass, keyFrame, fingerprint, folded, truncated);
    }

    private static String extractFrame(String trimmedLine) {
        Matcher m = STACK_FRAME_PATTERN.matcher(trimmedLine);
        if (m.matches()) {
            return m.group(1);
        }
        return trimmedLine.replaceFirst("^at\\s+", "");
    }

    private static boolean isBusinessFrame(String frameText) {
        for (String prefix : BUSINESS_PREFIXES) {
            if (frameText.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isFrameworkFrame(String frameText) {
        for (String prefix : FRAMEWORK_PREFIXES) {
            if (frameText.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
