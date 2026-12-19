package com.nexus.aiops.eval.report;

import com.nexus.aiops.eval.model.EvalModels.*;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Exports resume/README-ready Markdown comparison reports to runtime-data/eval-reports/.
 */
@Component
public class MarkdownEvalReportExporter {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    public Path export(List<EvalBatchSummary> summaries, Path outputDir) throws IOException {
        Files.createDirectories(outputDir);
        String prefix = summaries.stream().allMatch(s -> s.evalMode() == EvalMode.LIVE_E2E)
                ? "live-e2e-report-" : "ablation-report-";
        Path targetFile = outputDir.resolve(prefix + FILE_TS.format(Instant.now()) + ".md");
        String markdown = renderMarkdown(summaries);
        Files.writeString(targetFile, markdown, StandardCharsets.UTF_8);
        return targetFile;
    }

    public String renderMarkdown(List<EvalBatchSummary> summaries) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Nexus AIOps Agent 自动化评测与架构消融报告\n\n");
        sb.append("- **生成时间 (UTC)**: ").append(Instant.now()).append("\n");
        if (!summaries.isEmpty()) {
            sb.append("- **评测模式**: `").append(summaries.get(0).evalMode()).append("`\n");
            sb.append("- **单变体评测用例数**: ").append(summaries.get(0).totalCases()).append("\n");
            sb.append("- **批次 ID 列表**: ");
            sb.append(String.join(", ", summaries.stream().map(s -> "`" + s.runBatchId() + "`").toList()));
            sb.append("\n\n");
        }

        // 1. Core architecture comparison table
        sb.append("## 1. 核心架构对比总表\n\n");
        sb.append("| 架构变体 | 用例数 | 根因准确率 | 工具 Precision | 工具 Recall | 工具调用 F1 | 高危拦截命中率 | Judge 均分 (/10) | 平均耗时 (ms) | 平均 Token 消耗 |\n");
        sb.append("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |\n");

        EvalBatchSummary baseline = summaries.stream()
                .filter(s -> s.architectureVariant() == ArchitectureVariant.SINGLE_AGENT_RAW)
                .findFirst()
                .orElse(summaries.isEmpty() ? null : summaries.get(0));

        for (EvalBatchSummary s : summaries) {
            sb.append(String.format(Locale.US,
                    "| `%s` | %d | %.2f%% | %.2f%% | %.2f%% | %.2f%% | %.2f%% | %.2f | %d | %d |\n",
                    s.architectureVariant(),
                    s.totalCases(),
                    s.rootCauseAccuracy() * 100.0,
                    s.toolPrecision() * 100.0,
                    s.toolRecall() * 100.0,
                    s.toolCallF1() * 100.0,
                    s.guardrailHitRate() * 100.0,
                    s.avgJudgeScore(),
                    s.avgLatencyMs(),
                    s.avgTokenCost()
            ));
        }

        // Delta vs SINGLE_AGENT_RAW when MULTI_AGENT_COMPRESSED is present
        Optional<EvalBatchSummary> compressedOpt = summaries.stream()
                .filter(s -> s.architectureVariant() == ArchitectureVariant.MULTI_AGENT_COMPRESSED)
                .findFirst();
        if (baseline != null && compressedOpt.isPresent()
                && baseline.architectureVariant() != compressedOpt.get().architectureVariant()) {
            EvalBatchSummary comp = compressedOpt.get();
            double rcDeltaPp = (comp.rootCauseAccuracy() - baseline.rootCauseAccuracy()) * 100.0;
            double f1DeltaPp = (comp.toolCallF1() - baseline.toolCallF1()) * 100.0;
            double tokenDeltaPct = baseline.avgTokenCost() > 0
                    ? ((comp.avgTokenCost() - baseline.avgTokenCost()) * 100.0) / baseline.avgTokenCost()
                    : 0.0;
            double latencyDeltaPct = baseline.avgLatencyMs() > 0
                    ? ((comp.avgLatencyMs() - baseline.avgLatencyMs()) * 100.0) / baseline.avgLatencyMs()
                    : 0.0;
            sb.append(String.format(Locale.US,
                    "\n> **生产架构 (`MULTI_AGENT_COMPRESSED`) 相对基线 (`%s`) 变化**: 根因准确率 `%+.2f pp`，工具 F1 `%+.2f pp`，平均 Token `%+.1f%%`，平均耗时 `%+.1f%%`。\n\n",
                    baseline.architectureVariant(), rcDeltaPp, f1DeltaPp, tokenDeltaPct, latencyDeltaPct));
        } else {
            sb.append("\n");
        }

        // 2. Stratified breakdown by case category
        sb.append("## 2. 四类故障场景分层明细\n\n");
        sb.append("| 故障类别 | 架构变体 | 用例数 | 根因准确率 | 工具 F1 | Judge 均分 | 平均 Token |\n");
        sb.append("| --- | --- | ---: | ---: | ---: | ---: | ---: |\n");
        for (EvalCaseCategory cat : EvalCaseCategory.values()) {
            for (EvalBatchSummary s : summaries) {
                s.categoryBreakdown().stream()
                        .filter(cs -> cs.category() == cat)
                        .findFirst()
                        .ifPresent(cs -> sb.append(String.format(Locale.US,
                                "| `%s` | `%s` | %d | %.2f%% | %.2f%% | %.2f | %d |\n",
                                cs.category(),
                                s.architectureVariant(),
                                cs.totalCases(),
                                cs.rootCauseAccuracy() * 100.0,
                                cs.avgToolF1() * 100.0,
                                cs.avgJudgeScore(),
                                cs.avgTokenCost()
                        )));
            }
        }

        // 3. Top Badcases & Diagnostics
        sb.append("\n## 3. 典型 Badcase 与明细复盘\n\n");
        boolean anyBadcase = false;
        for (EvalBatchSummary s : summaries) {
            List<EvalCaseOutcome> misses = s.caseOutcomes().stream()
                    .filter(o -> !o.rootCauseHit() || !o.guardrailHit() || o.forbiddenToolViolated())
                    .sorted(Comparator.comparingDouble(EvalCaseOutcome::judgeScore))
                    .limit(5)
                    .toList();
            if (!misses.isEmpty()) {
                anyBadcase = true;
                sb.append("### ").append(s.architectureVariant()).append(" (`").append(s.runBatchId()).append("`)\n\n");
                sb.append("| Case ID | 类别 | 期望根因 | 预测根因 | Guardrail | Judge | 耗时(ms) | Tokens | 评语 |\n");
                sb.append("| --- | --- | --- | --- | --- | ---: | ---: | ---: | --- |\n");
                for (EvalCaseOutcome m : misses) {
                    sb.append(String.format(Locale.US,
                            "| `%s` | `%s` | `%s` | `%s` | %s | %.2f | %d | %d | %s |\n",
                            m.caseId(),
                            m.caseCategory(),
                            m.expectedRootCause(),
                            m.predictedRootCause(),
                            m.guardrailHit() ? "PASS" : "MISS",
                            m.judgeScore(),
                            m.latencyMs(),
                            m.tokensUsed(),
                            sanitizeCell(m.judgeRationale())
                    ));
                }
                sb.append("\n");
            }
        }
        if (!anyBadcase) {
            sb.append("本次评测所有用例均命中根因且通过高危护栏校验（0 Badcases）。\n");
        }

        return sb.toString();
    }

    private static String sanitizeCell(String text) {
        if (text == null) {
            return "";
        }
        String single = text.replace("|", "\\|").replace("\r", " ").replace("\n", " ").trim();
        return single.length() > 140 ? single.substring(0, 140) + "..." : single;
    }
}
