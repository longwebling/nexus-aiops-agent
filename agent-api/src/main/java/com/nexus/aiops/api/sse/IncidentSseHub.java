package com.nexus.aiops.api.sse;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.api.repository.ApprovalJdbcRepository;
import com.nexus.aiops.api.repository.IncidentJdbcRepository;
import com.nexus.aiops.core.event.SseEventType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages active SSE subscribers per threadId, buffers emitted frames for instant
 * Last-Event-ID replay, and falls back to MySQL agent_step_trace (+ incident_session /
 * approval_record hydration) after service restarts.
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
    private final ApprovalJdbcRepository approvalRepository;
    private final ObjectMapper objectMapper;

    public IncidentSseHub(IncidentJdbcRepository repository, ObjectMapper objectMapper) {
        this(repository, null, objectMapper);
    }

    @Autowired
    public IncidentSseHub(
            IncidentJdbcRepository repository,
            ApprovalJdbcRepository approvalRepository,
            ObjectMapper objectMapper
    ) {
        this.repository = repository;
        this.approvalRepository = approvalRepository;
        this.objectMapper = objectMapper;
    }

    public int nextSeq(String threadId) {
        return seqCounters.computeIfAbsent(threadId, k -> {
            int maxSeq = 0;
            try {
                maxSeq = repository.findMaxEventSeq(k);
            } catch (Exception ex) {
                log.debug("Failed to initialize event_seq from DB for {}: {}", k, ex.getMessage());
            }
            return new AtomicInteger(maxSeq);
        }).incrementAndGet();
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
        List<SseFrame> memSnapshot = List.of();
        if (mem != null) {
            synchronized (mem) {
                memSnapshot = new ArrayList<>(mem);
            }
            if (!memSnapshot.isEmpty() && memSnapshot.get(0).eventSeq() <= lastEventId + 1) {
                return memSnapshot.stream()
                        .filter(f -> f.eventSeq() > lastEventId)
                        .sorted(Comparator.comparingInt(SseFrame::eventSeq))
                        .toList();
            }
        }

        // Fallback to MySQL agent_step_trace when memory buffer is absent or starts after lastEventId + 1 (post-restart partial cache)
        List<SseFrame> dbFrames = loadFromDatabase(threadId, lastEventId);
        if (memSnapshot.isEmpty()) {
            return dbFrames;
        }
        Map<Integer, SseFrame> merged = new TreeMap<>();
        for (SseFrame dbFrame : dbFrames) {
            merged.put(dbFrame.eventSeq(), dbFrame);
        }
        for (SseFrame memFrame : memSnapshot) {
            if (memFrame.eventSeq() > lastEventId) {
                merged.put(memFrame.eventSeq(), memFrame);
            }
        }
        return List.copyOf(merged.values());
    }

    private List<SseFrame> loadFromDatabase(String threadId, int lastEventId) {
        List<Map<String, Object>> traces = repository.findTracesAfterSeq(threadId, lastEventId);
        if (traces.isEmpty()) {
            return List.of();
        }
        Map<String, Object> session = repository.findSessionByThreadId(threadId).orElse(Map.of());
        Map<String, Object> latestApproval = approvalRepository != null
                ? approvalRepository.findLatestByThreadId(threadId).orElse(Map.of())
                : Map.of();

        List<SseFrame> reconstructed = new ArrayList<>(traces.size());
        for (Map<String, Object> t : traces) {
            int seq = ((Number) t.get("event_seq")).intValue();
            String agent = String.valueOf(t.get("agent_name"));
            SseEventType type = inferEventType(t);
            Instant ts = parseTimestamp(t.get("created_at"));
            Map<String, Object> payload = buildHydratedPayload(type, t, session, latestApproval);
            reconstructed.add(new SseFrame(seq, threadId, type, agent, ts, payload));
        }
        return reconstructed;
    }

    private Map<String, Object> buildHydratedPayload(
            SseEventType type,
            Map<String, Object> trace,
            Map<String, Object> session,
            Map<String, Object> approval
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        String agent = String.valueOf(trace.get("agent_name"));
        switch (type) {
            case SESSION_STARTED -> {
                payload.put("title", session.getOrDefault("title", trace.get("tool_result_summary")));
                payload.put("triggerSource", session.getOrDefault("trigger_source", "MANUAL"));
                payload.put("targetService", session.getOrDefault("target_service", "target-demo-service"));
                payload.put("summary", trace.get("tool_result_summary"));
            }
            case TRIAGE_COMPLETED -> {
                Object triageObj = session.get("triage_decision");
                if (triageObj instanceof Map<?, ?> tm) {
                    tm.forEach((k, v) -> payload.put(String.valueOf(k), v));
                }
                payload.put("latencyMs", trace.get("latency_ms"));
                payload.put("summary", trace.get("tool_result_summary"));
            }
            case AGENT_NODE_STARTED -> {
                payload.put("agentName", agent);
                payload.put("assignedMcpServer", inferMcpServerForAgent(agent));
                payload.put("summary", trace.get("tool_result_summary"));
            }
            case MCP_TOOL_CALLED -> {
                payload.put("stepIndex", trace.get("step_index"));
                payload.put("agentName", agent);
                payload.put("mcpServer", trace.get("mcp_server"));
                payload.put("toolName", trace.get("tool_name"));
                payload.put("toolArgs", trace.get("tool_args"));
            }
            case MCP_TOOL_RESULT -> {
                String status = String.valueOf(trace.get("status"));
                payload.put("stepIndex", trace.get("step_index"));
                payload.put("agentName", agent);
                payload.put("mcpServer", trace.get("mcp_server"));
                payload.put("toolName", trace.get("tool_name"));
                payload.put("success", !"FAILED".equalsIgnoreCase(status) && !"DUPLICATE_BLOCKED".equalsIgnoreCase(status));
                payload.put("truncated", toBoolean(trace.get("truncated")));
                payload.put("summary", trace.get("tool_result_summary"));
                payload.put("latencyMs", trace.get("latency_ms"));
                payload.put("status", status);
            }
            case EVIDENCE_MERGED -> {
                payload.put("summary", trace.get("tool_result_summary"));
                payload.put("latencyMs", trace.get("latency_ms"));
                payload.put("status", trace.get("status"));
                if (session.get("root_cause_report") instanceof Map<?, ?> rpt && rpt.containsKey("alignedTimeline")) {
                    payload.put("alignedTimelinePreview", rpt.get("alignedTimeline"));
                }
            }
            case APPROVAL_REQUIRED -> {
                payload.put("approvalId", approval.get("id"));
                payload.put("riskLevel", approval.getOrDefault("risk_level", "HIGH_RISK_WRITE"));
                payload.put("mcpServer", approval.getOrDefault("mcp_server", trace.get("mcp_server")));
                payload.put("toolName", approval.getOrDefault("action_type", trace.get("tool_name")));
                payload.put("proposedParams", approval.getOrDefault("original_params", trace.get("tool_args")));
                payload.put("impactSummary", approval.getOrDefault("impact_summary", trace.get("tool_result_summary")));
                payload.put("preliminaryReport", session.get("root_cause_report"));
            }
            case APPROVAL_DECIDED -> {
                payload.put("approvalId", approval.get("id"));
                payload.put("decision", approval.getOrDefault("decision", trace.get("status")));
                payload.put("approver", approval.get("approver"));
                payload.put("finalParams", approval.get("final_params"));
                payload.put("comment", approval.getOrDefault("approval_comment", trace.get("tool_result_summary")));
            }
            case REMEDIATION_VERIFIED -> {
                boolean opsExecuted = false;
                if (approval.get("execution_result") instanceof Map<?, ?> execMap) {
                    Object s = execMap.get("success");
                    opsExecuted = s instanceof Boolean b && b;
                }
                payload.put("opsExecuted", opsExecuted);
                if (session.get("verification_detail") instanceof Map<?, ?> vMap) {
                    vMap.forEach((k, v) -> payload.put(String.valueOf(k), v));
                } else {
                    payload.put("verdict", session.getOrDefault("verification_verdict", "SKIPPED"));
                    payload.put("summary", trace.get("tool_result_summary"));
                }
            }
            case REPORT_COMPLETED -> {
                payload.put("finalStatus", session.getOrDefault("status", "COMPLETED"));
                payload.put("rootCauseReport", session.get("root_cause_report"));
                Object verDetail = session.get("verification_detail");
                payload.put("verificationResult", verDetail != null
                        ? verDetail
                        : Map.of("verdict", session.getOrDefault("verification_verdict", "SKIPPED")));
                payload.put("totalSteps", session.getOrDefault("total_steps", 0));
                payload.put("totalTokens", session.getOrDefault("total_tokens", 0));
                payload.put("totalLatencyMs", session.getOrDefault("total_latency_ms", trace.get("latency_ms")));
            }
            case SESSION_FAILED -> {
                payload.put("errorCode", "SESSION_FAILED");
                payload.put("errorMessage", session.getOrDefault("error_message", trace.get("tool_result_summary")));
                payload.put("failedAtNode", agent);
            }
        }
        return payload;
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
        String agent = String.valueOf(traceRow.get("agent_name"));
        String status = String.valueOf(traceRow.get("status"));

        return switch (traceType) {
            case "SESSION_STARTED" -> SseEventType.SESSION_STARTED;
            case "APPROVAL_REQUIRED" -> SseEventType.APPROVAL_REQUIRED;
            case "APPROVAL_DECIDED" -> SseEventType.APPROVAL_DECIDED;
            case "REMEDIATION_VERIFIED" -> SseEventType.REMEDIATION_VERIFIED;
            case "REPORT_COMPLETED" -> SseEventType.REPORT_COMPLETED;
            case "SESSION_FAILED" -> SseEventType.SESSION_FAILED;
            case "MCP_TOOL_CALL" -> {
                String summary = String.valueOf(traceRow.get("tool_result_summary"));
                yield summary.startsWith("Calling ") ? SseEventType.MCP_TOOL_CALLED : SseEventType.MCP_TOOL_RESULT;
            }
            case "LLM_INFERENCE" -> {
                if ("TriageNode".equals(agent)) {
                    yield SseEventType.TRIAGE_COMPLETED;
                }
                if ("SummaryNode".equals(agent)) {
                    yield SseEventType.EVIDENCE_MERGED;
                }
                yield SseEventType.REPORT_COMPLETED;
            }
            default -> {
                if ("EvidenceMergeNode".equals(agent)) {
                    yield SseEventType.EVIDENCE_MERGED;
                }
                if ("VerifyNode".equals(agent)) {
                    yield SseEventType.REMEDIATION_VERIFIED;
                }
                if ("FinalizeNode".equals(agent)) {
                    yield SseEventType.REPORT_COMPLETED;
                }
                if ("Orchestrator".equals(agent)) {
                    yield "FAILED".equalsIgnoreCase(status) ? SseEventType.SESSION_FAILED : SseEventType.SESSION_STARTED;
                }
                if (agent.endsWith("AgentNode")) {
                    yield SseEventType.AGENT_NODE_STARTED;
                }
                yield SseEventType.REPORT_COMPLETED;
            }
        };
    }

    private static String inferMcpServerForAgent(String agent) {
        return switch (agent) {
            case "LogAgentNode" -> "mcp-log-server";
            case "SqlAgentNode" -> "mcp-mysql-server";
            case "GitAgentNode" -> "mcp-git-server";
            case "MetricsAgentNode" -> "mcp-metrics-server";
            case "OpsExecuteNode" -> "mcp-ops-server";
            default -> null;
        };
    }

    private static boolean toBoolean(Object val) {
        if (val instanceof Boolean b) {
            return b;
        }
        if (val instanceof Number n) {
            return n.intValue() != 0;
        }
        return false;
    }

    private static Instant parseTimestamp(Object val) {
        if (val instanceof Timestamp ts) {
            return ts.toInstant();
        }
        if (val instanceof LocalDateTime ldt) {
            return ldt.toInstant(ZoneOffset.UTC);
        }
        if (val instanceof Instant inst) {
            return inst;
        }
        return Instant.now();
    }
}
