package com.nexus.aiops.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.api.dto.AlertmanagerWebhookPayload;
import com.nexus.aiops.api.repository.IncidentJdbcRepository;
import com.nexus.aiops.api.service.AlertDedupStore;
import com.nexus.aiops.api.service.IncidentOrchestrationService;
import com.nexus.aiops.api.sse.IncidentSseHub;
import com.nexus.aiops.core.event.SseEventType;
import com.nexus.aiops.core.graph.TroubleshootingGraphService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

class AlertWebhookAndSseTest {

    @Test
    @SuppressWarnings("unchecked")
    void deduplicatesAlertmanagerFiringStormsWithinCooldownWindow() {
        TroubleshootingGraphService mockGraph = Mockito.mock(TroubleshootingGraphService.class);
        IncidentJdbcRepository mockRepo = Mockito.mock(IncidentJdbcRepository.class);
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        IncidentSseHub sseHub = new IncidentSseHub(mockRepo, mapper);

        ConcurrentHashMap<String, String> dedupMap = new ConcurrentHashMap<>();
        AlertDedupStore inMemoryDedup = (fp, candidate, ttl) -> {
            String prev = dedupMap.putIfAbsent(fp, candidate);
            return Optional.ofNullable(prev);
        };

        IncidentOrchestrationService service = new IncidentOrchestrationService(mockGraph, mockRepo, sseHub, inMemoryDedup);

        AlertmanagerWebhookPayload.AlertItem firing = new AlertmanagerWebhookPayload.AlertItem(
                "firing", "fp-slow-sql-001",
                Map.of("alertname", "OrderHighLatency", "service", "target-demo-service", "uri", "/api/orders/search"),
                Map.of("summary", "P99 > 3s"),
                "2026-12-17T13:30:00Z"
        );
        AlertmanagerWebhookPayload.AlertItem resolved = new AlertmanagerWebhookPayload.AlertItem(
                "resolved", "fp-old-002", Map.of(), Map.of(), "2026-12-17T13:00:00Z"
        );

        Map<String, Object> first = service.handleAlertmanagerWebhook(
                new AlertmanagerWebhookPayload("firing", List.of(firing, resolved)));
        List<Map<String, Object>> firstIncidents = (List<Map<String, Object>>) first.get("incidents");
        assertEquals(2, firstIncidents.size());
        assertEquals(false, firstIncidents.get(0).get("deduplicated"));
        String firstThreadId = String.valueOf(firstIncidents.get(0).get("threadId"));
        assertEquals("IGNORED_NON_FIRING", firstIncidents.get(1).get("status"));

        // Second identical firing alert within 5-minute cooldown must be deduplicated
        Map<String, Object> second = service.handleAlertmanagerWebhook(
                new AlertmanagerWebhookPayload("firing", List.of(firing)));
        List<Map<String, Object>> secondIncidents = (List<Map<String, Object>>) second.get("incidents");
        assertEquals(true, secondIncidents.get(0).get("deduplicated"));
        assertEquals(firstThreadId, secondIncidents.get(0).get("threadId"));
    }

    @Test
    void replaysMissedSseFramesUsingLastEventId() {
        IncidentJdbcRepository mockRepo = Mockito.mock(IncidentJdbcRepository.class);
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        IncidentSseHub hub = new IncidentSseHub(mockRepo, mapper);

        String tid = "inc_sse_replay_1";
        hub.publish(tid, hub.nextSeq(tid), SseEventType.SESSION_STARTED, "Orchestrator", Map.of("step", 1));
        hub.publish(tid, hub.nextSeq(tid), SseEventType.TRIAGE_COMPLETED, "TriageNode", Map.of("step", 2));
        hub.publish(tid, hub.nextSeq(tid), SseEventType.MCP_TOOL_CALLED, "LogAgentNode", Map.of("step", 3));
        hub.publish(tid, hub.nextSeq(tid), SseEventType.REPORT_COMPLETED, "FinalizeNode", Map.of("step", 4));

        List<IncidentSseHub.SseFrame> missed = hub.loadFramesAfter(tid, 2);
        assertEquals(2, missed.size());
        assertEquals(3, missed.get(0).eventSeq());
        assertEquals(SseEventType.MCP_TOOL_CALLED, missed.get(0).eventType());
        assertEquals(4, missed.get(1).eventSeq());
        assertEquals(SseEventType.REPORT_COMPLETED, missed.get(1).eventType());
    }
}
