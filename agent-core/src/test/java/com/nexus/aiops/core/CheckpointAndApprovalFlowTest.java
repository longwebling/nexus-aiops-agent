package com.nexus.aiops.core;

import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.core.checkpoint.ApprovalTokenSigner;
import com.nexus.aiops.core.checkpoint.RedisApprovalLockService;
import com.nexus.aiops.core.checkpoint.RedisCheckpointSaver;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.event.SseEventType;
import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.graph.TroubleshootingGraphService;
import com.nexus.aiops.core.mcp.OpsMcpClient;
import com.nexus.aiops.core.mcp.SpecialistToolProvider;
import com.nexus.aiops.core.nodes.*;
import com.nexus.aiops.core.react.SpecialistReActRunner;
import com.nexus.aiops.core.state.StateModels.*;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class CheckpointAndApprovalFlowTest {

    @Test
    void pausesAtInterruptSavesRedisCheckpointAndResumesAcrossRestart() throws Exception {
        Map<String, String> sharedRedisStore = new ConcurrentHashMap<>();
        StringRedisTemplate redisTemplate1 = mockRedisTemplate(sharedRedisStore);
        StringRedisTemplate redisTemplate2 = mockRedisTemplate(sharedRedisStore);

        ObjectMapper mapper1 = new ObjectMapper().registerModule(new JavaTimeModule());
        ObjectMapper mapper2 = new ObjectMapper().registerModule(new JavaTimeModule());

        RedisCheckpointSaver saver1 = new RedisCheckpointSaver(redisTemplate1, mapper1);
        RedisCheckpointSaver saver2 = new RedisCheckpointSaver(redisTemplate2, mapper2);

        String secret = "nexus-dev-32byte-hmac-secret-key-2026!";
        ApprovalTokenSigner signer = new ApprovalTokenSigner(secret, mapper1);

        OpsMcpClient mockOpsClient = Mockito.mock(OpsMcpClient.class);
        when(mockOpsClient.executeTool(eq("rollback_runtime_config"), anyMap(), anyString()))
                .thenAnswer(inv -> new OpsExecutionResult(
                        true,
                        "mcp-ops-server",
                        "rollback_runtime_config",
                        inv.getArgument(1),
                        "已回滚 target-demo-service 配置 order.promo.v2.enabled -> false",
                        Map.of("currentValue", "false"),
                        null,
                        Instant.now()
                ));

        RestClient.Builder verifyRestBuilder = RestClient.builder();
        MockRestServiceServer mockTargetServer = MockRestServiceServer.bindTo(verifyRestBuilder).build();
        mockTargetServer.expect(times(3), requestTo("http://target.local:8082/api/orders/checkout"))
                .andRespond(withSuccess("{\"status\":\"PAID\"}", MediaType.APPLICATION_JSON));

        SpecialistToolProvider stubTools = source -> switch (source) {
            case LOG -> List.of(
                    mockTool("query_error_logs", args ->
                            "{\"success\":true,\"summary\":\"0 errors\",\"data\":{\"totalMatchedLines\":0,\"groups\":[]}}")
            );
            case GIT -> List.of(
                    mockTool("blame_source_lines", args ->
                            "{\"success\":true,\"summary\":\"charlie-dev line 48\"}")
            );
            case METRICS -> List.of(
                    mockTool("query_endpoint_red_metrics", args ->
                            "{\"success\":true,\"data\":{\"currentQps\":12.5,\"p95LatencyMs\":45.0,\"p99LatencyMs\":82.0,\"error5xxRatePercent\":0.0}}"),
                    mockTool("query_jvm_and_thread_pool_metrics", args ->
                            "{\"success\":true,\"data\":{\"jvmHeapUsedPercent\":42.0,\"hikariActiveConnections\":2,\"hikariPendingThreads\":0}}")
            );
            case SQL -> List.of();
        };

        // Instance 1 (before simulated restart)
        EventListenerRegistry reg1 = new EventListenerRegistry();
        ChatModel fastModel = stubFastModel();
        ChatModel reasoningModel = stubReasoningModel();
        SpecialistReActRunner runner1 = new SpecialistReActRunner(fastModel, mapper1);
        TroubleshootingGraphService graph1 = new TroubleshootingGraphService(
                new TriageNode(fastModel, mapper1, reg1),
                new LogAgentNode(stubTools, runner1, reg1),
                new SqlAgentNode(stubTools, runner1, reg1),
                new GitAgentNode(stubTools, runner1, reg1),
                new MetricsAgentNode(stubTools, runner1, reg1),
                new EvidenceMergeNode(reg1),
                new SummaryNode(reasoningModel, mapper1, reg1),
                new OpsExecuteNode(mockOpsClient, signer, reg1),
                new VerifyNode(RestClient.builder(), stubTools, mapper1, reg1, "http://target.local:8082", 0),
                saver1,
                reg1
        );

        String threadId = "inc_ckpt_001";
        List<IncidentEvent> preRestartEvents = new CopyOnWriteArrayList<>();
        TroubleshootingGraphService.TroubleshootingRunResult pauseResult = graph1.execute(
                new TroubleshootingGraphService.InvestigationCommand(
                        threadId, TriggerSource.MANUAL, "target-demo-service",
                        "/api/orders/checkout 500 NPE", Map.of(), 15),
                preRestartEvents::add
        );

        assertTrue(pauseResult.interruptedForApproval(), "Graph must interrupt before OpsExecuteNode");
        assertNull(pauseResult.opsExecutionResult());
        assertNull(pauseResult.verificationResult());
        Mockito.verifyNoInteractions(mockOpsClient);

        // Verify Redis JSON envelope was persisted with expected metadata
        String storedJson = sharedRedisStore.get(RedisCheckpointSaver.keyFor(threadId));
        assertNotNull(storedJson);
        JsonNode envelope = mapper1.readTree(storedJson);
        assertEquals("1.0", envelope.path("graphVersion").asText());
        assertEquals(threadId, envelope.path("threadId").asText());
        assertEquals(OpsExecuteNode.NODE_NAME, envelope.path("interruptedBeforeNode").asText());

        // Instance 2 (after simulated JVM restart — fresh GraphService & RedisCheckpointSaver)
        EventListenerRegistry reg2 = new EventListenerRegistry();
        SpecialistReActRunner runner2 = new SpecialistReActRunner(fastModel, mapper2);
        TroubleshootingGraphService graph2 = new TroubleshootingGraphService(
                new TriageNode(fastModel, mapper2, reg2),
                new LogAgentNode(stubTools, runner2, reg2),
                new SqlAgentNode(stubTools, runner2, reg2),
                new GitAgentNode(stubTools, runner2, reg2),
                new MetricsAgentNode(stubTools, runner2, reg2),
                new EvidenceMergeNode(reg2),
                new SummaryNode(reasoningModel, mapper2, reg2),
                new OpsExecuteNode(mockOpsClient, signer, reg2),
                new VerifyNode(verifyRestBuilder, stubTools, mapper2, reg2, "http://target.local:8082", 0),
                saver2,
                reg2
        );

        assertTrue(graph2.hasCheckpoint(threadId));
        Map<String, Object> approvedParams = Map.of(
                "targetService", "target-demo-service",
                "configKey", "order.promo.v2.enabled",
                "rollbackValue", "false",
                "reason", "运维审批确认回滚"
        );
        String token = signer.signToken(threadId, "rollback_runtime_config", approvedParams, Duration.ofSeconds(60));
        ApprovalTicket ticket = new ApprovalTicket(
                101L, threadId, "mcp-ops-server", "rollback_runtime_config",
                approvedParams, approvedParams, ApprovalDecisionStatus.APPROVED,
                "ops-admin", "approved", token, Instant.now());

        List<IncidentEvent> resumeEvents = new CopyOnWriteArrayList<>();
        TroubleshootingGraphService.TroubleshootingRunResult resumed = graph2.resumeAfterApproval(
                threadId, ticket, resumeEvents::add);

        assertFalse(resumed.interruptedForApproval());
        assertNotNull(resumed.rootCauseReport());
        assertEquals(2, resumed.evidenceBundle().evidences().size(),
                "ReplaceStrategy on specialist evidence slots must prevent duplication on resume");
        assertNotNull(resumed.opsExecutionResult());
        assertTrue(resumed.opsExecutionResult().success());
        assertNotNull(resumed.verificationResult());
        assertEquals(VerificationVerdict.VERIFIED_RECOVERED, resumed.verificationResult().verdict());
        assertEquals(List.of(200, 200, 200), resumed.verificationResult().probeHttpStatuses());
        assertEquals(0, resumed.verificationResult().newErrorLogCount());

        mockTargetServer.verify();
        Mockito.verify(mockOpsClient, Mockito.times(1))
                .executeTool(eq("rollback_runtime_config"), anyMap(), eq(token));

        assertTrue(resumeEvents.stream().anyMatch(e -> e.eventType() == SseEventType.MCP_TOOL_CALLED));
        assertTrue(resumeEvents.stream().anyMatch(e -> e.eventType() == SseEventType.MCP_TOOL_RESULT));
        assertTrue(resumeEvents.stream().anyMatch(e -> e.eventType() == SseEventType.REMEDIATION_VERIFIED));
    }

    @Test
    void opsExecuteNodeRecordsFailureWhenMcpDeniesOrThrows() {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        ApprovalTokenSigner signer = new ApprovalTokenSigner("nexus-dev-32byte-hmac-secret-key-2026!", mapper);
        EventListenerRegistry registry = new EventListenerRegistry();
        List<IncidentEvent> captured = new ArrayList<>();
        registry.register("inc_ops_fail", captured::add);

        OpsMcpClient failingOps = Mockito.mock(OpsMcpClient.class);
        when(failingOps.executeTool(anyString(), anyMap(), anyString()))
                .thenThrow(new RuntimeException("Connection refused to mcp-ops-server:8095"));

        OpsExecuteNode node = new OpsExecuteNode(failingOps, signer, registry);
        com.alibaba.cloud.ai.graph.OverAllState state = new com.alibaba.cloud.ai.graph.OverAllState(Map.of(
                "threadId", "inc_ops_fail",
                "approvalTicket", new ApprovalTicket(
                        1L, "inc_ops_fail", "mcp-ops-server", "apply_endpoint_rate_limit",
                        Map.of("endpoint", "/api/orders/search"),
                        Map.of("endpoint", "/api/orders/search", "qpsLimit", 100),
                        ApprovalDecisionStatus.APPROVED, "ops-admin", "ok", "signed-token", Instant.now())
        ));

        Map<String, Object> out = node.apply(state);
        OpsExecutionResult res = (OpsExecutionResult) out.get("opsExecutionResult");
        assertNotNull(res);
        assertFalse(res.success());
        assertTrue(res.errorMessage().contains("Connection refused"));
        assertTrue(captured.stream().anyMatch(e ->
                e.eventType() == SseEventType.MCP_TOOL_RESULT && "FAILED".equals(e.status())));
    }

    @Test
    void approvalTokenSignerNormalizesDefaultsAndProducesValidHmac() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        String secret = "nexus-dev-32byte-hmac-secret-key-2026!";
        ApprovalTokenSigner signer = new ApprovalTokenSigner(secret, mapper);

        // Should clamp qpsLimit=9999 -> 5000, default durationSeconds=600, strip _approvalToken
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("endpoint", "/api/orders/search");
        raw.put("qpsLimit", 9999);
        raw.put("reason", "protect DB");
        raw.put("_approvalToken", "stale-token");

        Map<String, Object> normalized = signer.normalizeBusinessParams("apply_endpoint_rate_limit", raw);
        assertEquals("target-demo-service", normalized.get("targetService"));
        assertEquals(5000, normalized.get("qpsLimit"));
        assertEquals(600, normalized.get("durationSeconds"));
        assertFalse(normalized.containsKey("_approvalToken"));

        String token = signer.signToken("inc_tok_1", "apply_endpoint_rate_limit", normalized, Duration.ofSeconds(60));
        String[] parts = token.split("\\.");
        assertEquals(2, parts.length);

        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] expectedSig = mac.doFinal(parts[0].getBytes(StandardCharsets.UTF_8));
        byte[] providedSig = Base64.getUrlDecoder().decode(parts[1]);
        assertTrue(MessageDigest.isEqual(expectedSig, providedSig));

        ApprovalTokenSigner.TokenPayload payload = mapper.readValue(
                Base64.getUrlDecoder().decode(parts[0]), ApprovalTokenSigner.TokenPayload.class);
        assertEquals("inc_tok_1", payload.threadId());
        assertEquals("apply_endpoint_rate_limit", payload.toolName());
        assertEquals(signer.computeParamsHash(normalized), payload.paramsHash());
    }

    @Test
    void approvalLockEnforcesSetNxAndOwnerRelease() {
        Map<String, String> store = new ConcurrentHashMap<>();
        StringRedisTemplate redis = mockRedisTemplate(store);
        RedisApprovalLockService lockService = new RedisApprovalLockService(redis);

        String req1 = lockService.tryAcquire("inc_lock_1");
        assertNotNull(req1);
        assertNull(lockService.tryAcquire("inc_lock_1"), "Second concurrent acquire must fail");

        lockService.release("inc_lock_1", "wrong-owner");
        assertNull(lockService.tryAcquire("inc_lock_1"), "Wrong owner must not release lock");

        lockService.release("inc_lock_1", req1);
        assertNotNull(lockService.tryAcquire("inc_lock_1"), "Owner release allows re-acquire");
    }

    @SuppressWarnings("unchecked")
    private static StringRedisTemplate mockRedisTemplate(Map<String, String> backingMap) {
        StringRedisTemplate template = Mockito.mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = Mockito.mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(ops);

        when(ops.get(anyString())).thenAnswer(inv -> backingMap.get(inv.getArgument(0)));
        Mockito.doAnswer(inv -> {
            backingMap.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(ops).set(anyString(), anyString(), any(Duration.class));
        when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(inv -> backingMap.putIfAbsent(inv.getArgument(0), inv.getArgument(1)) == null);
        when(template.delete(anyString())).thenAnswer(inv -> backingMap.remove(inv.getArgument(0)) != null);
        when(template.execute(any(RedisScript.class), anyList(), any())).thenAnswer(inv -> {
            List<String> keys = inv.getArgument(1);
            String expectedOwner = String.valueOf(inv.getArgument(2));
            String key = keys.get(0);
            if (expectedOwner.equals(backingMap.get(key))) {
                backingMap.remove(key);
                return 1L;
            }
            return 0L;
        });
        return template;
    }

    private static ChatModel stubFastModel() {
        return prompt -> {
            String sys = prompt.getInstructions().get(0).getText();
            boolean hasToolResponse = prompt.getInstructions().stream().anyMatch(m -> m instanceof ToolResponseMessage);
            if (sys.contains("Triage Router Agent")) {
                return textResponse("""
                        {
                          "severity": "P0",
                          "targetService": "target-demo-service",
                          "suspectEndpoints": ["/api/orders/checkout"],
                          "activeAgents": ["LOG", "GIT"],
                          "hypothesis": "近期促销提交引发空指针"
                        }
                        """, 100);
            }
            if (sys.contains("LogAgentNode")) {
                if (!hasToolResponse) {
                    return toolCallResponse("c1", "query_error_logs", "{\"service\":\"target-demo-service\"}", 50);
                }
                return textResponse("""
                        {
                          "source": "LOG",
                          "agentName": "LogAgentNode",
                          "anomalyDetected": true,
                          "confidence": 0.95,
                          "firstAnomalyTime": "2026-12-17T13:30:00Z",
                          "headline": "checkout NPE",
                          "keyFindings": ["NPE at line 48"],
                          "rawSnippetSummary": "NullPointerException"
                        }
                        """, 80);
            }
            if (sys.contains("GitAgentNode")) {
                if (!hasToolResponse) {
                    return toolCallResponse("c2", "blame_source_lines", "{\"filePath\":\"PromoPriceCalculator.java\"}", 50);
                }
                return textResponse("""
                        {
                          "source": "GIT",
                          "agentName": "GitAgentNode",
                          "anomalyDetected": true,
                          "confidence": 0.9,
                          "firstAnomalyTime": "2026-12-17T13:15:00Z",
                          "headline": "charlie-dev commit",
                          "keyFindings": ["unwrapped coupon"],
                          "rawSnippetSummary": "coupon.getDiscountRate()"
                        }
                        """, 80);
            }
            throw new AssertionError("Unexpected fast model call: " + sys);
        };
    }

    private static ChatModel stubReasoningModel() {
        return prompt -> textResponse("""
                {
                  "rootCauseCategory": "CODE_BUG_COMMIT",
                  "summaryTitle": "促销 V2 开关空指针崩溃",
                  "rootCauseDetail": "charlie-dev 提交未对 null 优惠券判空导致 checkout 崩溃。",
                  "overallConfidence": 0.95,
                  "affectedService": "target-demo-service",
                  "alignedTimeline": [
                    {"timestamp":"2026-12-17T13:15:00Z","source":"GIT","description":"提交代码"},
                    {"timestamp":"2026-12-17T13:30:00Z","source":"LOG","description":"checkout 报错"}
                  ],
                  "manualAdviceList": ["修复 PromoPriceCalculator.java:48 判空逻辑"],
                  "requiresHighRiskAction": true,
                  "proposedAction": {
                    "mcpServer": "mcp-ops-server",
                    "toolName": "rollback_runtime_config",
                    "toolArgs": {"targetService":"target-demo-service","configKey":"order.promo.v2.enabled","rollbackValue":"false","reason":"回滚故障开关"},
                    "riskLevel": "HIGH_RISK_WRITE",
                    "impactSummary": "关闭 V2 促销开关"
                  }
                }
                """, 200);
    }

    private static ToolCallback mockTool(String name, java.util.function.Function<String, String> handler) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name(name).description(name).inputSchema("{\"type\":\"object\"}").build();
            }

            @Override
            public String call(String toolInput) {
                return handler.apply(toolInput);
            }
        };
    }

    private static ChatResponse textResponse(String content, int totalTokens) {
        ChatResponseMetadata meta = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(totalTokens / 2, totalTokens - totalTokens / 2, totalTokens))
                .build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))), meta);
    }

    private static ChatResponse toolCallResponse(String id, String toolName, String argsJson, int totalTokens) {
        AssistantMessage.ToolCall tc = new AssistantMessage.ToolCall(id, "function", toolName, argsJson);
        AssistantMessage msg = new AssistantMessage("", Map.of(), List.of(tc));
        ChatResponseMetadata meta = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(totalTokens / 2, totalTokens - totalTokens / 2, totalTokens))
                .build();
        return new ChatResponse(List.of(new Generation(msg)), meta);
    }
}
