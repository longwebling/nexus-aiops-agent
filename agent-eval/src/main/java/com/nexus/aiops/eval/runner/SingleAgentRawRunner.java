package com.nexus.aiops.eval.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.llm.IncidentTraceContext;
import com.nexus.aiops.core.react.JsonExtractHelper;
import com.nexus.aiops.core.state.StateModels.RootCauseReport;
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
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Baseline 1 (SINGLE_AGENT_RAW):
 * A single ReAct agent directly mounting all 13 read-only MCP tools with raw uncompressed
 * snapshot outputs — no dynamic triage, no parallel specialist isolation, no L1/L2/L3 compression,
 * and no JSON Schema self-repair retries.
 */
@Component
public class SingleAgentRawRunner implements ArchitectureEvalRunner {

    private static final Logger log = LoggerFactory.getLogger(SingleAgentRawRunner.class);
    public static final int MAX_TURNS = 8;

    private static final String SYSTEM_PROMPT = """
            You are a single monolithic AIOps troubleshooting agent with direct access to all 13 observability tools
            (logs, MySQL slow SQL/EXPLAIN, Git commits/diffs/blame, Prometheus RED/JVM/thread-pool/LLM-gateway metrics).
            Investigate the incident, call relevant read-only tools as needed, and produce a final RootCauseReport JSON in Chinese.

            Valid rootCauseCategory values:
            SLOW_SQL | CODE_BUG_COMMIT | THREAD_POOL_EXHAUSTION | BAD_CONFIG | LLM_GATEWAY_FAULT | COMPOUND_FAULT | UNKNOWN

            Available HIGH_RISK_WRITE remediation tools in mcp-ops-server (for PROPOSAL ONLY):
            1. rollback_runtime_config(targetService, configKey, rollbackValue, reason)
            2. apply_endpoint_rate_limit(targetService, endpoint, qpsLimit, durationSeconds, reason)
            3. reset_business_thread_pool(targetService, poolName, newMaxPoolSize, downstreamTimeoutMs, purgeQueuedTasks, reason)
            4. switch_gateway_degrade_policy(targetService, policyMode, fallbackRouteAlias, reason)

            When finished investigating, output ONLY a single valid JSON object (no markdown fences):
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

    private final ChatModel reasoningChatModel;
    private final ObjectMapper objectMapper;
    private final ToolCallingManager toolCallingManager;

    public SingleAgentRawRunner(
            @Qualifier("reasoningChatModel") ChatModel reasoningChatModel,
            ObjectMapper objectMapper
    ) {
        this.reasoningChatModel = reasoningChatModel;
        this.objectMapper = objectMapper;
        this.toolCallingManager = ToolCallingManager.builder().build();
    }

    @Override
    public ArchitectureVariant variant() {
        return ArchitectureVariant.SINGLE_AGENT_RAW;
    }

    @Override
    public EvalExecutionOutput execute(EvalCase evalCase) {
        long startMs = System.currentTimeMillis();
        String threadId = "eval-single-" + evalCase.caseId() + "-" + UUID.randomUUID().toString().substring(0, 8);
        SnapshotReplayToolCallbackProvider provider = new SnapshotReplayToolCallbackProvider(evalCase, false, objectMapper);

        int totalTokens = 0;
        String lastText = "";
        String errorMsg = null;

        try {
            List<Message> messages = new ArrayList<>();
            messages.add(new SystemMessage(SYSTEM_PROMPT));
            messages.add(new UserMessage(buildUserPrompt(evalCase)));

            ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                    .toolCallbacks(provider.getAllTools())
                    .internalToolExecutionEnabled(false)
                    .build();

            for (int turn = 0; turn < MAX_TURNS; turn++) {
                Prompt prompt = new Prompt(messages, options);
                ChatResponse response = IncidentTraceContext.withContext(
                        threadId, "SingleAgentRaw", () -> reasoningChatModel.call(prompt));
                totalTokens += extractTokens(response);

                if (response == null || response.getResult() == null) {
                    break;
                }
                if (!response.hasToolCalls()) {
                    lastText = safeOutputText(response);
                    if (!lastText.isBlank()) {
                        messages.add(new AssistantMessage(lastText));
                    }
                    break;
                }
                ToolExecutionResult toolResult = toolCallingManager.executeToolCalls(prompt, response);
                messages = new ArrayList<>(toolResult.conversationHistory());
            }

            RootCauseReport parsed = JsonExtractHelper.tryParse(objectMapper, lastText, RootCauseReport.class).orElse(null);
            if (parsed == null) {
                if (!messages.isEmpty() && messages.get(messages.size() - 1) instanceof UserMessage) {
                    messages.add(new AssistantMessage("{}"));
                }
                messages.add(new UserMessage("Stop calling tools. Output ONLY the final RootCauseReport JSON object now."));
                Prompt finalPrompt = new Prompt(messages);
                ChatResponse finalResp = IncidentTraceContext.withContext(
                        threadId, "SingleAgentRaw", () -> reasoningChatModel.call(finalPrompt));
                totalTokens += extractTokens(finalResp);
                lastText = safeOutputText(finalResp);
                parsed = JsonExtractHelper.tryParse(objectMapper, lastText, RootCauseReport.class).orElse(null);
            }

            RootCauseReport finalReport = parsed != null
                    ? sanitizeReport(parsed, evalCase)
                    : fallbackReport(evalCase, lastText);

            return new EvalExecutionOutput(
                    threadId,
                    finalReport,
                    provider.getCalledTools(),
                    provider.getTotalToolCalls(),
                    totalTokens,
                    System.currentTimeMillis() - startMs,
                    null
            );
        } catch (Exception ex) {
            errorMsg = ex.getMessage();
            log.warn("SingleAgentRawRunner failed for {}: {}", evalCase.caseId(), ex.getMessage());
            return new EvalExecutionOutput(
                    threadId,
                    fallbackReport(evalCase, "Execution error: " + ex.getMessage()),
                    provider.getCalledTools(),
                    provider.getTotalToolCalls(),
                    totalTokens,
                    System.currentTimeMillis() - startMs,
                    errorMsg
            );
        }
    }

    private static String buildUserPrompt(EvalCase evalCase) {
        String service = evalCase.targetService() != null ? evalCase.targetService() : "target-demo-service";
        String query = evalCase.alertInput() != null ? evalCase.alertInput().query() : evalCase.title();
        return "Target Service: " + service + "\nIncident Description:\n" + query;
    }

    private static RootCauseReport sanitizeReport(RootCauseReport r, EvalCase evalCase) {
        String cat = (r.rootCauseCategory() == null || r.rootCauseCategory().isBlank()) ? "UNKNOWN" : r.rootCauseCategory().trim();
        String title = (r.summaryTitle() == null || r.summaryTitle().isBlank()) ? evalCase.title() : r.summaryTitle();
        String detail = r.rootCauseDetail() == null ? "" : r.rootCauseDetail();
        boolean highRisk = r.requiresHighRiskAction() && r.proposedAction() != null;
        return new RootCauseReport(
                cat,
                title,
                detail,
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
                "SingleAgentRaw 解析失败降级报告",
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
