package com.nexus.aiops.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.core.context.ToolOutputTruncator;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.guardrail.AgentRunGuardrailState;
import com.nexus.aiops.core.guardrail.CanonicalToolFingerprint;
import com.nexus.aiops.core.guardrail.GlobalStepBudgetRegistry;
import com.nexus.aiops.core.react.SpecialistReActRunner;
import com.nexus.aiops.core.react.TracingToolCallback;
import com.nexus.aiops.core.state.StateModels.EvidenceSource;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class GuardrailAndBudgetTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void canonicalHashingMatchesRegardlessOfKeyOrderAndWhitespace() {
        String inputA = "{\"service\":\"target-demo-service\",\"params\":{\"b\":2,\"a\":1},\"tags\":[\"x\",\"y\"]}";
        String inputB = "{\n  \"tags\" : [ \"x\", \"y\" ],\n  \"params\" : { \"a\" : 1, \"b\" : 2 },\n  \"service\" : \"target-demo-service\"\n}";
        String inputDifferentArrayOrder = "{\"service\":\"target-demo-service\",\"params\":{\"a\":1,\"b\":2},\"tags\":[\"y\",\"x\"]}";

        String hashA = CanonicalToolFingerprint.argsSha256(mapper, inputA);
        String hashB = CanonicalToolFingerprint.argsSha256(mapper, inputB);
        String hashDiff = CanonicalToolFingerprint.argsSha256(mapper, inputDifferentArrayOrder);

        assertEquals(64, hashA.length());
        assertEquals(hashA, hashB, "Equivalent JSON with different key order and whitespace must share identical SHA-256");
        assertNotEquals(hashA, hashDiff, "Different array order must yield a different SHA-256");
    }

    @Test
    void duplicateCallsWarnOnSecondAndHardBlockAndExitLoopOnThird() {
        GlobalStepBudgetRegistry registry = new GlobalStepBudgetRegistry();
        AtomicInteger delegateCalls = new AtomicInteger(0);
        AtomicInteger llmTurns = new AtomicInteger(0);
        List<IncidentEvent> events = new CopyOnWriteArrayList<>();

        ToolCallback delegate = mockTool("query_error_logs", args -> {
            delegateCalls.incrementAndGet();
            return "{\"summary\":\"NPE found 5 times\"}";
        });

        // Turn 0: tool call 1 (executes delegate)
        // Turn 1: tool call 2 with reordered/whitespace-different identical args (WARN, skips delegate)
        // Turn 2: tool call 3 with identical args (BLOCKED + loopBreakTriggered -> exits loop!)
        // Turn 3 (if loop didn't exit, would fail): tool-free synthesis returns JSON
        ChatModel stubModel = prompt -> {
            boolean isToolFreeSynthesis = prompt.getInstructions().stream()
                    .anyMatch(m -> m.getText().contains("Do NOT call any more tools"));
            if (isToolFreeSynthesis) {
                return textResponse("""
                        {
                          "source": "LOG",
                          "agentName": "LogAgentNode",
                          "anomalyDetected": true,
                          "confidence": 0.9,
                          "firstAnomalyTime": "2026-12-17T10:00:00Z",
                          "headline": "检测到空指针异常",
                          "keyFindings": ["NPE x5"],
                          "rawSnippetSummary": "NullPointerException"
                        }
                        """, 60);
            }
            int turn = llmTurns.getAndIncrement();
            return switch (turn) {
                case 0 -> toolCallResponse("c1", "query_error_logs",
                        "{\"service\":\"target-demo-service\",\"keyword\":\"NPE\"}", 50);
                case 1 -> toolCallResponse("c2", "query_error_logs",
                        "{ \"keyword\" : \"NPE\" , \"service\" : \"target-demo-service\" }", 50);
                case 2 -> toolCallResponse("c3", "query_error_logs",
                        "{\"service\":  \"target-demo-service\", \"keyword\":\"NPE\"}", 50);
                default -> throw new AssertionError("ReAct loop should have exited on 3rd duplicate call!");
            };
        };

        SpecialistReActRunner runner = new SpecialistReActRunner(stubModel, mapper, registry);
        SpecialistReActRunner.SpecialistRunResult result = runner.run(
                "inc_dup_001", "LogAgentNode", EvidenceSource.LOG, "mcp-log-server",
                "Log specialist", "investigate NPE", List.of(delegate), 4, events::add
        );

        assertEquals(1, delegateCalls.get(), "Only the 1st call should execute delegate; 2nd warns, 3rd hard-blocks");
        assertEquals(1, result.stepsExecuted(), "Duplicate 2nd/3rd calls must not consume per-agent steps");
        assertEquals(1, registry.getCount("inc_dup_001"), "Duplicate 2nd/3rd calls must not consume global budget");
        assertEquals(3, llmTurns.get(), "Loop must break immediately after 3rd duplicate call");

        long duplicateEvents = events.stream()
                .filter(e -> "DUPLICATE_BLOCKED".equals(e.status()))
                .count();
        assertEquals(2, duplicateEvents, "2nd and 3rd calls must emit DUPLICATE_BLOCKED trace events");
        assertTrue(result.evidence().anomalyDetected());
    }

    @Test
    void enforcesPerAgentFourStepCapAcrossSingleTurnMultiToolCallsWithoutStarvingGlobalBudget() {
        GlobalStepBudgetRegistry registry = new GlobalStepBudgetRegistry();
        AtomicInteger delegateCalls = new AtomicInteger(0);
        AtomicInteger llmToolTurns = new AtomicInteger(0);
        List<String> observedToolResponses = new ArrayList<>();

        ToolCallback delegate = mockTool("query_slow_sql_records", args -> {
            int n = delegateCalls.incrementAndGet();
            return "{\"summary\":\"slow query #" + n + "\"}";
        });

        // LLM returns 6 distinct tool calls in a SINGLE turn!
        ChatModel greedyModel = prompt -> {
            boolean isToolFreeSynthesis = prompt.getInstructions().stream()
                    .anyMatch(m -> m.getText().contains("Do NOT call any more tools"));
            if (isToolFreeSynthesis) {
                prompt.getInstructions().stream()
                        .filter(m -> m instanceof ToolResponseMessage)
                        .map(m -> (ToolResponseMessage) m)
                        .flatMap(trm -> trm.getResponses().stream())
                        .forEach(r -> observedToolResponses.add(r.responseData()));

                return textResponse("""
                        {
                          "source": "SQL",
                          "agentName": "SqlAgentNode",
                          "anomalyDetected": true,
                          "confidence": 0.88,
                          "firstAnomalyTime": "2026-12-17T10:05:00Z",
                          "headline": "全表扫描慢查询",
                          "keyFindings": ["type=ALL"],
                          "rawSnippetSummary": "SELECT * FROM t_order"
                        }
                        """, 80);
            }

            int turn = llmToolTurns.getAndIncrement();
            if (turn > 0) {
                throw new AssertionError("Should exit ReAct loop immediately after per-agent cap in turn 0");
            }
            List<AssistantMessage.ToolCall> sixCalls = new ArrayList<>();
            for (int i = 1; i <= 6; i++) {
                sixCalls.add(new AssistantMessage.ToolCall(
                        "call-" + i, "function", "query_slow_sql_records",
                        "{\"limit\":" + i + "}"));
            }
            return multiToolCallResponse(sixCalls, 120);
        };

        SpecialistReActRunner runner = new SpecialistReActRunner(greedyModel, mapper, registry);
        SpecialistReActRunner.SpecialistRunResult result = runner.run(
                "inc_multi_001", "SqlAgentNode", EvidenceSource.SQL, "mcp-mysql-server",
                "SQL specialist", "check slow sql", List.of(delegate), 4, e -> {}
        );

        assertEquals(4, delegateCalls.get(), "At most 4 of the 6 single-turn tool calls may hit delegate");
        assertEquals(4, result.stepsExecuted());
        assertEquals(4, registry.getCount("inc_multi_001"),
                "Blocked calls 5 and 6 must NOT consume sibling specialists' global budget");
        assertEquals(6, observedToolResponses.size());
        assertTrue(observedToolResponses.get(4).startsWith("BLOCKED:"), "5th tool call must be blocked");
        assertTrue(observedToolResponses.get(5).startsWith("BLOCKED:"), "6th tool call must short-circuit as blocked");
    }

    @Test
    void enforcesGlobalSixteenStepCapAcrossMultipleSpecialistsSharingThreadId() {
        GlobalStepBudgetRegistry registry = new GlobalStepBudgetRegistry();
        String threadId = "inc_global_cap_001";

        // Run 4 specialists with 4 distinct tool calls each = 16 global steps consumed
        for (int s = 1; s <= 4; s++) {
            final int specialistIdx = s;
            AtomicInteger calls = new AtomicInteger(0);
            ToolCallback tool = mockTool("probe_tool_" + s, a -> "{\"summary\":\"ok-" + calls.incrementAndGet() + "\"}");

            ChatModel model = prompt -> {
                boolean isSynthesis = prompt.getInstructions().stream()
                        .anyMatch(m -> m.getText().contains("Do NOT call any more tools"));
                if (isSynthesis) {
                    return textResponse("{\"source\":\"METRICS\",\"agentName\":\"Agent" + specialistIdx
                            + "\",\"anomalyDetected\":false,\"confidence\":0.7,\"headline\":\"ok\",\"keyFindings\":[],\"rawSnippetSummary\":\"\"}", 40);
                }
                List<AssistantMessage.ToolCall> fourCalls = new ArrayList<>();
                for (int i = 1; i <= 4; i++) {
                    fourCalls.add(new AssistantMessage.ToolCall(
                            "s" + specialistIdx + "-" + i, "function", "probe_tool_" + specialistIdx,
                            "{\"step\":" + i + "}"));
                }
                return multiToolCallResponse(fourCalls, 60);
            };

            SpecialistReActRunner runner = new SpecialistReActRunner(model, mapper, registry);
            SpecialistReActRunner.SpecialistRunResult res = runner.run(
                    threadId, "Agent" + s, EvidenceSource.METRICS, "mcp-metrics-server",
                    "sys", "user", List.of(tool), 4, e -> {}
            );
            assertEquals(4, res.stepsExecuted());
        }
        assertEquals(16, registry.getCount(threadId));

        // 5th specialist attempts a 17th global step -> must be blocked before hitting delegate!
        AtomicInteger fifthDelegateCalls = new AtomicInteger(0);
        ToolCallback fifthTool = mockTool("query_error_logs", a -> {
            fifthDelegateCalls.incrementAndGet();
            return "{\"summary\":\"should not run\"}";
        });
        AtomicInteger fifthTurns = new AtomicInteger(0);
        List<String> fifthToolResponses = new ArrayList<>();
        ChatModel fifthModel = prompt -> {
            boolean isSynthesis = prompt.getInstructions().stream()
                    .anyMatch(m -> m.getText().contains("Do NOT call any more tools"));
            if (isSynthesis) {
                prompt.getInstructions().stream()
                        .filter(m -> m instanceof ToolResponseMessage)
                        .map(m -> (ToolResponseMessage) m)
                        .flatMap(trm -> trm.getResponses().stream())
                        .forEach(r -> fifthToolResponses.add(r.responseData()));
                return textResponse("{\"source\":\"LOG\",\"agentName\":\"LogAgentNode\",\"anomalyDetected\":false,\"confidence\":0.5,\"headline\":\"budget exhausted\",\"keyFindings\":[\"global cap\"],\"rawSnippetSummary\":\"\"}", 30);
            }
            if (fifthTurns.getAndIncrement() > 0) {
                throw new AssertionError("5th specialist must exit loop immediately after global budget exhaustion");
            }
            return toolCallResponse("c17", "query_error_logs", "{\"service\":\"target-demo-service\"}", 30);
        };

        SpecialistReActRunner fifthRunner = new SpecialistReActRunner(fifthModel, mapper, registry);
        SpecialistReActRunner.SpecialistRunResult fifthRes = fifthRunner.run(
                threadId, "LogAgentNode", EvidenceSource.LOG, "mcp-log-server",
                "sys", "user", List.of(fifthTool), 4, e -> {}
        );

        assertEquals(0, fifthDelegateCalls.get(), "17th global tool call must NOT hit delegate");
        assertEquals(0, fifthRes.stepsExecuted());
        assertEquals(16, registry.getCount(threadId), "Global count must stay capped at 16");
        assertEquals(1, fifthToolResponses.size());
        assertTrue(fifthToolResponses.get(0).startsWith("BLOCKED: Tool step budget exceeded"));
    }

    @Test
    void consecutiveToolErrorsTriggerLoopBreakAndOutputTruncatorEnforces4000CharCap() {
        // 1. Consecutive tool errors >= 2 trigger loop break
        GlobalStepBudgetRegistry registry = new GlobalStepBudgetRegistry();
        AgentRunGuardrailState state = new AgentRunGuardrailState("inc_err", 4, 16, registry);
        AtomicInteger stepCounter = new AtomicInteger(0);
        Set<String> fps = ConcurrentHashMap.newKeySet();

        ToolCallback failingTool = mockTool("broken_tool", args -> {
            throw new IllegalStateException("connection refused");
        });
        TracingToolCallback traced = new TracingToolCallback(
                failingTool, "inc_err", "LogAgentNode", "mcp-log-server",
                stepCounter, fps, e -> {}, mapper, state);

        String r1 = traced.call("{\"attempt\":1}");
        assertFalse(state.isLoopBreakTriggered(), "1st error should not yet trigger loop break");
        assertTrue(r1.contains("connection refused"));

        String r2 = traced.call("{\"attempt\":2}");
        assertTrue(state.isLoopBreakTriggered(), "2nd consecutive error must trigger loop break");
        assertTrue(r2.contains("connection refused"));

        String r3 = traced.call("{\"attempt\":3}");
        assertTrue(r3.startsWith("BLOCKED: Loop break triggered"), "Subsequent calls must short-circuit");
        assertEquals(2, stepCounter.get());

        // 2. L2 ToolOutputTruncator check
        String huge = "A".repeat(3000) + "B".repeat(2000);
        ToolOutputTruncator.TruncationResult truncated = ToolOutputTruncator.truncate(huge);
        assertTrue(truncated.truncated());
        assertEquals(5000, truncated.originalLength());
        assertTrue(truncated.content().startsWith("A".repeat(2800)));
        assertTrue(truncated.content().contains("...[TRUNCATED total=5000 chars]..."));
        assertTrue(truncated.content().endsWith("B".repeat(800)));
    }

    private static ToolCallback mockTool(String name, java.util.function.Function<String, String> handler) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder()
                        .name(name)
                        .description("mock " + name)
                        .inputSchema("{\"type\":\"object\"}")
                        .build();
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
        return multiToolCallResponse(List.of(tc), totalTokens);
    }

    private static ChatResponse multiToolCallResponse(List<AssistantMessage.ToolCall> toolCalls, int totalTokens) {
        AssistantMessage msg = new AssistantMessage("", Map.of(), toolCalls);
        ChatResponseMetadata meta = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(totalTokens / 2, totalTokens - totalTokens / 2, totalTokens))
                .build();
        return new ChatResponse(List.of(new Generation(msg)), meta);
    }
}
