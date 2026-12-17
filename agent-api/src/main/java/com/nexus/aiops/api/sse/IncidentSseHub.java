package com.nexus.aiops.api.sse;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.api.repository.IncidentJdbcRepository;
import com.nexus.aiops.core.event.SseEventType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages active SSE subscribers per threadId, buffers emitted frames for instant
 * Last-Event-ID replay, and falls back to MySQL agent_step_trace after restarts.
 */
@Component
public class IncidentSseHub {

    private static final Logger log = LoggerFactory.getLogger(IncidentSseHub.class);
    private static final long SSE_TIMEOUT_MS = 5 * 60 * 1000L;

    public record SseFrame(
            int eventSeq,
            String threadId,
            SseEventType eventType,
            String agentName,
            Instant timestamp,
            Map<String, Object> payload
    ) {
    }

    private final ConcurrentHashMap<String, AtomicInteger> seqCounters = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<SseFrame>> frameHistory = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<SseEmitter>> emittersByThread = new ConcurrentHashMap<>();
    private final Set<String> terminalThreads = ConcurrentHashMap.newKeySet();

    private final IncidentJdbcRepository repository;
    private final ObjectMapper objectMapper;

    public IncidentSseHub(IncidentJdbcRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public int nextSeq(String threadId) {
        return seqCounters.computeIfAbsent(threadId, k -> new AtomicInteger(0)).incrementAndGet();
    }

    public SseFrame publish(
            String threadId,
            int eventSeq,
            SseEventType eventType,
            String agentName,
            Map<String, Object> payload
    ) {
        SseFrame frame = new SseFrame(
                eventSeq, threadId, eventType, agentName, Instant.now(),
                payload == null ? Map.of() : payload);
        frameHistory.computeIfAbsent(threadId, k -> Collections.synchronizedList(new ArrayList<>())).add(frame);

        boolean terminal = eventType == SseEventType.REPORT_COMPLETED || eventType == SseEventType.SESSION_FAILED;
        if (terminal) {
            terminalThreads.add(threadId);
        }

        List<SseEmitter> emitters = emittersByThread.get(threadId);
        if (emitters != null) {
            for (SseEmitter emitter : emitters) {
                try {
                    sendFrame(emitter, frame);
                    if (terminal) {
                        emitter.complete();
                    }
                } catch (Exception ex) {
                    emitters.remove(emitter);
                }
            }
            if (terminal) {
                emittersByThread.remove(threadId);
            }
        }
        return frame;
    }

    public SseEmitter subscribe(String threadId, int lastEventId) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        CopyOnWriteArrayList<SseEmitter> list = emittersByThread.computeIfAbsent(threadId, k -> new CopyOnWriteArrayList<>());
        list.add(emitter);

        Runnable cleanup = () -> list.remove(emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());

        // Replay missed frames from memory buffer or DB fallback
        List<SseFrame> missed = loadFramesAfter(threadId, lastEventId);
        for (SseFrame frame : missed) {
            try {
                sendFrame(emitter, frame);
            } catch (Exception ex) {
                list.remove(emitter);
                return emitter;
            }
        }

        if (isSessionTerminal(threadId)) {
            emitter.complete();
            list.remove(emitter);
        }
        return emitter;
    }

    public List<SseFrame> loadFramesAfter(String threadId, int lastEventId) {
        List<SseFrame> mem = frameHistory.get(threadId);
        if (mem != null) {
            synchronized (mem) {
                return mem.stream().filter(f -> f.eventSeq() > lastEventId).toList();
            }
        }
        // Fallback to MySQL agent_step_trace when replaying after service restart
        List<Map<String, Object>> traces = repository.findTracesAfterSeq(threadId, lastEventId);
        List<SseFrame> reconstructed = new ArrayList<>();
        for (Map<String, Object> t : traces) {
            int seq = ((Number) t.get("event_seq")).intValue();
            String agent = String.valueOf(t.get("agent_name"));
            SseEventType type = inferEventType(t);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("summary", t.get("tool_result_summary"));
            payload.put("toolName", t.get("tool_name"));
            payload.put("mcpServer", t.get("mcp_server"));
            payload.put("latencyMs", t.get("latency_ms"));
            payload.put("status", t.get("status"));
            reconstructed.add(new SseFrame(seq, threadId, type, agent, Instant.now(), payload));
        }
        return reconstructed;
    }

    private boolean isSessionTerminal(String threadId) {
        if (terminalThreads.contains(threadId)) {
            return true;
        }
        return repository.findSessionByThreadId(threadId)
                .map(m -> {
                    String st = String.valueOf(m.get("status"));
                    return "COMPLETED".equalsIgnoreCase(st) || "FAILED".equalsIgnoreCase(st);
                })
                .orElse(false);
    }

    private void sendFrame(SseEmitter emitter, SseFrame frame) throws IOException {
        String json = objectMapper.writeValueAsString(frame);
        emitter.send(SseEmitter.event()
                .id(String.valueOf(frame.eventSeq()))
                .name(frame.eventType().name())
                .data(json, MediaType.APPLICATION_JSON));
    }

    private static SseEventType inferEventType(Map<String, Object> traceRow) {
        String traceType = String.valueOf(traceRow.get("trace_type"));
        if ("MCP_TOOL_CALL".equals(traceType)) {
            return SseEventType.MCP_TOOL_RESULT;
        }
        String agent = String.valueOf(traceRow.get("agent_name"));
        if ("TriageNode".equals(agent)) {
            return SseEventType.TRIAGE_COMPLETED;
        }
        if ("EvidenceMergeNode".equals(agent)) {
            return SseEventType.EVIDENCE_MERGED;
        }
        return SseEventType.REPORT_COMPLETED;
    }
}
