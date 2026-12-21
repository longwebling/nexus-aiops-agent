package com.nexus.aiops.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.api.controller.WatchdogController;
import com.nexus.aiops.api.dto.AlertmanagerWebhookPayload;
import com.nexus.aiops.api.dto.ApiResponse;
import com.nexus.aiops.api.repository.ApprovalJdbcRepository;
import com.nexus.aiops.api.repository.IncidentJdbcRepository;
import com.nexus.aiops.api.service.AlertDedupStore;
import com.nexus.aiops.api.service.IncidentOrchestrationService;
import com.nexus.aiops.api.sse.IncidentSseHub;
import com.nexus.aiops.api.watchdog.AnomalyWatchdogService;
import com.nexus.aiops.api.watchdog.AutoRemediationPolicy;
import com.nexus.aiops.api.watchdog.WatchdogProperties;
import com.nexus.aiops.core.checkpoint.ApprovalTokenSigner;
import com.nexus.aiops.core.checkpoint.RedisApprovalLockService;
import com.nexus.aiops.core.graph.TroubleshootingGraphService;
import com.nexus.aiops.core.graph.TroubleshootingGraphService.TroubleshootingRunResult;
import com.nexus.aiops.core.state.StateModels.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AnomalyWatchdogAndAutoRemediationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    @SuppressWarnings("unchecked")
    void requiresConsecutiveBreachesBeforeDispatchingAndResetsOnDip() {
        WatchdogProperties props = new WatchdogProperties();
        props.setEnabled(true);
        props.setConsecutiveBreachesRequired(2);
        props.setPrometheusBaseUrl("http://localhost:9090");

        AutoRemediationPolicy policy = new AutoRemediationPolicy(props);
        IncidentOrchestrationService mockOrchestration = Mockito.mock(IncidentOrchestrationService.class);
        when(mockOrchestration.handleAlertmanagerWebhook(any())).thenReturn(Map.of(
                "accepted", true,
                "processedCount", 1,
                "incidents", List.of(Map.of(
                        "deduplicated", false,
                        "suppressed", false,
                        "threadId", "inc_auto_001"
                ))
        ));

        AtomicInteger clearedCalls = new AtomicInteger(0);
        AlertDedupStore dedupStore = new AlertDedupStore() {
            @Override
            public Optional<String> claimOrGetExisting(String fingerprint, String candidateThreadId, java.time.Duration cooldown) {
                return Optional.empty();
            }

            @Override
            public int clearAll() {
                clearedCalls.incrementAndGet();
                return 3;
            }
        };

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        AnomalyWatchdogService watchdog = new AnomalyWatchdogService(
                props, policy, mockOrchestration, dedupStore, MAPPER, builder);

        // Cycle 1: 5xx rate breaches (18.5% > 5%) -> PENDING (1/2), must NOT dispatch
        stubPromCycle(server, 120.0, 18.5, 0.0, 42.0, 0.0);
        Map<String, Object> c1 = watchdog.evaluateOnce(false);
        server.verify();
        assertEquals(true, c1.get("prometheusReachable"));
        assertEquals(0, c1.get("firingCount"));
        verify(mockOrchestration, never()).handleAlertmanagerWebhook(any());

        // Cycle 2: 5xx rate dips to healthy (1.0% <= 5%) -> counter resets to 0
        server.reset();
        stubPromCycle(server, 110.0, 1.0, 0.0, 40.0, 0.0);
        Map<String, Object> c2 = watchdog.evaluateOnce(false);
        server.verify();
        assertEquals(0, c2.get("firingCount"));
        verify(mockOrchestration, never()).handleAlertmanagerWebhook(any());

        // Cycle 3: 5xx rate breaches again (22.0%) -> PENDING (1/2) because Cycle 2 reset counter
        server.reset();
        stubPromCycle(server, 130.0, 22.0, 0.0, 45.0, 0.0);
        Map<String, Object> c3 = watchdog.evaluateOnce(false);
        server.verify();
        assertEquals(0, c3.get("firingCount"));
        verify(mockOrchestration, never()).handleAlertmanagerWebhook(any());

        // Cycle 4: 5xx rate breaches 2nd consecutive time (26.0%) -> FIRING (2/2), dispatches webhook!
        server.reset();
        stubPromCycle(server, 140.0, 26.0, 0.0, 46.0, 0.0);
        Map<String, Object> c4 = watchdog.evaluateOnce(false);
        server.verify();
        assertEquals(1, c4.get("firingCount"));

        ArgumentCaptor<AlertmanagerWebhookPayload> captor = ArgumentCaptor.forClass(AlertmanagerWebhookPayload.class);
        verify(mockOrchestration, times(1)).handleAlertmanagerWebhook(captor.capture());
        AlertmanagerWebhookPayload dispatched = captor.getValue();
        assertEquals("firing", dispatched.status());
        assertEquals(1, dispatched.alerts().size());
        assertEquals("TargetHigh5xxErrorRate", dispatched.alerts().get(0).labels().get("alertname"));
        assertEquals("P0", dispatched.alerts().get(0).labels().get("severity"));

        Map<String, Object> status = watchdog.getStatusSnapshot();
        assertEquals("inc_auto_001", status.get("lastTriggeredThreadId"));
        assertEquals("TargetHigh5xxErrorRate", status.get("lastTriggeredAlertName"));

        int cleared = watchdog.resetCooldownAndCounters();
        assertEquals(3, cleared);
        assertEquals(1, clearedCalls.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void suppressesFiringAlertsWhenActiveSessionExistsForService() {
        TroubleshootingGraphService mockGraph = Mockito.mock(TroubleshootingGraphService.class);
        IncidentJdbcRepository mockRepo = Mockito.mock(IncidentJdbcRepository.class);
        when(mockRepo.findActiveSessionThreadIdByService("target-demo-service"))
                .thenReturn(Optional.of("inc_active_999"));

        IncidentSseHub sseHub = new IncidentSseHub(mockRepo, MAPPER);
        AlertDedupStore dedupStore = (fp, candidate, ttl) -> Optional.empty();
        IncidentOrchestrationService service = new IncidentOrchestrationService(mockGraph, mockRepo, sseHub, dedupStore);

        AlertmanagerWebhookPayload.AlertItem alert = new AlertmanagerWebhookPayload.AlertItem(
                "firing",
                null,
                Map.of("alertname", "TargetHighP99Latency", "service", "target-demo-service", "uri", "/api/orders/search"),
                Map.of("summary", "P99 > 1500ms"),
                Instant.now().toString()
        );

        Map<String, Object> resp = service.handleAlertmanagerWebhook(new AlertmanagerWebhookPayload("firing", List.of(alert)));
        assertEquals(true, resp.get("accepted"));
        List<Map<String, Object>> incidents = (List<Map<String, Object>>) resp.get("incidents");
        assertEquals(1, incidents.size());
        assertEquals(true, incidents.get(0).get("suppressed"));
        assertEquals("ACTIVE_SESSION_EXISTS", incidents.get(0).get("reason"));
        assertEquals("inc_active_999", incidents.get(0).get("threadId"));

        verify(mockRepo, never()).createSession(any(), any(), any(), any(), any(), any(), any());
        verify(mockGraph, never()).execute(any(), any());
    }

    @Test
    void autoRemediationPolicyEnforcesSafetyBoundaries() {
        WatchdogProperties props = new WatchdogProperties();
        AutoRemediationPolicy policy = new AutoRemediationPolicy(props);

        RootCauseReport highConfRollback = sampleReport("rollback_runtime_config", 0.92);
        RootCauseReport lowConfRollback = sampleReport("rollback_runtime_config", 0.72);
        RootCauseReport nonWhitelistedTool = sampleReport("drop_database_table", 0.99);

        // Default OFF -> always false
        assertFalse(policy.shouldAutoApprove(TriggerSource.ALERT_WEBHOOK, highConfRollback));

        // Enable auto-remediation
        policy.setAutoRemediationEnabled(true);

        // MANUAL trigger must NEVER auto-approve
        assertFalse(policy.shouldAutoApprove(TriggerSource.MANUAL, highConfRollback));
        // Low confidence (<0.85) must stay WAITING_APPROVAL
        assertFalse(policy.shouldAutoApprove(TriggerSource.ALERT_WEBHOOK, lowConfRollback));
        // Non-whitelisted tool must stay WAITING_APPROVAL
        assertFalse(policy.shouldAutoApprove(TriggerSource.ALERT_WEBHOOK, nonWhitelistedTool));
        // ALERT_WEBHOOK + >=0.85 + whitelisted tool -> auto-approve!
        assertTrue(policy.shouldAutoApprove(TriggerSource.ALERT_WEBHOOK, highConfRollback));
    }

    @Test
    void autoRemediationExecutesLockedHmacSignedAuditFlowWhenEnabled() throws Exception {
        TroubleshootingGraphService mockGraph = Mockito.mock(TroubleshootingGraphService.class);
        IncidentJdbcRepository mockRepo = Mockito.mock(IncidentJdbcRepository.class);
        ApprovalJdbcRepository mockApprovalRepo = Mockito.mock(ApprovalJdbcRepository.class);
        RedisApprovalLockService mockLock = Mockito.mock(RedisApprovalLockService.class);
        ApprovalTokenSigner signer = new ApprovalTokenSigner("nexus-unit-test-hmac-secret-32bytes!", MAPPER);
        IncidentSseHub sseHub = new IncidentSseHub(mockRepo, MAPPER);

        WatchdogProperties props = new WatchdogProperties();
        props.setAutoRemediationEnabled(true);
        props.setAutoRemediationMinConfidence(0.85);
        AutoRemediationPolicy policy = new AutoRemediationPolicy(props);

        RootCauseReport highConfReport = sampleReport("rollback_runtime_config", 0.94);

        when(mockRepo.findActiveSessionThreadIdByService(anyString())).thenReturn(Optional.empty());
        when(mockApprovalRepo.createPendingApproval(any(), any(), any(), any(), any(), any())).thenReturn(42L);
        when(mockLock.tryAcquire(anyString())).thenReturn("lock-req-001");
        when(mockApprovalRepo.markDecisionIfPending(eq(42L), eq("APPROVED"), eq("auto-remediation-policy"), anyString(), any()))
                .thenReturn(1);

        when(mockGraph.execute(any(), any())).thenAnswer(inv -> {
            TroubleshootingGraphService.InvestigationCommand cmd = inv.getArgument(0);
            return new TroubleshootingRunResult(
                    cmd.threadId(),
                    new TriageDecision("P0", "target-demo-service", List.of("/api/orders/checkout"),
                            List.of(EvidenceSource.LOG, EvidenceSource.GIT), "Promo NPE"),
                    null,
                    highConfReport,
                    4,
                    1200,
                    2500L,
                    Set.of(),
                    true,
                    null,
                    null
            );
        });

        CountDownLatch resumedLatch = new CountDownLatch(1);
        AtomicReference<ApprovalTicket> capturedTicket = new AtomicReference<>();
        when(mockGraph.resumeAfterApproval(anyString(), any(ApprovalTicket.class), any())).thenAnswer(inv -> {
            String tid = inv.getArgument(0);
            ApprovalTicket ticket = inv.getArgument(1);
            capturedTicket.set(ticket);
            resumedLatch.countDown();
            return new TroubleshootingRunResult(
                    tid,
                    null,
                    null,
                    highConfReport,
                    6,
                    1200,
                    3100L,
                    Set.of(),
                    false,
                    new OpsExecutionResult(true, "mcp-ops-server", "rollback_runtime_config",
                            ticket.finalParams(), "Rolled back", Map.of(), null, Instant.now()),
                    new VerificationResult(VerificationVerdict.VERIFIED_RECOVERED, List.of(200, 200),
                            List.of(35L, 28L), Map.of(), Map.of(), 0, "Recovered", Instant.now())
            );
        });

        ConcurrentHashMap<String, String> dedupMap = new ConcurrentHashMap<>();
        AlertDedupStore dedupStore = (fp, candidate, ttl) -> Optional.ofNullable(dedupMap.putIfAbsent(fp, candidate));

        IncidentOrchestrationService service = new IncidentOrchestrationService(
                mockGraph, mockRepo, mockApprovalRepo, sseHub, dedupStore);
        service.setAutoRemediationDependencies(policy, mockLock, signer);

        AlertmanagerWebhookPayload.AlertItem alert = new AlertmanagerWebhookPayload.AlertItem(
                "firing", "fp-auto-remediate-01",
                Map.of("alertname", "TargetHigh5xxErrorRate", "service", "target-demo-service", "uri", "/api/orders/checkout"),
                Map.of("summary", "5xx rate 25%"),
                Instant.now().toString()
        );
        service.handleAlertmanagerWebhook(new AlertmanagerWebhookPayload("firing", List.of(alert)));

        assertTrue(resumedLatch.await(5, TimeUnit.SECONDS), "Expected auto-remediation to resume graph within 5s");
        ApprovalTicket ticket = capturedTicket.get();
        assertNotNull(ticket);
        assertEquals(ApprovalDecisionStatus.APPROVED, ticket.decision());
        assertEquals("auto-remediation-policy", ticket.approver());
        assertEquals("rollback_runtime_config", ticket.toolName());
        assertNotNull(ticket.approvalToken());
        assertTrue(ticket.approvalToken().contains("."), "Expected signed HMAC token payload.signature");

        verify(mockLock, times(1)).tryAcquire(ticket.threadId());
        verify(mockLock, times(1)).release(ticket.threadId(), "lock-req-001");
        verify(mockApprovalRepo, times(1))
                .markDecisionIfPending(eq(42L), eq("APPROVED"), eq("auto-remediation-policy"), anyString(), any());
    }

    @Test
    void watchdogControllerUpdatesPolicyAndResetsCooldown() {
        WatchdogProperties props = new WatchdogProperties();
        AutoRemediationPolicy policy = new AutoRemediationPolicy(props);
        AnomalyWatchdogService mockWatchdog = Mockito.mock(AnomalyWatchdogService.class);
        when(mockWatchdog.getStatusSnapshot()).thenAnswer(inv -> Map.of(
                "enabled", policy.isWatchdogEnabled(),
                "autoRemediationEnabled", policy.isAutoRemediationEnabled(),
                "autoRemediationMinConfidence", policy.getMinConfidence()
        ));
        when(mockWatchdog.resetCooldownAndCounters()).thenReturn(2);

        WatchdogController controller = new WatchdogController(mockWatchdog, policy);

        ApiResponse<Map<String, Object>> updated = controller.updateConfig(
                new WatchdogController.WatchdogConfigUpdateRequest(false, true, 0.90));
        assertEquals(200, updated.code());
        assertFalse(policy.isWatchdogEnabled());
        assertTrue(policy.isAutoRemediationEnabled());
        assertEquals(0.90, policy.getMinConfidence(), 0.0001);

        ApiResponse<Map<String, Object>> resetResp = controller.resetCooldown();
        assertEquals(200, resetResp.code());
        assertEquals(2, resetResp.data().get("clearedCooldownKeys"));
    }

    private static void stubPromCycle(
            MockRestServiceServer server,
            double p99,
            double err5xx,
            double rejected,
            double heapOrDb,
            double gwFault
    ) {
        for (double v : new double[]{p99, err5xx, rejected, heapOrDb, gwFault}) {
            server.expect(ExpectedCount.once(), requestTo(startsWith("http://localhost:9090/api/v1/query")))
                    .andRespond(withSuccess(promJson(v), MediaType.APPLICATION_JSON));
        }
    }

    private static String promJson(double value) {
        return "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[{\"metric\":{},\"value\":[1766328000,\""
                + value + "\"]}]}}";
    }

    private static RootCauseReport sampleReport(String toolName, double confidence) {
        return new RootCauseReport(
                "CODE_BUG_COMMIT",
                "促销空指针异常",
                "order.promo.v2.enabled 导致 NPE",
                confidence,
                "target-demo-service",
                List.of(),
                List.of("回滚配置开关"),
                true,
                new ProposedOpsAction(
                        "mcp-ops-server",
                        toolName,
                        Map.of(
                                "targetService", "target-demo-service",
                                "configKey", "order.promo.v2.enabled",
                                "rollbackValue", "false",
                                "reason", "回滚促销开关消除 NPE"
                        ),
                        "HIGH_RISK_WRITE",
                        "关闭促销 V2 开关，恢复正常下单"
                )
        );
    }
}
