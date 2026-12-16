package com.nexus.aiops.mcp.log.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.common.RiskLevel;
import com.nexus.aiops.mcp.common.StackTraceFolder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Stream;

@Service
public class LogQueryService {

    private static final String SERVER_NAME = "mcp-log-server";
    private final Path logDir;
    private final ObjectMapper objectMapper;

    public LogQueryService(
            @Value("${nexus.mcp.log-dir:./runtime-data/logs}") String logDirPath,
            ObjectMapper objectMapper
    ) {
        this.logDir = Path.of(logDirPath);
        this.objectMapper = objectMapper;
    }

    public McpToolEnvelope<Map<String, Object>> queryErrorLogs(
            String service,
            String startTime,
            String endTime,
            String minLevel,
            String keyword,
            Integer limitGroups
    ) {
        Instant end = parseInstantOrDefault(endTime, Instant.now());
        Instant start = parseInstantOrDefault(startTime, end.minus(15, ChronoUnit.MINUTES));
        int minSeverity = levelRank(minLevel == null || minLevel.isBlank() ? "ERROR" : minLevel);
        int maxGroups = Math.max(1, Math.min(limitGroups == null ? 10 : limitGroups, 20));
        String kwLower = keyword == null ? null : keyword.toLowerCase(Locale.ROOT);

        List<LogEntry> matched = readEntries(service, start, end, minSeverity, kwLower, null);
        Map<String, MutableGroup> grouped = new LinkedHashMap<>();
        boolean anyTruncated = false;

        for (LogEntry entry : matched) {
            StackTraceFolder.FoldedStackResult folded = StackTraceFolder.fold(entry.exceptionClass(), entry.stackTrace());
            if (folded.truncated()) {
                anyTruncated = true;
            }
            String fp = (entry.stackTrace() != null && !entry.stackTrace().isBlank())
                    ? folded.fingerprint()
                    : (entry.level() + "@" + (entry.endpoint().isBlank() ? entry.logger() : entry.endpoint())
                    + ":" + shorten(entry.message(), 80));

            MutableGroup g = grouped.computeIfAbsent(fp, k -> new MutableGroup(
                    fp, folded.exceptionClass(), folded.topBusinessFrame(), entry.endpoint(),
                    entry.traceId(), entry.message(), folded.foldedStackTrace(), entry.timestamp()));
            g.record(entry.timestamp());
        }

        List<Map<String, Object>> topGroups = grouped.values().stream()
                .sorted(Comparator.comparingInt((MutableGroup g) -> g.count).reversed())
                .limit(maxGroups)
                .map(MutableGroup::toMap)
                .toList();

        boolean truncated = anyTruncated || grouped.size() > maxGroups;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("service", service);
        data.put("window", Map.of("startTime", start.toString(), "endTime", end.toString()));
        data.put("totalMatchedLines", matched.size());
        data.put("uniqueFingerprintCount", grouped.size());
        data.put("groups", topGroups);

        String summary = matched.isEmpty()
                ? "在指定时间窗内未检索到符合条件的异常日志"
                : String.format("检索到 %d 条异常日志，去重聚合为 %d 组异常指纹（返回 Top %d）",
                matched.size(), grouped.size(), topGroups.size());
        return McpToolEnvelope.ok(SERVER_NAME, "query_error_logs", RiskLevel.READ_ONLY, truncated, summary, data);
    }

    public McpToolEnvelope<Map<String, Object>> getLogsByTraceId(String traceId, Integer maxLines) {
        if (traceId == null || traceId.isBlank()) {
            return McpToolEnvelope.fail(SERVER_NAME, "get_logs_by_trace_id", RiskLevel.READ_ONLY, "traceId is required");
        }
        int limit = Math.max(1, Math.min(maxLines == null ? 50 : maxLines, 200));
        List<LogEntry> entries = readEntries(null, Instant.EPOCH, Instant.now().plus(1, ChronoUnit.DAYS), 0, null, traceId);
        entries.sort(Comparator.comparing(LogEntry::timestamp));

        boolean truncated = entries.size() > limit;
        List<Map<String, Object>> items = entries.stream()
                .limit(limit)
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("timestamp", e.timestamp().toString());
                    m.put("level", e.level());
                    m.put("logger", e.logger());
                    m.put("endpoint", e.endpoint());
                    m.put("message", e.message());
                    if (e.stackTrace() != null && !e.stackTrace().isBlank()) {
                        m.put("foldedStackTrace", StackTraceFolder.fold(e.exceptionClass(), e.stackTrace()).foldedStackTrace());
                    }
                    return m;
                }).toList();

        String endpoint = entries.isEmpty() ? "" : entries.get(0).endpoint();
        Map<String, Object> data = Map.of(
                "traceId", traceId,
                "endpoint", endpoint,
                "totalCount", entries.size(),
                "entries", items
        );
        String summary = String.format("TraceId=%s 共检索到 %d 条全链路日志", traceId, entries.size());
        return McpToolEnvelope.ok(SERVER_NAME, "get_logs_by_trace_id", RiskLevel.READ_ONLY, truncated, summary, data);
    }

    public McpToolEnvelope<Map<String, Object>> aggregateExceptionStats(String service, Integer windowMinutes, Integer topK) {
        int win = Math.max(1, Math.min(windowMinutes == null ? 15 : windowMinutes, 60));
        int k = Math.max(1, Math.min(topK == null ? 5 : topK, 20));
        Instant end = Instant.now();
        Instant start = end.minus(win, ChronoUnit.MINUTES);

        List<LogEntry> entries = readEntries(service, start, end, levelRank("ERROR"), null, null);
        Map<String, StatBucket> exStats = new HashMap<>();
        TreeMap<String, Integer> minuteBuckets = new TreeMap<>();

        for (LogEntry e : entries) {
            String exClass = (e.exceptionClass() != null && !e.exceptionClass().isBlank())
                    ? e.exceptionClass() : "ErrorLogNoException";
            String ep = e.endpoint().isBlank() ? "unknown" : e.endpoint();
            String key = exClass + "|" + ep;
            String minuteKey = e.timestamp().truncatedTo(ChronoUnit.MINUTES).toString();
            minuteBuckets.merge(minuteKey, 1, Integer::sum);

            StatBucket bucket = exStats.computeIfAbsent(key, x -> new StatBucket(exClass, ep, minuteKey));
            bucket.record(minuteKey);
        }

        List<Map<String, Object>> topExceptions = exStats.values().stream()
                .sorted(Comparator.comparingInt((StatBucket b) -> b.count).reversed())
                .limit(k)
                .map(b -> Map.<String, Object>of(
                        "exceptionClass", b.exceptionClass,
                        "affectedEndpoint", b.affectedEndpoint,
                        "count", b.count,
                        "firstBurstMinute", b.firstMinute
                ))
                .toList();

        List<Map<String, Object>> buckets = minuteBuckets.entrySet().stream()
                .map(e -> Map.<String, Object>of("minute", e.getKey(), "errorCount", e.getValue()))
                .toList();

        Map<String, Object> data = Map.of(
                "service", service == null ? "all" : service,
                "windowMinutes", win,
                "totalErrorLogs", entries.size(),
                "topExceptions", topExceptions,
                "minuteBuckets", buckets
        );
        String summary = String.format("最近 %d 分钟共统计到 %d 条 ERROR 日志，涵盖 %d 类异常",
                win, entries.size(), exStats.size());
        return McpToolEnvelope.ok(SERVER_NAME, "aggregate_exception_stats", RiskLevel.READ_ONLY, summary, data);
    }

    private List<LogEntry> readEntries(
            String service, Instant start, Instant end, int minSeverity, String keywordLower, String traceIdFilter
    ) {
        if (!Files.exists(logDir)) {
            return new ArrayList<>();
        }
        List<LogEntry> results = new ArrayList<>();
        try (Stream<Path> paths = Files.list(logDir)) {
            List<Path> jsonlFiles = paths
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".jsonl"))
                    .sorted()
                    .toList();

            for (Path file : jsonlFiles) {
                try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.isBlank()) {
                            continue;
                        }
                        try {
                            JsonNode node = objectMapper.readTree(line);
                            Instant ts = parseInstantOrDefault(node.path("timestamp").asText(null), null);
                            if (ts == null || ts.isBefore(start) || ts.isAfter(end)) {
                                continue;
                            }
                            String svc = node.path("service").asText("");
                            if (service != null && !service.isBlank() && !svc.isBlank() && !service.equalsIgnoreCase(svc)) {
                                continue;
                            }
                            String lvl = node.path("level").asText("INFO");
                            if (levelRank(lvl) < minSeverity) {
                                continue;
                            }
                            String trId = node.path("traceId").asText("");
                            if (traceIdFilter != null && !traceIdFilter.equals(trId)) {
                                continue;
                            }
                            String endpoint = node.path("endpoint").asText("");
                            String logger = node.path("logger").asText("");
                            String message = node.path("message").asText("");
                            String exClass = node.path("exceptionClass").isNull() ? null : node.path("exceptionClass").asText(null);
                            String stack = node.path("stackTrace").isNull() ? null : node.path("stackTrace").asText(null);

                            if (keywordLower != null && !keywordLower.isBlank()) {
                                String combined = (endpoint + " " + message + " " + (exClass == null ? "" : exClass)
                                        + " " + (stack == null ? "" : stack)).toLowerCase(Locale.ROOT);
                                if (!combined.contains(keywordLower)) {
                                    continue;
                                }
                            }
                            results.add(new LogEntry(ts, lvl, svc, trId, endpoint, logger, message, exClass, stack));
                        } catch (Exception ignoredMalformedLine) {
                            // skip partial or corrupted lines during live file append
                        }
                    }
                }
            }
        } catch (IOException ignored) {
            return results;
        }
        return results;
    }

    private static Instant parseInstantOrDefault(String value, Instant fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Instant.parse(value);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static int levelRank(String level) {
        return switch (level.toUpperCase(Locale.ROOT)) {
            case "ERROR" -> 40;
            case "WARN" -> 30;
            case "INFO" -> 20;
            case "DEBUG" -> 10;
            default -> 0;
        };
    }

    private static String shorten(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private record LogEntry(
            Instant timestamp,
            String level,
            String service,
            String traceId,
            String endpoint,
            String logger,
            String message,
            String exceptionClass,
            String stackTrace
    ) {
    }

    private static final class MutableGroup {
        final String fingerprint;
        final String exceptionClass;
        final String topBusinessFrame;
        final String endpoint;
        final String sampleTraceId;
        final String sampleMessage;
        final String foldedStackTrace;
        int count;
        Instant firstSeen;
        Instant lastSeen;

        MutableGroup(String fingerprint, String exceptionClass, String topBusinessFrame, String endpoint,
                     String sampleTraceId, String sampleMessage, String foldedStackTrace, Instant seenAt) {
            this.fingerprint = fingerprint;
            this.exceptionClass = exceptionClass;
            this.topBusinessFrame = topBusinessFrame;
            this.endpoint = endpoint;
            this.sampleTraceId = sampleTraceId;
            this.sampleMessage = sampleMessage;
            this.foldedStackTrace = foldedStackTrace;
            this.firstSeen = seenAt;
            this.lastSeen = seenAt;
        }

        void record(Instant ts) {
            count++;
            if (ts.isBefore(firstSeen)) {
                firstSeen = ts;
            }
            if (ts.isAfter(lastSeen)) {
                lastSeen = ts;
            }
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("fingerprint", fingerprint);
            m.put("exceptionClass", exceptionClass);
            m.put("topBusinessFrame", topBusinessFrame);
            m.put("endpoint", endpoint);
            m.put("count", count);
            m.put("firstSeen", firstSeen.toString());
            m.put("lastSeen", lastSeen.toString());
            m.put("sampleTraceId", sampleTraceId);
            m.put("sampleMessage", sampleMessage);
            m.put("foldedStackTrace", foldedStackTrace);
            return m;
        }
    }

    private static final class StatBucket {
        final String exceptionClass;
        final String affectedEndpoint;
        int count;
        String firstMinute;

        StatBucket(String exceptionClass, String affectedEndpoint, String firstMinute) {
            this.exceptionClass = exceptionClass;
            this.affectedEndpoint = affectedEndpoint;
            this.firstMinute = firstMinute;
        }

        void record(String minute) {
            count++;
            if (minute.compareTo(firstMinute) < 0) {
                firstMinute = minute;
            }
        }
    }
}
