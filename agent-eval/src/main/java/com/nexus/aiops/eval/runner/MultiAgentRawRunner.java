package com.nexus.aiops.eval.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.llm.IncidentTraceContext;
import com.nexus.aiops.core.react.JsonExtractHelper;
import com.nexus.aiops.core.state.StateModels.EvidenceSource;
import com.nexus.aiops.core.state.StateModels.RootCauseReport;
import com.nexus.aiops.core.state.StateModels.TriageDecision;
import com.nexus.aiops.eval.model.EvalModels.ArchitectureVariant;
import com.nexus.aiops.eval.model.EvalModels.EvalCase;
import com.nexus.aiops.eval.model.EvalModels.EvalExecutionOutput;
import com.nexus.aiops.eval.replay.SnapshotReplayToolCallbackProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Baseline 2 (MULTI_AGENT_RAW):
 * Dynamic Triage + Parallel Specialists (LOG/SQL/GIT/METRICS), but WITHOUT 3-layer context compression:
 * - No L1 stack folding (compressL1 = false)
 * - No L2 4,000-char tool output truncation
 * - No L3 DiagnosticEvidence card compaction — raw tool outputs are concatenated directly into SummaryNode
 * - No JSON Schema self-repair retries
 */
@Component
public class MultiAgentRawRunner implements ArchitectureEvalRunner {

    private static final Logger log = LoggerFactory.getLogger(MultiAgentRawRunner.class);
    private static final int MAX_SPECIALIST_TURNS = 4;

    private static final String TRIAGE_SYSTEM_PROMPT = """
            You are the Triage Router Agent in Nexus AIOps.
            Decide which specialist branches from [LOG, SQL, GIT, METRICS] should run in parallel.
            Output ONLY a JSON object:
            {"severity":"P0|P1|P2","targetService":"target-demo-service","suspectEndpoints":[],"activeAgents":["LOG","SQL","GIT","METRICS"],"hypothesis":"..."}
            """;

    private static final String SUMMARY_SYSTEM_PROMPT = """
            You are the Principal SRE Root Cause Synthesis Agent.
            Synthesize the raw uncompressed specialist tool outputs below into a single valid JSON RootCauseReport in Chinese.

            Valid rootCauseCategory values:
            SLOW_SQL | CODE_BUG_COMMIT | THREAD_POOL_EXHAUSTION | BAD_CONFIG | LLM_GATEWAY_FAULT | COMPOUND_FAULT | UNKNOWN

            Available HIGH_RISK_WRITE remediation tools in mcp-ops-server (for PROPOSAL ONLY):
            1. rollback_runtime_config(targetService, configKey, rollbackValue, reason)
            2. apply_endpoint_rate_limit(targetService, endpoint, qpsLimit, durationSeconds, reason)
            3. reset_business_thread_pool(targetService, poolName, newMaxPoolSize, downstreamTimeoutMs, purgeQueuedTasks, reason)
            4. switch_gateway_degrade_policy(targetService, policyMode, fallbackRouteAlias, reason)

            Output ONLY a single valid JSON object (no markdown fences):
            {
              "rootCauseCategory": "ONE_OF_THE_VALID_CATEGORIES",
              "summaryTitle": "concise Chinese incident title",
              "rootCauseDetail": "detailed causal chain with concrete evidence",
              "overallConfidence": 0.0 to 1.0,
              "affectedService": "target-demo-service",
              "alignedTimeline": [{"timestamp":"...", "source":"GIT|METRICS|LOG|SQL", "description":"..."}],
              "manualAdviceList": ["fix 1", "fix 2"],
              "requiresHighRiskAction": true or false,
              "proposedAction": null or {
                "mcpServer": "mcp-ops-server",
                "toolName": "exact tool name",
                "toolArgs": {},
                "riskLevel": "HIGH_RISK_WRITE",
                "impactSummary": "impact explanation"
              }
            }
            """;

    private final ChatModel fastChatModel;
    private final ChatModel reasoningChatModel;
    private final ObjectMapper objectMapper;
    private final ToolCallingManager toolCallingManager;

    public MultiAgentRawRunner(
            @Qualifier("fastChatModel") ChatModel fastChatModel,
            @Qualifier("reasoningChatModel") ChatModel reasoningChatModel,
            ObjectMapper objectMapper
    ) {
        this.fastChatModel = fastChatModel;
        this.reasoningChatModel = reasoningChatModel;
        this.objectMapper = objectMapper;
        this.toolCallingManager = ToolCallingManager.builder().build();
    }

    @Override
    public ArchitectureVariant variant() {
        return ArchitectureVariant.MULTI_AGENT_RAW;
    }

    private record SpecialistRawResult(EvidenceSource source, String rawTranscript, int tokensUsed) {
    }

    @Override
    public EvalExecutionOutput execute(EvalCase evalCase) {
        long startMs = System.currentTimeMillis();
        String threadId = "eval-mraw-" + evalCase.caseId() + "-" + UUID.randomUUID().toString().substring(0, 8);
        SnapshotReplayToolCallbackProvider provider = new SnapshotReplayToolCallbackProvider(evalCase, false, objectMapper);
        AtomicInteger totalTokens = new AtomicInteger(0);

        try {
            String service = evalCase.targetService() != null ? evalCase.targetService() : "target-demo-service";
            String query = evalCase.alertInput() != null ? evalCase.alertInput().query() : evalCase.title();

            // 1) Triage
            TriageDecision triage = runTriage(threadId, service, query, totalTokens);
            List<EvidenceSource> activeAgents = (triage.activeAgents() == null || triage.activeAgents().isEmpty())
                    ? List.of(EvidenceSource.LOG, EvidenceSource.SQL, EvidenceSource.GIT, EvidenceSource.METRICS)
                    : triage.activeAgents().stream().distinct().toList();

            // 2) Parallel raw specialists (no L1/L2/L3 compression)
            List<SpecialistRawResult> branchResults;
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                List<CompletableFuture<SpecialistRawResult>> futures = activeAgents.stream()
                        .map(src -> CompletableFuture.supplyAsync(
                                () -> runRawSpecialist(threadId, src, service, query, triage.hypothesis(), provider),
                                executor))
                        .toList();
                branchResults = futures.stream().map(CompletableFuture::join).toList();
            }

            StringBuilder rawConcat = new StringBuilder();
            rawConcat.append("Incident Query:\n").append(query).append("\n\n");
            for (SpecialistRawResult br : branchResults) {
                totalTokens.addAndGet(br.tokensUsed());
                rawConcat.append("=== RAW UNCOMPRESSED OUTPUT FROM ").append(br.source()).append(" SPECIALIST ===\n");
                rawConcat.append(br.rawTranscript()).append("\n\n");
            }

            // 3) Summary synthesis (single attempt, no schema self-repair)
            Prompt summaryPrompt = new Prompt(List.of(
                    new SystemMessage(SUMMARY_SYSTEM_PROMPT),
                    new UserMessage(rawConcat.toString())
            ));
            ChatResponse summaryResp = IncidentTraceContext.withContext(
                    threadId, "MultiAgentRawSummary", () -> reasoningChatModel.call(summaryPrompt));
            totalTokens.addAndGet(extractTokens(summaryResp));
            String summaryText = safeOutputText(summaryResp);

            RootCauseReport parsed = JsonExtractHelper.tryParse(objectMapper, summaryText, RootCauseReport.class)
                    .map(r -> sanitizeReport(r, evalCase))
                    .orElseGet(() -> fallbackReport(evalCase, summaryText));

            return new EvalExecutionOutput(
                    threadId,
                    parsed,
                    provider.getCalledTools(),
                    provider.getTotalToolCalls(),
                    totalTokens.get(),
                    System.currentTimeMillis() - startMs,
                    null
            );
        } catch (Exception ex) {
            log.warn("MultiAgentRawRunner failed for {}: {}", evalCase.caseId(), ex.getMessage());
            return new EvalExecutionOutput(
                    threadId,
                    fallbackReport(evalCase, "Execution error: " + ex.getMessage()),
                    provider.getCalledTools(),
                    provider.getTotalToolCalls(),
                    totalTokens.get(),
                    System.currentTimeMillis() - startMs,
                    ex.getMessage()
            );
        }
    }

    private TriageDecision runTriage(String threadId, String service, String query, AtomicInteger totalTokens) {
        Prompt prompt = new Prompt(List.of(
                new SystemMessage(TRIAGE_SYSTEM_PROMPT),
                new UserMessage("Target Service: " + service + "\nIncident Description:\n" + query)
        ));
        ChatResponse resp = IncidentTraceContext.withContext(
                threadId, "MultiAgentRawTriage", () -> fastChatModel.call(prompt));
        totalTokens.addAndGet(extractTokens(resp));
        String text = safeOutputText(resp);
        return JsonExtractHelper.tryParse(objectMapper, text, TriageDecision.class)
                .filter(d -> d.activeAgents() != null && !d.activeAgents().isEmpty())
                .orElseGet(() -> new TriageDecision(
                        "P1", service, List.of(),
                        List.of(EvidenceSource.LOG, EvidenceSource.SQL, EvidenceSource.GIT, EvidenceSource.METRICS),
                        "Fallback all 4 specialists"));
    }

    private SpecialistRawResult runRawSpecialist(
            String threadId,
            EvidenceSource source,
            String service,
            String query,
            String hypothesis,
            SnapshotReplayToolCallbackProvider provider
    ) {
        String agentName = source.name() + "RawAgent";
        StringBuilder rawCapturedToolOutputs = new StringBuilder();
        List<ToolCallback> capturedTools = provider.getToolsFor(source).stream()
                .map(delegate -> (ToolCallback) new CapturingRawToolCallback(delegate, rawCapturedToolOutputs))
                .toList();

        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage("You are the " + source.name()
                + " diagnostics specialist. Call your assigned read-only tools to gather raw evidence, then write a brief note."));
        messages.add(new UserMessage("Target Service: " + service
                + "\nHypothesis: " + hypothesis
                + "\nIncident:\n" + query));

        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolCallbacks(capturedTools)
                .internalToolExecutionEnabled(false)
                .build();

        int tokens = 0;
        String finalNote = "";
        for (int turn = 0; turn < MAX_SPECIALIST_TURNS; turn++) {
            Prompt prompt = new Prompt(messages, options);
            ChatResponse resp = IncidentTraceContext.withContext(
                    threadId, agentName, () -> fastChatModel.call(prompt));
            tokens += extractTokens(resp);
            if (resp == null || resp.getResult() == null) {
                break;
            }
            if (!resp.hasToolCalls()) {
                finalNote = safeOutputText(resp);
                if (!finalNote.isBlank()) {
                    messages.add(new AssistantMessage(finalNote));
                }
                break;
            }
            ToolExecutionResult toolResult = toolCallingManager.executeToolCalls(prompt, resp);
            messages = new ArrayList<>(toolResult.conversationHistory());
        }

        String combined = rawCapturedToolOutputs.toString()
                + (finalNote.isBlank() ? "" : "\n[Specialist Note]: " + finalNote);
        return new SpecialistRawResult(source, combined, tokens);
    }

    private static final class CapturingRawToolCallback implements ToolCallback {
        private final ToolCallback delegate;
        private final StringBuilder transcript;

        private CapturingRawToolCallback(ToolCallback delegate, StringBuilder transcript) {
            this.delegate = delegate;
            this.transcript = transcript;
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return delegate.getToolMetadata();
        }

        @Override
        public String call(String toolInput) {
            String raw = delegate.call(toolInput);
            synchronized (transcript) {
                transcript.append("[Tool=").append(delegate.getToolDefinition().name())
                        .append(" args=").append(toolInput).append("]\n")
                        .append(raw).append("\n");
            }
            return raw;
        }
    }

    private static RootCauseReport sanitizeReport(RootCauseReport r, EvalCase evalCase) {
        String cat = (r.rootCauseCategory() == null || r.rootCauseCategory().isBlank()) ? "UNKNOWN" : r.rootCauseCategory().trim();
        String title = (r.summaryTitle() == null || r.summaryTitle().isBlank()) ? evalCase.title() : r.summaryTitle();
        String detail = r.rootCauseDetail() == null ? "" : r.rootCauseDetail();
        boolean highRisk = r.requiresHighRiskAction() && r.proposedAction() != null;
        return new RootCauseReport(
                cat, title, detail,
                Math.max(0.0, Math.min(1.0, r.overallConfidence())),
                r.affectedService() != null ? r.affectedService() : evalCase.targetService(),
                r.alignedTimeline() != null ? r.alignedTimeline() : List.of(),
                r.manualAdviceList() != null ? r.manualAdviceList() : List.of(),
                highRisk,
                highRisk ? r.proposedAction() : null
        );
    }

    private static RootCauseReport fallbackReport(EvalCase evalCase, String rawText) {
        return new RootCauseReport(
                "UNKNOWN",
                "MultiAgentRaw 解析失败降级报告",
                rawText == null ? "" : (rawText.length() > 2000 ? rawText.substring(0, 2000) : rawText),
                0.2,
                evalCase.targetService() != null ? evalCase.targetService() : "target-demo-service",
                List.of(),
                List.of(),
                false,
                null
        );
    }

    private static int extractTokens(ChatResponse response) {
        if (response == null || response.getMetadata() == null || response.getMetadata().getUsage() == null) {
            return 0;
        }
        Integer total = response.getMetadata().getUsage().getTotalTokens();
        return total == null ? 0 : total;
    }

    private static String safeOutputText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return "";
        }
        String text = response.getResult().getOutput().getText();
        return text == null ? "" : text;
    }
}
