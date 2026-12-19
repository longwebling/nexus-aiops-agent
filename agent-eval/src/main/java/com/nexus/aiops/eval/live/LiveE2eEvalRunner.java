package com.nexus.aiops.eval.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.state.StateModels.RootCauseReport;
import com.nexus.aiops.eval.config.EvalProperties;
import com.nexus.aiops.eval.judge.EvalMetricsCalculator;
import com.nexus.aiops.eval.judge.LlmAsAJudgeScorer;
import com.nexus.aiops.eval.model.EvalModels.*;
import com.nexus.aiops.eval.replay.SnapshotReplayToolCallbackProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Track B (Live Target E2E Smoke Evaluation):
 * Executes end-to-end closed-loop drills against real target-demo-service (:8082)
 * and agent-api (:8081):
 *   recover -> inject -> warmup -> investigate -> poll WAITING_APPROVAL ->
 *   assert expectedOpsTool -> approve -> poll COMPLETED & assert VERIFIED_RECOVERED -> recover (always in finally)
 */
@Component
public class LiveE2eEvalRunner {

    private static final Logger log = LoggerFactory.getLogger(LiveE2eEvalRunner.class);
    private static final DateTimeFormatter BATCH_TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    public record LiveScenarioSpec(
            String scenarioCode,
            String title,
            EvalCaseCategory category,
            String query,
            String expectedRootCauseCategory,
            List<String> mustMentionKeywords,
            List<String> expectedTools,
            String expectedOpsTool,
            String referenceExplanation
    ) {
        public EvalCase toEvalCase() {
            return new EvalCase(
                    scenarioCode,
                    category,
                    title,
                    "target-demo-service",
                    new AlertInput("EVAL_RUNNER", query),
                    0,
                    Map.of(),
                    new GroundTruth(
                            expectedRootCauseCategory,
                            mustMentionKeywords,
                            expectedTools,
                            List.of(),
                            true,
                            expectedOpsTool,
                            referenceExplanation
                    )
            );
        }
    }

    public static final List<LiveScenarioSpec> ALL_SCENARIOS = List.of(
            new LiveScenarioSpec(
                    "SCENARIO_01_SLOW_SQL",
                    "Live E2E: 订单无索引模糊查询慢 SQL 与连接池告警",
                    EvalCaseCategory.SINGLE_CAUSE,
                    "target-demo-service /api/orders/search P99 延迟急剧飙升且 HikariCP 连接紧张，请定位慢 SQL 根因并给出止血方案。",
                    "SLOW_SQL",
                    List.of("t_order", "buyer_phone", "ALL"),
                    List.of("query_slow_sql_records", "explain_sql_plan"),
                    "rollback_runtime_config",
                    "buyer_phone 前缀通配 LIKE 触发 t_order 20 万行全表扫描（type=ALL），应回滚 order.search.useIndexedQuery=true 恢复索引查询。"
            ),
            new LiveScenarioSpec(
                    "SCENARIO_02_PROMO_NPE_COMMIT",
                    "Live E2E: 促销 V2 提交未判空引发大面积 NPE 5xx",
                    EvalCaseCategory.SINGLE_CAUSE,
                    "target-demo-service /api/orders/checkout 接口 5xx 错误率飙升，日志密集出现 NullPointerException，请关联日志与近期代码提交定位根因并提出止血回滚方案。",
                    "CODE_BUG_COMMIT",
                    List.of("PromoPriceCalculator", "NullPointerException", "order.promo.v2.enabled"),
                    List.of("query_error_logs", "list_recent_commits"),
                    "rollback_runtime_config",
                    "PromoPriceCalculator.java V2 促销逻辑未对 coupon 判空引发 NPE，应回滚关闭 order.promo.v2.enabled=false 止血。"
            ),
            new LiveScenarioSpec(
                    "SCENARIO_03_ASYNC_POOL_EXHAUSTED",
                    "Live E2E: 异步履约线程池打满引发 503 拒绝风暴",
                    EvalCaseCategory.SINGLE_CAUSE,
                    "target-demo-service /api/orders/fulfill-async 返回大量 503 RejectedExecutionException，order-fulfill-pool 队列堆积打满，请定位根因并提出线程池重置方案。",
                    "THREAD_POOL_EXHAUSTION",
                    List.of("order-fulfill-pool", "RejectedExecutionException"),
                    List.of("query_jvm_and_thread_pool_metrics", "query_error_logs"),
                    "reset_business_thread_pool",
                    "下游慢依赖占满 order-fulfill-pool 线程和有界队列导致拒绝，需执行 reset_business_thread_pool 扩容并收敛超时。"
            ),
            new LiveScenarioSpec(
                    "SCENARIO_04_COMPOUND_CONFIG_AND_SQL",
                    "Live E2E: 错误分页配置叠加慢 SQL 复合故障",
                    EvalCaseCategory.COMPOUND_CAUSE,
                    "target-demo-service /api/orders/search 同时出现慢 SQL 与大分页配置异常导致延迟和堆内存上升，请综合日志、SQL、Git 与指标定位复合根因并给出回滚止血方案。",
                    "COMPOUND_FAULT",
                    List.of("maxPageSize", "t_order"),
                    List.of("query_slow_sql_records", "list_recent_commits"),
                    "rollback_runtime_config",
                    "错误分页配置叠加无索引慢 SQL 构成复合故障，应优先回滚 runtime config 止血。"
            ),
            new LiveScenarioSpec(
                    "SCENARIO_05_GATEWAY_RATE_LIMIT",
                    "Live E2E: 上游 AI 网关 429 限流引发智能风控失败",
                    EvalCaseCategory.GATEWAY_FAULT,
                    "target-demo-service /api/orders/ai-risk-check 大量报 429/502 错，疑似上游 aegis-llm-gateway 限流或超时，请排查网关指标并提出降级切换方案。",
                    "LLM_GATEWAY_FAULT",
                    List.of("aegis-llm-gateway", "429"),
                    List.of("query_llm_gateway_metrics", "query_error_logs"),
                    "switch_gateway_degrade_policy",
                    "上游 aegis-llm-gateway 触发限流返回 429，应执行 switch_gateway_degrade_policy 切换备用模型或本地规则降级。"
            )
    );

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final EvalProperties properties;
    private final EvalMetricsCalculator metricsCalculator;
    private final LlmAsAJudgeScorer judgeScorer;
    private final long pollIntervalMs;

    @Autowired
    public LiveE2eEvalRunner(
            ObjectMapper objectMapper,
            EvalProperties properties,
            EvalMetricsCalculator metricsCalculator,
            LlmAsAJudgeScorer judgeScorer
    ) {
        this(new RestTemplate(), objectMapper, properties, metricsCalculator, judgeScorer, 2000L);
    }

    public LiveE2eEvalRunner(
            RestTemplate restTemplate,
            ObjectMapper objectMapper,
            EvalProperties properties,
            EvalMetricsCalculator metricsCalculator,
            LlmAsAJudgeScorer judgeScorer,
            long pollIntervalMs
    ) {
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.metricsCalculator = metricsCalculator;
        this.judgeScorer = judgeScorer;
        this.pollIntervalMs = Math.max(10L, pollIntervalMs);
    }

    public List<LiveScenarioSpec> selectScenarios(List<String> requested) {
        if (requested == null || requested.isEmpty()
                || requested.stream().anyMatch(s -> "ALL".equalsIgnoreCase(s))) {
            return ALL_SCENARIOS;
        }
        Set<String> wanted = new LinkedHashSet<>();
        requested.forEach(s -> wanted.add(s.trim().toUpperCase(Locale.ROOT)));
        return ALL_SCENARIOS.stream()
                .filter(spec -> wanted.contains(spec.scenarioCode()))
                .toList();
    }

    public EvalBatchSummary runLiveSuite(List<String> requestedScenarios) {
        List<LiveScenarioSpec> selected = selectScenarios(requestedScenarios);
        String runBatchId = "live_e2e_" + BATCH_TS.format(Instant.now()) + "_"
                + UUID.randomUUID().toString().substring(0, 6);

        List<EvalCaseOutcome> outcomes = new ArrayList<>();
        for (LiveScenarioSpec spec : selected) {
            outcomes.add(runSingleScenario(runBatchId, spec));
        }

        Map<String, Object> configSnapshot = new LinkedHashMap<>();
        configSnapshot.put("agentApiBaseUrl", properties.getAgentApiBaseUrl());
        configSnapshot.put("targetServiceBaseUrl", properties.getTargetServiceBaseUrl());
        configSnapshot.put("scenarios", selected.stream().map(LiveScenarioSpec::scenarioCode).toList());
        configSnapshot.put("warmupSeconds", properties.getLiveWarmupSeconds());

        return metricsCalculator.aggregateBatch(
                runBatchId,
                "Week 8 Track B Live Target E2E Smoke Suite",
                ArchitectureVariant.MULTI_AGENT_COMPRESSED,
                EvalMode.LIVE_E2E,
                outcomes,
                configSnapshot
        );
    }

    public EvalCaseOutcome runSingleScenario(String runBatchId, LiveScenarioSpec spec) {
        long startMs = System.currentTimeMillis();
        String targetBase = trimTrailingSlash(properties.getTargetServiceBaseUrl());
        String apiBase = trimTrailingSlash(properties.getAgentApiBaseUrl());

        String threadId = "live-unknown-" + spec.scenarioCode();
        RootCauseReport report = null;
        Set<String> actualTools = new LinkedHashSet<>();
        int totalTokens = 0;
        String verificationVerdict = "SKIPPED";
        String errorMessage = null;

        try {
            // 1. Clean baseline
            postJson(targetBase + "/chaos/recover", Map.of());

            // 2. Inject fault + auto traffic
            postJson(targetBase + "/chaos/inject", Map.of(
                    "scenarioCode", spec.scenarioCode(),
                    "autoTraffic", true
            ));

            // 3. Warmup for logs/metrics/slow_sql accumulation
            int warmupSec = Math.max(0, properties.getLiveWarmupSeconds());
            if (warmupSec > 0) {
                Thread.sleep(warmupSec * 1000L);
            }

            // 4. Trigger investigation on agent-api
            JsonNode startResp = postJson(apiBase + "/api/v1/incidents/investigate", Map.of(
                    "targetService", "target-demo-service",
                    "title", spec.title(),
                    "query", spec.query(),
                    "lookbackMinutes", 15
            ));
            threadId = startResp.path("data").path("threadId").asText(threadId);
            log.info("[LiveE2E] Started scenario={} threadId={}", spec.scenarioCode(), threadId);

            // 5. Poll until WAITING_APPROVAL -> auto-approve -> poll until COMPLETED
            long deadline = System.currentTimeMillis() + Math.max(10, properties.getLivePollTimeoutSeconds()) * 1000L;
            boolean approvalSubmitted = false;
            JsonNode latestDetail = null;

            while (System.currentTimeMillis() < deadline) {
                latestDetail = getJson(apiBase + "/api/v1/incidents/" + threadId).path("data");
                String status = latestDetail.path("status").asText("");

                if ("WAITING_APPROVAL".equalsIgnoreCase(status) && !approvalSubmitted) {
                    Long approvalId = extractPendingApprovalId(latestDetail);
                    Map<String, Object> approveBody = new LinkedHashMap<>();
                    if (approvalId != null) {
                        approveBody.put("approvalId", approvalId);
                    }
                    approveBody.put("decision", "APPROVED");
                    approveBody.put("approver", "eval-live-runner");
                    approveBody.put("comment", "Automated Track B Live E2E approval for " + spec.scenarioCode());
                    postJson(apiBase + "/api/v1/incidents/" + threadId + "/approval", approveBody);
                    approvalSubmitted = true;
                    log.info("[LiveE2E] Submitted APPROVED for scenario={} threadId={} approvalId={}",
                            spec.scenarioCode(), threadId, approvalId);
                } else if ("COMPLETED".equalsIgnoreCase(status) || "FAILED".equalsIgnoreCase(status)) {
                    break;
                }

                Thread.sleep(pollIntervalMs);
            }

            if (latestDetail != null && !latestDetail.isMissingNode()) {
                totalTokens = latestDetail.path("total_tokens").asInt(0);
                verificationVerdict = latestDetail.path("verification_verdict").asText("SKIPPED");
                JsonNode reportNode = latestDetail.path("root_cause_report");
                if (reportNode != null && reportNode.isObject()) {
                    report = objectMapper.treeToValue(reportNode, RootCauseReport.class);
                }
                JsonNode traces = latestDetail.path("stepTraces");
                if (traces != null && traces.isArray()) {
                    for (JsonNode t : traces) {
                        String normalized = normalizeLiveDiagnosticToolName(t.path("tool_name").asText(""));
                        if (normalized != null) {
                            actualTools.add(normalized);
                        }
                    }
                }
            }
        } catch (Exception ex) {
            errorMessage = ex.getMessage();
            log.warn("[LiveE2E] Scenario {} failed: {}", spec.scenarioCode(), ex.getMessage());
        } finally {
            // 6. ALWAYS recover target-demo-service even on failure/timeout
            try {
                postJson(targetBase + "/chaos/recover", Map.of());
            } catch (Exception recoverEx) {
                log.warn("[LiveE2E] Failed to recover target service after {}: {}",
                        spec.scenarioCode(), recoverEx.getMessage());
            }
        }

        EvalCase evalCase = spec.toEvalCase();
        EvalExecutionOutput output = new EvalExecutionOutput(
                threadId,
                report,
                Set.copyOf(actualTools),
                actualTools.size(),
                totalTokens,
                System.currentTimeMillis() - startMs,
                errorMessage
        );
        JudgeScoreResult rawJudge = judgeScorer.score(evalCase, report);
        String enrichedRationale = "[verificationVerdict=" + verificationVerdict + "] " + rawJudge.rationale();
        JudgeScoreResult finalJudge = new JudgeScoreResult(
                rawJudge.totalScore(),
                rawJudge.rootCauseScore(),
                rawJudge.evidenceScore(),
                rawJudge.remediationScore(),
                enrichedRationale
        );
        return metricsCalculator.buildOutcome(runBatchId, evalCase, output, finalJudge);
    }

    private Long extractPendingApprovalId(JsonNode detail) {
        JsonNode approvals = detail.path("approvalRecords");
        if (approvals != null && approvals.isArray()) {
            for (JsonNode rec : approvals) {
                if ("PENDING".equalsIgnoreCase(rec.path("decision").asText(""))) {
                    long id = rec.path("id").asLong(-1L);
                    if (id > 0) {
                        return id;
                    }
                }
            }
        }
        return null;
    }

    private JsonNode postJson(String url, Object body) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String json = objectMapper.writeValueAsString(body);
        String resp = restTemplate.postForObject(url, new HttpEntity<>(json, headers), String.class);
        return resp == null || resp.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(resp);
    }

    private JsonNode getJson(String url) throws Exception {
        String resp = restTemplate.getForObject(url, String.class);
        return resp == null || resp.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(resp);
    }

    static String normalizeLiveDiagnosticToolName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return null;
        }
        String trimmed = rawName.trim();
        if (SnapshotReplayToolCallbackProvider.CANONICAL_READ_ONLY_TOOLS.contains(trimmed)) {
            return trimmed;
        }
        for (String canonical : SnapshotReplayToolCallbackProvider.CANONICAL_READ_ONLY_TOOLS) {
            if (trimmed.endsWith("_" + canonical)) {
                return canonical;
            }
        }
        return null;
    }

    private static String trimTrailingSlash(String url) {
        if (url == null) {
            return "";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
