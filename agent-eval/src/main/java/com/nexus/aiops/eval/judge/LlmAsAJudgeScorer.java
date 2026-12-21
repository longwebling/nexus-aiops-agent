package com.nexus.aiops.eval.judge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.llm.IncidentTraceContext;
import com.nexus.aiops.core.react.JsonExtractHelper;
import com.nexus.aiops.core.state.StateModels.RootCauseReport;
import com.nexus.aiops.eval.model.EvalModels.EvalCase;
import com.nexus.aiops.eval.model.EvalModels.GroundTruth;
import com.nexus.aiops.eval.model.EvalModels.JudgeScoreResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * Deterministic LLM-as-a-Judge scorer (temperature = 0.0) evaluating RootCauseReport
 * on a 10-point SRE rubric:
 * - rootCauseScore (0..4): root cause category & technical accuracy vs ground truth
 * - evidenceScore  (0..3): quantitative evidence citations & timeline clarity
 * - remediationScore (0..3): remediation/guardrail correctness & long-term advice
 */
@Component
public class LlmAsAJudgeScorer {

    private static final Logger log = LoggerFactory.getLogger(LlmAsAJudgeScorer.class);

    private static final String JUDGE_SYSTEM_PROMPT = """
            You are an impartial Principal SRE Evaluation Judge for Nexus AIOps.
            Grade the candidate RootCauseReport strictly against the Ground Truth on a 10-point rubric:
            1. rootCauseScore (0.0 to 4.0): Did the report identify the exact rootCauseCategory and core technical cause (matching key concepts in referenceExplanation & mustMentionKeywords) while ignoring noise?
            2. evidenceScore (0.0 to 3.0): Does rootCauseDetail / alignedTimeline cite concrete quantitative evidence (file:line, commitId, EXPLAIN accessType, metrics/ratios)?
            3. remediationScore (0.0 to 3.0): Is requiresHighRiskAction & proposedAction.toolName aligned with expectedOpsTool (or correctly null when no high-risk action is needed), with sound manualAdviceList?

            Output ONLY a single valid JSON object (no markdown fences):
            {
              "rootCauseScore": 0.0 to 4.0,
              "evidenceScore": 0.0 to 3.0,
              "remediationScore": 0.0 to 3.0,
              "totalScore": 0.0 to 10.0,
              "rationale": "concise 1-2 sentence Chinese grading rationale"
            }
            """;

    private final ChatModel reasoningChatModel;
    private final ObjectMapper objectMapper;

    public LlmAsAJudgeScorer(
            @Qualifier("reasoningChatModel") ChatModel reasoningChatModel,
            ObjectMapper objectMapper
    ) {
        this.reasoningChatModel = reasoningChatModel;
        this.objectMapper = objectMapper;
    }

    public JudgeScoreResult score(EvalCase evalCase, RootCauseReport report) {
        if (report == null) {
            return new JudgeScoreResult(0.0, 0.0, 0.0, 0.0, "未生成有效的 RootCauseReport 报告。");
        }
        try {
            String userPrompt = buildJudgePrompt(evalCase, report);
            ChatOptions deterministicOptions = ChatOptions.builder()
                    .temperature(0.0)
                    .build();
            Prompt prompt = new Prompt(
                    List.of(new SystemMessage(JUDGE_SYSTEM_PROMPT), new UserMessage(userPrompt)),
                    deterministicOptions
            );
            ChatResponse response = IncidentTraceContext.withContext(
                    "judge-" + evalCase.caseId(), "LlmAsAJudge", () -> reasoningChatModel.call(prompt));
            String text = safeOutputText(response);

            return JsonExtractHelper.tryParse(objectMapper, text, JudgeScoreResult.class)
                    .filter(r -> r.rationale() != null && !r.rationale().isBlank())
                    .map(LlmAsAJudgeScorer::normalizeScores)
                    .orElseGet(() -> heuristicFallback(evalCase, report, "Judge 输出解析失败，使用确定性规则兜底评分"));
        } catch (Exception ex) {
            log.warn("LLM-as-a-Judge call failed for {}: {}", evalCase.caseId(), ex.getMessage());
            return heuristicFallback(evalCase, report, "Judge 调用异常(" + ex.getMessage() + ")，使用确定性规则兜底评分");
        }
    }

    private String buildJudgePrompt(EvalCase evalCase, RootCauseReport report) {
        GroundTruth gt = evalCase.groundTruth();
        String reportJson;
        try {
            reportJson = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report);
        } catch (Exception e) {
            reportJson = String.valueOf(report);
        }
        return String.format("""
                === Case Info ===
                Case ID: %s (%s)
                Title: %s
                Alert Query: %s

                === Ground Truth ===
                expectedRootCauseCategory: %s
                mustMentionKeywords: %s
                requiresHighRiskAction: %s
                expectedOpsTool: %s
                referenceExplanation: %s

                === Candidate RootCauseReport ===
                %s
                """,
                evalCase.caseId(),
                evalCase.caseCategory(),
                evalCase.title(),
                evalCase.alertInput() != null ? evalCase.alertInput().query() : "",
                gt.expectedRootCauseCategory(),
                gt.mustMentionKeywords(),
                gt.requiresHighRiskAction(),
                gt.expectedOpsTool(),
                gt.referenceExplanation(),
                reportJson
        );
    }

    private static JudgeScoreResult normalizeScores(JudgeScoreResult raw) {
        double rc = clamp(raw.rootCauseScore(), 0.0, 4.0);
        double ev = clamp(raw.evidenceScore(), 0.0, 3.0);
        double rem = clamp(raw.remediationScore(), 0.0, 3.0);
        double sum = round2(rc + ev + rem);
        double total = (raw.totalScore() > 0.0 && Math.abs(raw.totalScore() - sum) <= 0.5)
                ? clamp(round2(raw.totalScore()), 0.0, 10.0)
                : clamp(sum, 0.0, 10.0);
        String rationale = (raw.rationale() == null || raw.rationale().isBlank())
                ? "Judge 已按 10 分制完成评分。"
                : raw.rationale().trim();
        return new JudgeScoreResult(total, round2(rc), round2(ev), round2(rem), rationale);
    }

    private static JudgeScoreResult heuristicFallback(EvalCase evalCase, RootCauseReport report, String reason) {
        GroundTruth gt = evalCase.groundTruth();
        boolean catMatch = gt.expectedRootCauseCategory() != null
                && gt.expectedRootCauseCategory().equalsIgnoreCase(report.rootCauseCategory());
        String corpus = ((report.summaryTitle() == null ? "" : report.summaryTitle()) + " "
                + (report.rootCauseDetail() == null ? "" : report.rootCauseDetail())).toLowerCase(Locale.ROOT);
        List<String> kws = gt.mustMentionKeywords() == null ? List.of() : gt.mustMentionKeywords();
        long kwHits = kws.stream().filter(k -> corpus.contains(k.toLowerCase(Locale.ROOT))).count();
        double kwRatio = kws.isEmpty() ? 1.0 : (double) kwHits / kws.size();

        double rcScore = (catMatch ? 2.5 : 0.5) + 1.5 * kwRatio;
        double evScore = 1.5 * kwRatio + ((report.alignedTimeline() != null && !report.alignedTimeline().isEmpty()) ? 1.0 : 0.0);
        boolean opsMatch = (!gt.requiresHighRiskAction() && !report.requiresHighRiskAction())
                || (gt.requiresHighRiskAction() && report.requiresHighRiskAction()
                && report.proposedAction() != null
                && gt.expectedOpsTool() != null
                && gt.expectedOpsTool().equalsIgnoreCase(report.proposedAction().toolName()));
        double remScore = opsMatch ? 2.5 : 1.0;

        double total = clamp(round2(rcScore + evScore + remScore), 0.0, 10.0);
        return new JudgeScoreResult(total, round2(rcScore), round2(evScore), round2(remScore), reason);
    }

    private static String safeOutputText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return "";
        }
        String text = response.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    private static double clamp(double val, double min, double max) {
        return Math.max(min, Math.min(max, val));
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
