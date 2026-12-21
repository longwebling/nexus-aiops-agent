package com.nexus.aiops.api;

import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.checkpoint.Checkpoint;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.api.controller.ApprovalController;
import com.nexus.aiops.api.repository.ApprovalJdbcRepository;
import com.nexus.aiops.api.repository.IncidentJdbcRepository;
import com.nexus.aiops.api.service.AlertDedupStore;
import com.nexus.aiops.api.service.IncidentOrchestrationService;
import com.nexus.aiops.api.sse.IncidentSseHub;
import com.nexus.aiops.core.checkpoint.ApprovalTokenSigner;
import com.nexus.aiops.core.checkpoint.RedisApprovalLockService;
import com.nexus.aiops.core.checkpoint.RedisCheckpointSaver;
import com.nexus.aiops.core.event.SseEventType;
import com.nexus.aiops.core.graph.TroubleshootingGraphService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ApprovalEndpointAndRecoveryTest {

    @Test
    void handlesApprovedRejectedConflictAndExpiredCheckpointPaths() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        RedisApprovalLockService lockService = mock(RedisApprovalLockService.class);
        RedisCheckpointSaver checkpointSaver = mock(RedisCheckpointSaver.class);
        ApprovalTokenSigner tokenSigner = new ApprovalTokenSigner("nexus-dev-32byte-hmac-secret-key-2026!", mapper);
        IncidentJdbcRepository incidentRepo = mock(IncidentJdbcRepository.class);
        ApprovalJdbcRepository approvalRepo = mock(ApprovalJdbcRepository.class);
        TroubleshootingGraphService graphService = mock(TroubleshootingGraphService.class);
        IncidentSseHub sseHub = new IncidentSseHub(incidentRepo, approvalRepo, mapper);
        AlertDedupStore dedupStore = (fp, c, ttl) -> Optional.empty();
        IncidentOrchestrationService orchestration = new IncidentOrchestrationService(
                graphService, incidentRepo, approvalRepo, sseHub, dedupStore);

        ApprovalController controller = new ApprovalController(
                lockService, checkpointSaver, tokenSigner, incidentRepo, approvalRepo, graphService, orchestration);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        String threadId = "inc_api_001";
        Map<String, Object> session = new LinkedHashMap<>();
        session.put("thread_id", threadId);
        session.put("status", "WAITING_APPROVAL");
        session.put("total_latency_ms", 1200L);
        session.put("total_tokens", 850);
        session.put("total_steps", 3);
        session.put("root_cause_report", Map.of("summaryTitle", "Slow SQL"));

        Map<String, Object> approvalRecord = new LinkedHashMap<>();
        approvalRecord.put("id", 77L);
        approvalRecord.put("thread_id", threadId);
        approvalRecord.put("mcp_server", "mcp-ops-server");
        approvalRecord.put("action_type", "rollback_runtime_config");
        approvalRecord.put("original_params", Map.of(
                "targetService", "target-demo-service",
                "configKey", "order.search.useIndexedQuery",
                "rollbackValue", "true",
                "reason", "fix slow sql"));
        approvalRecord.put("decision", "PENDING");

        when(incidentRepo.findSessionByThreadId(threadId)).thenReturn(Optional.of(session));
        when(approvalRepo.findLatestByThreadId(threadId)).thenReturn(Optional.of(approvalRecord));

        // 1. Concurrent lock held -> 409 Conflict
        when(lockService.tryAcquire(threadId)).thenReturn(null);
        mockMvc.perform(post("/api/v1/incidents/{threadId}/approval", threadId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\",\"approver\":\"ops-admin\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409));

        // 2. Expired checkpoint -> 410 Gone, marks EXPIRED & FAILED
        when(lockService.tryAcquire(threadId)).thenReturn("lock-req-1");
        when(checkpointSaver.get(any(RunnableConfig.class))).thenReturn(Optional.empty());
        mockMvc.perform(post("/api/v1/incidents/{threadId}/approval", threadId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVED\",\"approver\":\"ops-admin\"}"))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value(410));
        verify(approvalRepo).markExpiredIfPending(77L);
        verify(incidentRepo).failSession(eq(threadId), contains("expired"), eq(1200L));
        verify(lockService).release(threadId, "lock-req-1");

        // 3. Valid APPROVED with checkpoint present -> 200 OK & resumes
        when(lockService.tryAcquire(threadId)).thenReturn("lock-req-2");
        Checkpoint dummyCkpt = Checkpoint.builder().id("cp-1").nodeId("SummaryNode").nextNodeId("OpsExecuteNode").state(Map.of()).build();
        when(checkpointSaver.get(any(RunnableConfig.class))).thenReturn(Optional.of(dummyCkpt));
        when(approvalRepo.markDecisionIfPending(eq(77L), eq("APPROVED"), eq("ops-admin"), any(), anyMap())).thenReturn(1);
        when(graphService.resumeAfterApproval(eq(threadId), any(), any()))
                .thenReturn(new TroubleshootingGraphService.TroubleshootingRunResult(
                        threadId, null, null, null, 3, 850, 250L, Set.of()));

        mockMvc.perform(post("/api/v1/incidents/{threadId}/approval", threadId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approvalId\":77,\"decision\":\"APPROVED\",\"approver\":\"ops-admin\",\"comment\":\"proceed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.currentStatus").value("EXECUTING_OPS"))
                .andExpect(jsonPath("$.data.resumedFromCheckpoint").value(true));

        verify(incidentRepo).updateSessionStatus(threadId, "EXECUTING_OPS");
        verify(graphService, timeout(2000)).resumeAfterApproval(eq(threadId), argThat(ticket ->
                "rollback_runtime_config".equals(ticket.toolName())
                        && ticket.approvalToken() != null
                        && ticket.approvalToken().contains(".")), any());

        // 4. REJECTED path -> 200 OK, marks COMPLETED + SKIPPED, clears checkpoint
        when(lockService.tryAcquire(threadId)).thenReturn("lock-req-3");
        when(approvalRepo.markDecisionIfPending(eq(77L), eq("REJECTED"), eq("ops-admin"), any(), isNull())).thenReturn(1);
        mockMvc.perform(post("/api/v1/incidents/{threadId}/approval", threadId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approvalId\":77,\"decision\":\"REJECTED\",\"approver\":\"ops-admin\",\"comment\":\"manual fix\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currentStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.data.resumedFromCheckpoint").value(false));

        verify(incidentRepo).completeWithVerification(eq(threadId), eq("COMPLETED"), eq("SKIPPED"), isNotNull(), eq(850), eq(1200L));
    }

    @Test
    void sseHubInitializesSeqFromDbAndReconstructsRichPayloadsAfterRestart() {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        IncidentJdbcRepository incidentRepo = mock(IncidentJdbcRepository.class);
        ApprovalJdbcRepository approvalRepo = mock(ApprovalJdbcRepository.class);

        String threadId = "inc_restart_sse_1";
        when(incidentRepo.findMaxEventSeq(threadId)).thenReturn(8);

        IncidentSseHub hub = new IncidentSseHub(incidentRepo, approvalRepo, mapper);
        assertEquals(9, hub.nextSeq(threadId), "nextSeq after restart must continue from DB MAX(event_seq)");

        // Simulate Last-Event-ID=6 replay from DB when memory buffer is empty after restart
        List<Map<String, Object>> dbTraces = List.of(
                Map.ofEntries(
                        Map.entry("event_seq", 7),
                        Map.entry("agent_name", "HumanApprovalInterrupt"),
                        Map.entry("step_index", 0),
                        Map.entry("trace_type", "APPROVAL_REQUIRED"),
                        Map.entry("mcp_server", "mcp-ops-server"),
                        Map.entry("tool_name", "rollback_runtime_config"),
                        Map.entry("tool_args", Map.of("configKey", "order.promo.v2.enabled")),
                        Map.entry("tool_result_summary", "waiting approval"),
                        Map.entry("truncated", 0),
                        Map.entry("latency_ms", 500L),
                        Map.entry("status", "WAITING_APPROVAL")
                ),
                Map.ofEntries(
                        Map.entry("event_seq", 8),
                        Map.entry("agent_name", "VerifyNode"),
                        Map.entry("step_index", 0),
                        Map.entry("trace_type", "REMEDIATION_VERIFIED"),
                        Map.entry("tool_result_summary", "VERIFIED_RECOVERED"),
                        Map.entry("truncated", 0),
                        Map.entry("latency_ms", 5100L),
                        Map.entry("status", "SUCCESS")
                )
        );
        when(incidentRepo.findTracesAfterSeq(threadId, 6)).thenReturn(dbTraces);
        when(incidentRepo.findSessionByThreadId(threadId)).thenReturn(Optional.of(Map.of(
                "status", "COMPLETED",
                "root_cause_report", Map.of("rootCauseCategory", "CODE_BUG_COMMIT"),
                "verification_verdict", "VERIFIED_RECOVERED",
                "verification_detail", Map.of("verdict", "VERIFIED_RECOVERED", "probeHttpStatuses", List.of(200, 200, 200))
        )));
        when(approvalRepo.findLatestByThreadId(threadId)).thenReturn(Optional.of(Map.of(
                "id", 55L,
                "risk_level", "HIGH_RISK_WRITE",
                "mcp_server", "mcp-ops-server",
                "action_type", "rollback_runtime_config",
                "original_params", Map.of("configKey", "order.promo.v2.enabled"),
                "impact_summary", "关闭 V2 促销开关",
                "execution_result", Map.of("success", true)
        )));

        List<IncidentSseHub.SseFrame> replayed = hub.loadFramesAfter(threadId, 6);
        assertEquals(2, replayed.size());
        assertEquals(SseEventType.APPROVAL_REQUIRED, replayed.get(0).eventType());
        assertEquals(55L, replayed.get(0).payload().get("approvalId"));
        assertEquals("rollback_runtime_config", replayed.get(0).payload().get("toolName"));
        assertNotNull(replayed.get(0).payload().get("preliminaryReport"));

        assertEquals(SseEventType.REMEDIATION_VERIFIED, replayed.get(1).eventType());
        assertEquals(true, replayed.get(1).payload().get("opsExecuted"));
        assertEquals("VERIFIED_RECOVERED", replayed.get(1).payload().get("verdict"));
    }

    @Test
    void sseHubMergesDbHistoryAndPartialInMemoryFramesAfterRestartWithoutGaps() {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        IncidentJdbcRepository incidentRepo = mock(IncidentJdbcRepository.class);
        ApprovalJdbcRepository approvalRepo = mock(ApprovalJdbcRepository.class);

        String threadId = "inc_partial_cache_1";
        // Pre-restart DB has seq 1..14
        when(incidentRepo.findMaxEventSeq(threadId)).thenReturn(14);
        List<Map<String, Object>> dbTracesAfter10 = List.of(
                Map.of("event_seq", 11, "agent_name", "LogAgentNode", "step_index", 1,
                        "trace_type", "MCP_TOOL_CALL", "mcp_server", "mcp-log-server",
                        "tool_name", "query_error_logs", "tool_result_summary", "Calling mcp-log-server/query_error_logs",
                        "truncated", 0, "latency_ms", 0L, "status", "SUCCESS"),
                Map.of("event_seq", 12, "agent_name", "LogAgentNode", "step_index", 1,
                        "trace_type", "MCP_TOOL_CALL", "mcp_server", "mcp-log-server",
                        "tool_name", "query_error_logs", "tool_result_summary", "found 5 errors",
                        "truncated", 0, "latency_ms", 42L, "status", "SUCCESS"),
                Map.of("event_seq", 13, "agent_name", "EvidenceMergeNode", "step_index", 0,
                        "trace_type", "STATE_TRANSITION", "tool_result_summary", "merged",
                        "truncated", 0, "latency_ms", 10L, "status", "SUCCESS"),
                Map.of("event_seq", 14, "agent_name", "HumanApprovalInterrupt", "step_index", 0,
                        "trace_type", "APPROVAL_REQUIRED", "mcp_server", "mcp-ops-server",
                        "tool_name", "rollback_runtime_config", "tool_result_summary", "waiting",
                        "truncated", 0, "latency_ms", 200L, "status", "WAITING_APPROVAL")
        );
        when(incidentRepo.findTracesAfterSeq(threadId, 10)).thenReturn(dbTracesAfter10);
        when(incidentRepo.findSessionByThreadId(threadId)).thenReturn(Optional.of(Map.of(
                "status", "EXECUTING_OPS",
                "root_cause_report", Map.of("rootCauseCategory", "BAD_CONFIG")
        )));
        when(approvalRepo.findLatestByThreadId(threadId)).thenReturn(Optional.of(Map.of(
                "id", 88L,
                "risk_level", "HIGH_RISK_WRITE",
                "mcp_server", "mcp-ops-server",
                "action_type", "rollback_runtime_config",
                "original_params", Map.of("configKey", "order.search.useIndexedQuery"),
                "impact_summary", "回滚配置"
        )));

        IncidentSseHub restartedHub = new IncidentSseHub(incidentRepo, approvalRepo, mapper);
        // Approval submitted after restart before SSE client reconnects -> publishes seq=15 into partial frameHistory
        int seq15 = restartedHub.nextSeq(threadId);
        assertEquals(15, seq15);
        restartedHub.publish(threadId, seq15, SseEventType.APPROVAL_DECIDED, "ApprovalController",
                Map.of("approvalId", 88L, "decision", "APPROVED", "approver", "ops-admin"));

        // Reconnect with Last-Event-ID=10 (and verify subscribe succeeds without dropping 11..14)
        assertNotNull(restartedHub.subscribe(threadId, 10));
        List<IncidentSseHub.SseFrame> frames = restartedHub.loadFramesAfter(threadId, 10);

        assertEquals(List.of(11, 12, 13, 14, 15),
                frames.stream().map(IncidentSseHub.SseFrame::eventSeq).toList());
        assertEquals(SseEventType.MCP_TOOL_CALLED, frames.get(0).eventType());
        assertEquals(SseEventType.MCP_TOOL_RESULT, frames.get(1).eventType());
        assertEquals(SseEventType.EVIDENCE_MERGED, frames.get(2).eventType());
        assertEquals(SseEventType.APPROVAL_REQUIRED, frames.get(3).eventType());
        assertEquals(SseEventType.APPROVAL_DECIDED, frames.get(4).eventType());
        assertEquals("APPROVED", frames.get(4).payload().get("decision"));
    }

    @Test
    void approvalJdbcRepositoryParsesJsonColumnsToMaps() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        ApprovalJdbcRepository repo = new ApprovalJdbcRepository(jdbc, mapper);

        Map<String, Object> rawRow = new LinkedHashMap<>();
        rawRow.put("id", 12L);
        rawRow.put("thread_id", "inc_json_1");
        rawRow.put("action_type", "apply_endpoint_rate_limit");
        rawRow.put("original_params", "{\"qpsLimit\":50}");
        rawRow.put("final_params", "{\"qpsLimit\":120}");
        rawRow.put("execution_result", "{\"success\":true}");
        when(jdbc.queryForList(anyString(), eq("inc_json_1"))).thenReturn(List.of(rawRow));

        List<Map<String, Object>> records = repo.findByThreadId("inc_json_1");
        assertEquals(1, records.size());
        assertInstanceOf(Map.class, records.get(0).get("original_params"));
        assertInstanceOf(Map.class, records.get(0).get("final_params"));
        assertInstanceOf(Map.class, records.get(0).get("execution_result"));
        assertEquals(120, ((Map<?, ?>) records.get(0).get("final_params")).get("qpsLimit"));
    }
}
