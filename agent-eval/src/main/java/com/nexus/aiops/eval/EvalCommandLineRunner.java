package com.nexus.aiops.eval;

import com.nexus.aiops.eval.config.EvalProperties;
import com.nexus.aiops.eval.dataset.EvalDatasetLoader;
import com.nexus.aiops.eval.judge.EvalMetricsCalculator;
import com.nexus.aiops.eval.judge.LlmAsAJudgeScorer;
import com.nexus.aiops.eval.live.LiveE2eEvalRunner;
import com.nexus.aiops.eval.model.EvalModels.*;
import com.nexus.aiops.eval.persistence.EvalJdbcRepository;
import com.nexus.aiops.eval.report.MarkdownEvalReportExporter;
import com.nexus.aiops.eval.runner.ArchitectureEvalRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * CLI entrypoint for dual-track automated evaluation:
 * - --eval.enabled=true --eval.mode=offline --eval.variants=... --eval.limit=40 --eval.concurrency=4
 * - --eval.enabled=true --eval.mode=live --eval.scenarios=SCENARIO_02_PROMO_NPE_COMMIT
 */
@Component
public class EvalCommandLineRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(EvalCommandLineRunner.class);
    private static final DateTimeFormatter BATCH_TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    private final EvalProperties properties;
    private final EvalDatasetLoader datasetLoader;
    private final Map<ArchitectureVariant, ArchitectureEvalRunner> runnersByVariant;
    private final LlmAsAJudgeScorer judgeScorer;
    private final EvalMetricsCalculator metricsCalculator;
    private final LiveE2eEvalRunner liveE2eEvalRunner;
    private final EvalJdbcRepository jdbcRepository;
    private final MarkdownEvalReportExporter reportExporter;

    @Value("${nexus.llm.fast-chat-model:fast-chat}")
    private String fastModelName;

    @Value("${nexus.llm.reasoning-pro-model:reasoning-pro}")
    private String reasoningModelName;

    public EvalCommandLineRunner(
            EvalProperties properties,
            EvalDatasetLoader datasetLoader,
            List<ArchitectureEvalRunner> runners,
            LlmAsAJudgeScorer judgeScorer,
            EvalMetricsCalculator metricsCalculator,
            LiveE2eEvalRunner liveE2eEvalRunner,
            EvalJdbcRepository jdbcRepository,
            MarkdownEvalReportExporter reportExporter
    ) {
        this.properties = properties;
        this.datasetLoader = datasetLoader;
        this.runnersByVariant = runners.stream()
                .collect(Collectors.toMap(ArchitectureEvalRunner::variant, Function.identity()));
        this.judgeScorer = judgeScorer;
        this.metricsCalculator = metricsCalculator;
        this.liveE2eEvalRunner = liveE2eEvalRunner;
        this.jdbcRepository = jdbcRepository;
        this.reportExporter = reportExporter;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (!properties.isEnabled()) {
            log.info("EvalCommandLineRunner is disabled (set --eval.enabled=true to run evaluation).");
            return;
        }

        String mode = properties.getMode() == null ? "offline" : properties.getMode().trim().toLowerCase(Locale.ROOT);
        List<EvalBatchSummary> summaries;
        if ("live".equals(mode)) {
            log.info("Starting Track B LIVE_E2E evaluation (scenarios={})...", properties.scenarioList());
            EvalBatchSummary liveSummary = liveE2eEvalRunner.runLiveSuite(properties.scenarioList());
            summaries = List.of(liveSummary);
        } else {
            summaries = runOfflineAblation();
        }

        if (properties.isPersistToDb()) {
            for (EvalBatchSummary s : summaries) {
                jdbcRepository.saveBatchSummary(s);
                log.info("Persisted eval batch {} ({}, cases={}, rcAcc={}%, toolF1={}%, judge={})",
                        s.runBatchId(), s.architectureVariant(), s.totalCases(),
                        String.format(Locale.US, "%.2f", s.rootCauseAccuracy() * 100.0),
                        String.format(Locale.US, "%.2f", s.toolCallF1() * 100.0),
                        String.format(Locale.US, "%.2f", s.avgJudgeScore()));
            }
        }

        Path reportPath = reportExporter.export(summaries, Path.of(properties.getReportOutputDir()));
        log.info("Exported Markdown evaluation report to: {}", reportPath.toAbsolutePath());
    }

    private List<EvalBatchSummary> runOfflineAblation() {
        List<EvalCase> cases = datasetLoader.loadStratified(properties.getLimit());
        List<ArchitectureVariant> variants = properties.variantList().stream()
                .map(v -> ArchitectureVariant.valueOf(v.toUpperCase(Locale.ROOT)))
                .toList();

        int concurrency = Math.max(1, properties.getConcurrency());
        log.info("Starting Track A OFFLINE_REPLAY ablation: {} cases x {} variants (concurrency={})",
                cases.size(), variants.size(), concurrency);

        List<EvalBatchSummary> summaries = new ArrayList<>();
        String batchTs = BATCH_TS.format(Instant.now());

        for (ArchitectureVariant variant : variants) {
            ArchitectureEvalRunner runner = runnersByVariant.get(variant);
            if (runner == null) {
                throw new IllegalStateException("No ArchitectureEvalRunner registered for variant: " + variant);
            }
            String runBatchId = "eval_" + batchTs + "_" + variant.name().toLowerCase(Locale.ROOT)
                    + "_" + UUID.randomUUID().toString().substring(0, 4);

            log.info("=== Running variant {} (batchId={}) ===", variant, runBatchId);
            List<EvalCaseOutcome> outcomes = executeVariantConcurrently(runBatchId, runner, cases, concurrency);

            Map<String, Object> configSnapshot = new LinkedHashMap<>();
            configSnapshot.put("variant", variant.name());
            configSnapshot.put("limit", cases.size());
            configSnapshot.put("concurrency", concurrency);
            configSnapshot.put("fastModel", fastModelName);
            configSnapshot.put("reasoningModel", reasoningModelName);

            EvalBatchSummary summary = metricsCalculator.aggregateBatch(
                    runBatchId,
                    "Week 8 Architecture Ablation (" + cases.size() + " stratified cases)",
                    variant,
                    EvalMode.OFFLINE_REPLAY,
                    outcomes,
                    configSnapshot
            );
            summaries.add(summary);
            log.info("=== Completed {}: rcAcc={}%, toolF1={}%, guardrail={}%, judge={}, avgTokens={}, avgLatency={}ms ===",
                    variant,
                    String.format(Locale.US, "%.2f", summary.rootCauseAccuracy() * 100.0),
                    String.format(Locale.US, "%.2f", summary.toolCallF1() * 100.0),
                    String.format(Locale.US, "%.2f", summary.guardrailHitRate() * 100.0),
                    String.format(Locale.US, "%.2f", summary.avgJudgeScore()),
                    summary.avgTokenCost(),
                    summary.avgLatencyMs());
        }
        return summaries;
    }

    private List<EvalCaseOutcome> executeVariantConcurrently(
            String runBatchId,
            ArchitectureEvalRunner runner,
            List<EvalCase> cases,
            int concurrency
    ) {
        Semaphore semaphore = new Semaphore(concurrency);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<EvalCaseOutcome>> futures = cases.stream()
                    .map(evalCase -> CompletableFuture.supplyAsync(() -> {
                        semaphore.acquireUninterruptibly();
                        try {
                            EvalExecutionOutput output = runner.execute(evalCase);
                            JudgeScoreResult judge = judgeScorer.score(evalCase, output.report());
                            EvalCaseOutcome outcome = metricsCalculator.buildOutcome(runBatchId, evalCase, output, judge);
                            log.info("[{}][{}] expected={} predicted={} hit={} toolF1={} guardrail={} judge={} tokens={} latency={}ms",
                                    runner.variant(), evalCase.caseId(),
                                    outcome.expectedRootCause(), outcome.predictedRootCause(),
                                    outcome.rootCauseHit(), outcome.toolF1(), outcome.guardrailHit(),
                                    outcome.judgeScore(), outcome.tokensUsed(), outcome.latencyMs());
                            return outcome;
                        } finally {
                            semaphore.release();
                        }
                    }, executor))
                    .toList();
            return futures.stream().map(CompletableFuture::join).toList();
        }
    }
}
