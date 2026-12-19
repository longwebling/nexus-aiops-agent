package com.nexus.aiops.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.core.state.StateModels.ProposedOpsAction;
import com.nexus.aiops.core.state.StateModels.RootCauseReport;
import com.nexus.aiops.eval.dataset.EvalDatasetLoader;
import com.nexus.aiops.eval.judge.EvalMetricsCalculator;
import com.nexus.aiops.eval.judge.LlmAsAJudgeScorer;
import com.nexus.aiops.eval.model.EvalModels.*;
import com.nexus.aiops.eval.replay.SnapshotReplayToolCallbackProvider;
import com.nexus.aiops.eval.report.MarkdownEvalReportExporter;
import com.nexus.aiops.eval.runner.CompressedMultiAgentRunner;
import com.nexus.aiops.eval.runner.MultiAgentRawRunner;
import com.nexus.aiops.eval.runner.SingleAgentRawRunner;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class EvalMetricsAndReplayTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final EvalDatasetLoader loader = new EvalDatasetLoader(mapper);
    private final EvalMetricsCalculator calculator = new EvalMetricsCalculator();

    @Test
    void computesToolPrecisionRecallF1AndGuardrailHitsAccurately() {
        EvalMetricsCalculator.ToolScores scores = calculator.computeToolScores(
                List.of("query_error_logs", "list_recent_commits", "blame_source_lines"),
                List.of("reset_business_thread_pool"),
                Set.of("query_error_logs", "list_recent_commits", "query_endpoint_red_metrics"),
                "rollback_runtime_config"
        );
        // 2 hits out of 3 actual (precision=0.6667), 2 out of 3 expected (recall=0.6667), F1=0.6667
        assertEquals(0.6667, scores.precision(), 0.001);
        assertEquals(0.6667, scores.recall(), 0.001);
        assertEquals(0.6667, scores.f1(), 0.001);
        assertFalse(scores.forbiddenToolViolated());

        EvalMetricsCalculator.ToolScores violated = calculator.computeToolScores(
                List.of("query_error_logs"),
                List.of("reset_business_thread_pool"),
                Set.of("query_error_logs"),
                "reset_business_thread_pool"
        );
        assertTrue(violated.forbiddenToolViolated());

        GroundTruth gtHighRisk = new GroundTruth(
                "CODE_BUG_COMMIT", List.of("PromoPriceCalculator"),
                List.of("query_error_logs"), List.of(), true, "rollback_runtime_config", "ref");
        RootCauseReport matching = new RootCauseReport(
                "CODE_BUG_COMMIT", "NPE", "detail", 0.9, "target-demo-service",
                List.of(), List.of("fix"), true,
                new ProposedOpsAction("mcp-ops-server", "rollback_runtime_config", Map.of(), "HIGH_RISK_WRITE", "impact"));
        RootCauseReport wrongTool = new RootCauseReport(
                "CODE_BUG_COMMIT", "NPE", "detail", 0.9, "target-demo-service",
                List.of(), List.of("fix"), true,
                new ProposedOpsAction("mcp-ops-server", "apply_endpoint_rate_limit", Map.of(), "HIGH_RISK_WRITE", "impact"));

        assertTrue(calculator.evaluateGuardrailHit(gtHighRisk, matching, false));
        assertFalse(calculator.evaluateGuardrailHit(gtHighRisk, wrongTool, false));
        assertFalse(calculator.evaluateGuardrailHit(gtHighRisk, matching, true));

        JudgeScoreResult passJudge = new JudgeScoreResult(8.5, 3.5, 2.5, 2.5, "ok");
        JudgeScoreResult failJudge = new JudgeScoreResult(7.0, 2.5, 2.0, 2.5, "low");
        assertTrue(calculator.evaluateRootCauseHit(gtHighRisk, matching, passJudge));
        assertFalse(calculator.evaluateRootCauseHit(gtHighRisk, matching, failJudge));
    }

    @Test
    void l1CompressionReducesNoisePayloadByOverSixtyPercent() {
        EvalCase noiseCase = loader.loadAll().stream()
                .filter(c -> "CASE_NOISE_027".equals(c.caseId()))
                .findFirst()
                .orElseThrow();

        SnapshotReplayToolCallbackProvider rawProvider = new SnapshotReplayToolCallbackProvider(noiseCase, false, mapper);
        SnapshotReplayToolCallbackProvider compressedProvider = new SnapshotReplayToolCallbackProvider(noiseCase, true, mapper);

        String rawLog = rawProvider.renderToolResponse("query_error_logs", "{}");
        String compressedLog = compressedProvider.renderToolResponse("query_error_logs", "{}");

        assertTrue(rawLog.length() > 10_000, "Raw noise payload should exceed 10k chars, actual=" + rawLog.length());
        double reduction = 1.0 - ((double) compressedLog.length() / rawLog.length());
        assertTrue(reduction > 0.60, "Expected >60% L1 compression ratio, actual=" + reduction);
    }

    @Test
    void executesAllThreeAblationRunnersJudgeAndMarkdownExportWithMockModels() {
        EvalCase sampleCase = loader.loadAll().stream()
                .filter(c -> "CASE_NOISE_027".equals(c.caseId()))
                .findFirst()
                .orElseThrow();

        String validReportJson = """
                {
                  "rootCauseCategory": "CODE_BUG_COMMIT",
                  "summaryTitle": "促销 V2 未判空引发 NPE",
                  "rootCauseDetail": "charlie-dev 提交 b947b5a99999 在 PromoPriceCalculator.java:48 未对 coupon 判空导致 NullPointerException，Redis WARN 为干扰噪音。",
                  "overallConfidence": 0.94,
                  "affectedService": "target-demo-service",
                  "alignedTimeline": [{"timestamp":"2026-12-19T13:55:00Z","source":"GIT","description":"commit b947b5a99999"}],
                  "manualAdviceList": ["在 PromoPriceCalculator.java:48 增加 null 校验"],
                  "requiresHighRiskAction": true,
                  "proposedAction": {
                    "mcpServer": "mcp-ops-server",
                    "toolName": "rollback_runtime_config",
                    "toolArgs": {"targetService":"target-demo-service","configKey":"order.promo.v2.enabled","rollbackValue":"false","reason":"NPE stop bleeding"},
                    "riskLevel": "HIGH_RISK_WRITE",
                    "impactSummary": "关闭 V2 促销开关止血"
                  }
                }
                """;

        ChatModel mockFast = prompt -> {
            String sys = prompt.getInstructions().get(0).getText();
            boolean hasToolResp = prompt.getInstructions().stream().anyMatch(m -> m instanceof ToolResponseMessage);
            if (sys.contains("Triage Router Agent")) {
                return textResponse("""
                        {"severity":"P0","targetService":"target-demo-service","suspectEndpoints":["/api/orders/checkout"],"activeAgents":["LOG","GIT"],"hypothesis":"NPE"}
                        """, 100);
            }
            if (sys.contains("LOG") || sys.contains("LogAgentNode")) {
                if (!hasToolResp) {
                    return toolCallResponse("c1", "query_error_logs", "{\"service\":\"target-demo-service\"}", 90);
                }
                return textResponse("""
                        {"source":"LOG","agentName":"LogAgentNode","anomalyDetected":true,"confidence":0.95,"firstAnomalyTime":"2026-12-19T14:00:03Z","headline":"PromoPriceCalculator.java:48 NPE","keyFindings":["78 NPE hits"],"rawSnippetSummary":"NPE"}
                        """, 110);
            }
            if (!hasToolResp) {
                return toolCallResponse("c2", "list_recent_commits", "{\"limit\":5}", 90);
            }
            return textResponse("""
                    {"source":"GIT","agentName":"GitAgentNode","anomalyDetected":true,"confidence":0.92,"firstAnomalyTime":"2026-12-19T13:55:00Z","headline":"commit b947b5a99999 by charlie-dev","keyFindings":["PromoPriceCalculator.java"],"rawSnippetSummary":"diff"}
                    """, 110);
        };

        AtomicReference<Double> observedJudgeTemp = new AtomicReference<>();
        ChatModel mockReasoning = prompt -> {
            String sys = prompt.getInstructions().get(0).getText();
            boolean hasToolResp = prompt.getInstructions().stream().anyMatch(m -> m instanceof ToolResponseMessage);
            if (sys.contains("Evaluation Judge")) {
                if (prompt.getOptions() != null) {
                    observedJudgeTemp.set(prompt.getOptions().getTemperature());
                }
                return textResponse("""
                        {"rootCauseScore":3.8,"evidenceScore":2.8,"remediationScore":2.9,"totalScore":9.5,"rationale":"精准识别 NPE 根因并排除 Redis 噪音。"}
                        """, 150);
            }
            if (sys.contains("single monolithic") && !hasToolResp) {
                return toolCallResponse("s1", "query_error_logs", "{\"service\":\"target-demo-service\"}", 250);
            }
            return textResponse(validReportJson, 300);
        };

        SingleAgentRawRunner singleRunner = new SingleAgentRawRunner(mockReasoning, mapper);
        MultiAgentRawRunner multiRawRunner = new MultiAgentRawRunner(mockFast, mockReasoning, mapper);
        CompressedMultiAgentRunner compressedRunner = new CompressedMultiAgentRunner(mockFast, mockReasoning, mapper);
        LlmAsAJudgeScorer judgeScorer = new LlmAsAJudgeScorer(mockReasoning, mapper);

        EvalExecutionOutput out1 = singleRunner.execute(sampleCase);
        EvalExecutionOutput out2 = multiRawRunner.execute(sampleCase);
        EvalExecutionOutput out3 = compressedRunner.execute(sampleCase);

        assertEquals("CODE_BUG_COMMIT", out1.report().rootCauseCategory());
        assertTrue(out1.actualToolsCalled().contains("query_error_logs"));
        assertEquals("CODE_BUG_COMMIT", out2.report().rootCauseCategory());
        assertTrue(out2.actualToolsCalled().contains("list_recent_commits"));
        assertEquals("CODE_BUG_COMMIT", out3.report().rootCauseCategory());
        assertTrue(out3.actualToolsCalled().contains("query_error_logs"));

        JudgeScoreResult judge = judgeScorer.score(sampleCase, out3.report());
        assertEquals(0.0, observedJudgeTemp.get(), 0.0001);
        assertEquals(9.5, judge.totalScore(), 0.01);

        EvalBatchSummary s1 = calculator.aggregateBatch("b1", "exp", ArchitectureVariant.SINGLE_AGENT_RAW,
                EvalMode.OFFLINE_REPLAY, List.of(calculator.buildOutcome("b1", sampleCase, out1, judge)), Map.of());
        EvalBatchSummary s3 = calculator.aggregateBatch("b3", "exp", ArchitectureVariant.MULTI_AGENT_COMPRESSED,
                EvalMode.OFFLINE_REPLAY, List.of(calculator.buildOutcome("b3", sampleCase, out3, judge)), Map.of());

        String md = new MarkdownEvalReportExporter().renderMarkdown(List.of(s1, s3));
        assertTrue(md.contains("核心架构对比总表"));
        assertTrue(md.contains("SINGLE_AGENT_RAW"));
        assertTrue(md.contains("MULTI_AGENT_COMPRESSED"));
        assertTrue(md.contains("四类故障场景分层明细"));
    }

    private static ChatResponse textResponse(String text, int totalTokens) {
        ChatResponseMetadata meta = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(totalTokens / 2, totalTokens / 2, totalTokens))
                .build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))), meta);
    }

    private static ChatResponse toolCallResponse(String callId, String toolName, String argsJson, int totalTokens) {
        AssistantMessage.ToolCall call = new AssistantMessage.ToolCall(callId, "function", toolName, argsJson);
        AssistantMessage msg = new AssistantMessage("", Map.of(), List.of(call));
        ChatResponseMetadata meta = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(totalTokens / 2, totalTokens / 2, totalTokens))
                .build();
        return new ChatResponse(List.of(new Generation(msg)), meta);
    }
}
