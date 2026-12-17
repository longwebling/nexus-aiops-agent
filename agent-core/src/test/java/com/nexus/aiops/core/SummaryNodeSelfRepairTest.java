package com.nexus.aiops.core;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.core.context.RootCauseSchemaValidator;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.nodes.SummaryNode;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.StateModels.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SummaryNodeSelfRepairTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void repairsHallucinatedToolNameAndInvalidBoundsWithinTwoRetriesAndAccumulatesTokens() {
        String threadId = "inc_repair_001";
        EventListenerRegistry registry = new EventListenerRegistry();
        List<IncidentEvent> events = new CopyOnWriteArrayList<>();
        registry.register(threadId, events::add);

        AtomicInteger callCount = new AtomicInteger(0);
        List<Prompt> capturedPrompts = new CopyOnWriteArrayList<>();

        ChatModel repairingModel = prompt -> {
            capturedPrompts.add(prompt);
            int attempt = callCount.getAndIncrement();
            return switch (attempt) {
                // Attempt 0: hallucinated ops tool name
                case 0 -> textResponse("""
                        {
                          "rootCauseCategory": "THREAD_POOL_EXHAUSTION",
                          "summaryTitle": "异步履约线程池耗尽",
                          "rootCauseDetail": "order-fulfill-pool 队列被打满",
                          "overallConfidence": 0.91,
                          "affectedService": "target-demo-service",
                          "alignedTimeline": [{"timestamp":"2026-12-17T10:00:00Z","source":"METRICS","description":"队列打满"}],
                          "manualAdviceList": ["缩短下游物流超时配置"],
                          "requiresHighRiskAction": true,
                          "proposedAction": {
                            "mcpServer": "mcp-ops-server",
                            "toolName": "restart_kubernetes_pod",
                            "toolArgs": {"targetService":"target-demo-service"},
                            "riskLevel": "HIGH_RISK_WRITE",
                            "impactSummary": "重启 Pod"
                          }
                        }
                        """, 200);
                // Attempt 1: valid tool name, but newMaxPoolSize out of bounds (999 > 128)
                case 1 -> textResponse("""
                        {
                          "rootCauseCategory": "THREAD_POOL_EXHAUSTION",
                          "summaryTitle": "异步履约线程池耗尽",
                          "rootCauseDetail": "order-fulfill-pool 队列被打满",
                          "overallConfidence": 0.91,
                          "affectedService": "target-demo-service",
                          "alignedTimeline": [{"timestamp":"2026-12-17T10:00:00Z","source":"METRICS","description":"队列打满"}],
                          "manualAdviceList": ["缩短下游物流超时配置"],
                          "requiresHighRiskAction": true,
                          "proposedAction": {
                            "mcpServer": "mcp-ops-server",
                            "toolName": "reset_business_thread_pool",
                            "toolArgs": {
                              "targetService": "target-demo-service",
                              "poolName": "order-fulfill-pool",
                              "newMaxPoolSize": 999,
                              "reason": "扩容线程池"
                            },
                            "riskLevel": "HIGH_RISK_WRITE",
                            "impactSummary": "扩容至 999"
                          }
                        }
                        """, 180);
                // Attempt 2: completely valid
                default -> textResponse("""
                        {
                          "rootCauseCategory": "THREAD_POOL_EXHAUSTION",
                          "summaryTitle": "异步履约线程池耗尽",
                          "rootCauseDetail": "下游物流超时导致 order-fulfill-pool 队列打满并触发拒绝异常",
                          "overallConfidence": 0.94,
                          "affectedService": "target-demo-service",
                          "alignedTimeline": [{"timestamp":"2026-12-17T10:00:00Z","source":"METRICS","description":"队列打满"}],
                          "manualAdviceList": ["为下游物流客户端配置 1200ms 短超时与熔断"],
                          "requiresHighRiskAction": true,
                          "proposedAction": {
                            "mcpServer": "mcp-ops-server",
                            "toolName": "reset_business_thread_pool",
                            "toolArgs": {
                              "targetService": "target-demo-service",
                              "poolName": "order-fulfill-pool",
                              "newMaxPoolSize": 16,
                              "downstreamTimeoutMs": 1200,
                              "purgeQueuedTasks": true,
                              "reason": "扩容并清理超时阻塞队列"
                            },
                            "riskLevel": "HIGH_RISK_WRITE",
                            "impactSummary": "扩容线程池至 16 并清空积压任务"
                          }
                        }
                        """, 170);
            };
        };

        SummaryNode summaryNode = new SummaryNode(repairingModel, mapper, registry);
        OverAllState state = buildTestState(threadId, 100);

        Map<String, Object> result = summaryNode.apply(state);

        assertEquals(3, callCount.get(), "Should succeed on 2nd retry (3rd total call)");
        assertEquals(100 + 200 + 180 + 170, result.get(GraphStateKeys.TOTAL_TOKENS_USED),
                "Tokens must accumulate across initial attempt + all repair retries");

        RootCauseReport report = (RootCauseReport) result.get(GraphStateKeys.ROOT_CAUSE_REPORT);
        assertNotNull(report);
        assertEquals("THREAD_POOL_EXHAUSTION", report.rootCauseCategory());
        assertTrue(report.requiresHighRiskAction());
        assertEquals("reset_business_thread_pool", report.proposedAction().toolName());

        // Verify strict alternating message roles (System, User, Assistant, User, Assistant, User)
        List<Message> finalInstructions = capturedPrompts.get(2).getInstructions();
        assertEquals(6, finalInstructions.size());
        assertInstanceOf(SystemMessage.class, finalInstructions.get(0));
        assertInstanceOf(UserMessage.class, finalInstructions.get(1));
        assertInstanceOf(AssistantMessage.class, finalInstructions.get(2));
        assertInstanceOf(UserMessage.class, finalInstructions.get(3));
        assertInstanceOf(AssistantMessage.class, finalInstructions.get(4));
        assertInstanceOf(UserMessage.class, finalInstructions.get(5));
        assertTrue(finalInstructions.get(3).getText().contains("proposedAction.toolName"));
        assertTrue(finalInstructions.get(5).getText().contains("proposedAction.toolArgs.newMaxPoolSize"));

        // Verify VALIDATION_RETRY events emitted
        long retryEvents = events.stream()
                .filter(e -> "SummaryNode".equals(e.agentName()) && "VALIDATION_RETRY".equals(e.status()))
                .count();
        assertEquals(2, retryEvents);
    }

    @Test
    void triggersGracefulFallbackAfterThreeConsecutiveInvalidOutputsPreservingEvidence() {
        String threadId = "inc_fallback_001";
        EventListenerRegistry registry = new EventListenerRegistry();
        List<IncidentEvent> events = new CopyOnWriteArrayList<>();
        registry.register(threadId, events::add);

        AtomicInteger callCount = new AtomicInteger(0);
        ChatModel brokenModel = prompt -> {
            callCount.incrementAndGet();
            return textResponse("NOT_VALID_JSON_AT_ALL_" + callCount.get(), 110);
        };

        SummaryNode summaryNode = new SummaryNode(brokenModel, mapper, registry);
        OverAllState state = buildTestState(threadId, 50);

        Map<String, Object> result = summaryNode.apply(state);

        assertEquals(3, callCount.get(), "Must attempt 1 initial + 2 self-repair retries = 3 total calls");
        assertEquals(50 + 330, result.get(GraphStateKeys.TOTAL_TOKENS_USED));

        RootCauseReport report = (RootCauseReport) result.get(GraphStateKeys.ROOT_CAUSE_REPORT);
        assertNotNull(report);
        assertEquals("UNKNOWN", report.rootCauseCategory());
        assertFalse(report.requiresHighRiskAction(), "Fallback must NEVER authorize high-risk ops actions");
        assertNull(report.proposedAction(), "Fallback proposedAction must be null");
        assertEquals(0.3, report.overallConfidence(), 1e-6);
        assertFalse(report.alignedTimeline().isEmpty(), "Fallback must preserve alignedTimeline from EvidenceBundle");
        assertFalse(report.manualAdviceList().isEmpty(), "Fallback must preserve evidence summaries");
        assertTrue(report.manualAdviceList().stream().anyMatch(s -> s.contains("全表扫描")),
                "Fallback manualAdviceList should preserve specialist evidence headlines");

        long retryEvents = events.stream()
                .filter(e -> "SummaryNode".equals(e.agentName()) && "VALIDATION_RETRY".equals(e.status()))
                .count();
        assertEquals(2, retryEvents);
    }

    @Test
    void schemaValidatorHandlesJacksonNumberCoercionAndWhitelistChecks() {
        RootCauseSchemaValidator validator = new RootCauseSchemaValidator(mapper);

        // Long / Double integral coercion for qpsLimit (500.0) should succeed
        String validRateLimitJson = """
                {
                  "rootCauseCategory": "SLOW_SQL",
                  "summaryTitle": "慢查询触发限流保护",
                  "rootCauseDetail": "t_order 全表扫描导致连接池打满",
                  "overallConfidence": 0.9,
                  "affectedService": "target-demo-service",
                  "alignedTimeline": [],
                  "manualAdviceList": ["为 buyer_phone 添加索引"],
                  "requiresHighRiskAction": true,
                  "proposedAction": {
                    "mcpServer": "mcp-ops-server",
                    "toolName": "apply_endpoint_rate_limit",
                    "toolArgs": {
                      "targetService": "target-demo-service",
                      "endpoint": "/api/orders/search",
                      "qpsLimit": 500.0,
                      "durationSeconds": 600,
                      "reason": "保护数据库连接池"
                    },
                    "riskLevel": "HIGH_RISK_WRITE",
                    "impactSummary": "限制搜索接口 QPS 为 500"
                  }
                }
                """;
        assertTrue(validator.validate(validRateLimitJson).valid());

        // Non-whitelisted configKey should fail
        String badConfigKeyJson = """
                {
                  "rootCauseCategory": "BAD_CONFIG",
                  "summaryTitle": "配置错误",
                  "rootCauseDetail": "错误配置",
                  "overallConfidence": 0.85,
                  "affectedService": "target-demo-service",
                  "alignedTimeline": [],
                  "manualAdviceList": ["回滚配置"],
                  "requiresHighRiskAction": true,
                  "proposedAction": {
                    "mcpServer": "mcp-ops-server",
                    "toolName": "rollback_runtime_config",
                    "toolArgs": {
                      "targetService": "target-demo-service",
                      "configKey": "spring.datasource.password",
                      "rollbackValue": "hacked",
                      "reason": "test"
                    },
                    "riskLevel": "HIGH_RISK_WRITE",
                    "impactSummary": "bad"
                  }
                }
                """;
        RootCauseSchemaValidator.ValidationResult badConfigRes = validator.validate(badConfigKeyJson);
        assertFalse(badConfigRes.valid());
        assertEquals("proposedAction.toolArgs.configKey", badConfigRes.fieldPath());

        // Invalid gateway policyMode should fail
        String badGatewayPolicyJson = """
                {
                  "rootCauseCategory": "LLM_GATEWAY_FAULT",
                  "summaryTitle": "AI网关限流",
                  "rootCauseDetail": "429限流",
                  "overallConfidence": 0.9,
                  "affectedService": "target-demo-service",
                  "alignedTimeline": [],
                  "manualAdviceList": ["切换备用路由"],
                  "requiresHighRiskAction": true,
                  "proposedAction": {
                    "mcpServer": "mcp-ops-server",
                    "toolName": "switch_gateway_degrade_policy",
                    "toolArgs": {
                      "targetService": "target-demo-service",
                      "policyMode": "DROP_ALL_TRAFFIC",
                      "reason": "degrade"
                    },
                    "riskLevel": "HIGH_RISK_WRITE",
                    "impactSummary": "switch"
                  }
                }
                """;
        RootCauseSchemaValidator.ValidationResult badGwRes = validator.validate(badGatewayPolicyJson);
        assertFalse(badGwRes.valid());
        assertEquals("proposedAction.toolArgs.policyMode", badGwRes.fieldPath());
    }

    private static OverAllState buildTestState(String threadId, int prevTokens) {
        Instant now = Instant.parse("2026-12-17T10:00:00Z");
        DiagnosticEvidence sqlEvidence = new DiagnosticEvidence(
                EvidenceSource.SQL, "SqlAgentNode", true, 0.95, now,
                "t_order 出现全表扫描慢查询 (rows=200000)",
                List.of("EXPLAIN type=ALL, rows=200000"),
                "SELECT * FROM t_order WHERE buyer_phone LIKE '%1380'"
        );
        EvidenceBundle bundle = new EvidenceBundle(
                threadId,
                "target-demo-service",
                new IncidentTimeWindow(now.minusSeconds(900), now),
                new TriageDecision("P0", "target-demo-service", List.of("/api/orders/search"),
                        List.of(EvidenceSource.SQL), "疑似慢SQL"),
                List.of(sqlEvidence),
                List.of(new TimelineEvent(now.toString(), "SQL", "t_order 全表扫描"))
        );
        return new OverAllState(Map.of(
                GraphStateKeys.THREAD_ID, threadId,
                GraphStateKeys.RAW_QUERY, "/api/orders/search 延迟飙升",
                GraphStateKeys.MERGED_EVIDENCE_BUNDLE, bundle,
                GraphStateKeys.TOTAL_TOKENS_USED, prevTokens
        ));
    }

    private static ChatResponse textResponse(String content, int totalTokens) {
        ChatResponseMetadata meta = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(totalTokens / 2, totalTokens - totalTokens / 2, totalTokens))
                .build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))), meta);
    }
}
