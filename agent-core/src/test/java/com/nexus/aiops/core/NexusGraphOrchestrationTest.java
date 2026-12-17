package com.nexus.aiops.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.event.SseEventType;
import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.graph.TroubleshootingGraphService;
import com.nexus.aiops.core.mcp.SpecialistToolProvider;
import com.nexus.aiops.core.nodes.*;
import com.nexus.aiops.core.react.SpecialistReActRunner;
import com.nexus.aiops.core.state.StateModels.EvidenceSource;
import com.nexus.aiops.core.state.StateModels.TriggerSource;
import org.junit.jupiter.api.Test;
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

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class NexusGraphOrchestrationTest {

    @Test
    void runsDynamicParallelSubsetFanOutFanInWithExplicitReActAndReducers() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        EventListenerRegistry listenerRegistry = new EventListenerRegistry();

        AtomicInteger sqlToolCalls = new AtomicInteger(0);
        AtomicInteger logToolCalls = new AtomicInteger(0);
        AtomicInteger gitToolCalls = new AtomicInteger(0);

        SpecialistToolProvider stubToolProvider = source -> switch (source) {
            case LOG -> List.of(mockTool("query_error_logs", args -> {
                logToolCalls.incrementAndGet();
                return "{\"summary\":\"NPE at PromoPriceCalculator.java:48 (18 hits)\"}";
            }));
            case GIT -> List.of(mockTool("blame_source_lines", args -> {
                gitToolCalls.incrementAndGet();
                return "{\"summary\":\"line 48 modified by charlie-dev in feat: add v2 vip coupon calc\"}";
            }));
            case SQL -> List.of(mockTool("query_slow_sql_records", args -> {
                sqlToolCalls.incrementAndGet();
                return "{\"summary\":\"no slow sql\"}";
            }));
            case METRICS -> List.of();
        };

        // Controlled fastChatModel handling TriageNode + LogAgentNode + GitAgentNode
        ChatModel stubFastModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                String sys = prompt.getInstructions().get(0).getText();
                boolean hasToolResponse = prompt.getInstructions().stream().anyMatch(m -> m instanceof ToolResponseMessage);

                if (sys.contains("Triage Router Agent")) {
                    return textResponse("""
                            {
                              "severity": "P0",
                              "targetService": "target-demo-service",
                              "suspectEndpoints": ["/api/orders/checkout"],
                              "activeAgents": ["LOG", "GIT"],
                              "hypothesis": "怀疑近期促销代码提交引发空指针"
                            }
                            """, 120);
                }

                if (sys.contains("LogAgentNode")) {
                    if (!hasToolResponse) {
                        return toolCallResponse("call-log-1", "query_error_logs",
                                "{\"service\":\"target-demo-service\",\"keyword\":\"checkout\"}", 100);
                    }
                    return textResponse("""
                            {
                              "source": "LOG",
                              "agentName": "LogAgentNode",
                              "anomalyDetected": true,
                              "confidence": 0.95,
                              "firstAnomalyTime": "2026-12-17T13:30:00Z",
                              "headline": "/api/orders/checkout 密集抛出 PromoPriceCalculator.java:48 NullPointerException",
                              "keyFindings": ["NullPointerException at PromoPriceCalculator.java:48"],
                              "rawSnippetSummary": "NPE on coupon.getDiscountRate()"
                            }
                            """, 150);
                }

                if (sys.contains("GitAgentNode")) {
                    if (!hasToolResponse) {
                        return toolCallResponse("call-git-1", "blame_source_lines",
                                "{\"filePath\":\"src/main/java/com/nexus/aiops/target/service/PromoPriceCalculator.java\",\"startLine\":47,\"endLine\":49}", 110);
                    }
                    return textResponse("""
                            {
                              "source": "GIT",
                              "agentName": "GitAgentNode",
                              "anomalyDetected": true,
                              "confidence": 0.92,
                              "firstAnomalyTime": "2026-12-17T13:15:00Z",
                              "headline": "charlie-dev 近期提交 feat: add v2 vip coupon calc 引入未判空代码",
                              "keyFindings": ["Commit by charlie-dev at line 48"],
                              "rawSnippetSummary": "double rate = coupon.getDiscountRate();"
                            }
                            """, 140);
                }
                throw new AssertionError("Inactive specialist should never call LLM: " + sys);
            }
        };

        ChatModel stubReasoningModel = prompt -> textResponse("""
                {
                  "rootCauseCategory": "CODE_BUG_COMMIT",
                  "summaryTitle": "促销 V2 新提交未判空导致下单接口空指针崩溃",
                  "rootCauseDetail": "charlie-dev 在 13:15 提交的促销逻辑未对 null 优惠券判空，13:30 导致 /api/orders/checkout 在第 48 行持续抛出 NullPointerException。",
                  "overallConfidence": 0.96,
                  "affectedService": "target-demo-service",
                  "alignedTimeline": [
                    {"timestamp":"2026-12-17T13:15:00Z","source":"GIT","description":"提交 v2 vip coupon 代码"},
                    {"timestamp":"2026-12-17T13:30:00Z","source":"LOG","description":"checkout 抛出第 48 行 NPE"}
                  ],
                  "manualAdviceList": ["在 PromoPriceCalculator.java:48 补充 coupon == null 防御校验"],
                  "requiresHighRiskAction": true,
                  "proposedAction": {
                    "mcpServer": "mcp-ops-server",
                    "toolName": "rollback_runtime_config",
                    "toolArgs": {"targetService":"target-demo-service","configKey":"order.promo.v2.enabled","rollbackValue":"false","reason":"回滚故障促销开关"},
                    "riskLevel": "HIGH_RISK_WRITE",
                    "impactSummary": "关闭 V2 促销分支，立即恢复无券用户下单"
                  }
                }
                """, 300);

        SpecialistReActRunner reActRunner = new SpecialistReActRunner(stubFastModel, mapper);
        TroubleshootingGraphService graphService = new TroubleshootingGraphService(
                new TriageNode(stubFastModel, mapper, listenerRegistry),
                new LogAgentNode(stubToolProvider, reActRunner, listenerRegistry),
                new SqlAgentNode(stubToolProvider, reActRunner, listenerRegistry),
                new GitAgentNode(stubToolProvider, reActRunner, listenerRegistry),
                new MetricsAgentNode(stubToolProvider, reActRunner, listenerRegistry),
                new EvidenceMergeNode(listenerRegistry),
                new SummaryNode(stubReasoningModel, mapper, listenerRegistry),
                listenerRegistry
        );

        List<IncidentEvent> events = new CopyOnWriteArrayList<>();
        TroubleshootingGraphService.TroubleshootingRunResult result = graphService.execute(
                new TroubleshootingGraphService.InvestigationCommand(
                        "inc_test_001", TriggerSource.MANUAL, "target-demo-service",
                        "/api/orders/checkout 出现 500 空指针报错", Map.of(), 15),
                events::add
        );

        // Verify dynamic subset short-circuiting
        assertEquals(1, logToolCalls.get());
        assertEquals(1, gitToolCalls.get());
        assertEquals(0, sqlToolCalls.get(), "Inactive SqlAgentNode must short-circuit with 0 calls");

        // Verify concurrent-safe Reducers
        assertEquals(2, result.totalSteps(), "SumKeyStrategy must accumulate steps across parallel branches");
        assertEquals(120 + 100 + 150 + 110 + 140 + 300, result.totalTokens(), "SumKeyStrategy must sum all LLM tokens");
        assertEquals(2, result.calledToolFingerprints().size());

        // Verify timeline alignment (GIT 13:15 before LOG 13:30)
        assertEquals(2, result.evidenceBundle().evidences().size());
        assertEquals("GIT", result.evidenceBundle().alignedTimeline().get(0).source());
        assertEquals("LOG", result.evidenceBundle().alignedTimeline().get(1).source());

        // Verify structured RootCauseReport & proposal (without directly invoking mcp-ops-server)
        assertNotNull(result.rootCauseReport());
        assertEquals("CODE_BUG_COMMIT", result.rootCauseReport().rootCauseCategory());
        assertTrue(result.rootCauseReport().requiresHighRiskAction());
        assertEquals("rollback_runtime_config", result.rootCauseReport().proposedAction().toolName());

        // Verify SSE event lifecycle coverage
        assertTrue(events.stream().anyMatch(e -> e.eventType() == SseEventType.TRIAGE_COMPLETED));
        assertTrue(events.stream().anyMatch(e -> e.eventType() == SseEventType.MCP_TOOL_CALLED));
        assertTrue(events.stream().anyMatch(e -> e.eventType() == SseEventType.MCP_TOOL_RESULT));
        assertTrue(events.stream().anyMatch(e -> e.eventType() == SseEventType.EVIDENCE_MERGED));
    }

    private static ToolCallback mockTool(String name, java.util.function.Function<String, String> handler) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name(name).description("mock " + name).inputSchema("{\"type\":\"object\"}").build();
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
