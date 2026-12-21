package com.nexus.aiops.core.nodes;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.context.RootCauseSchemaValidator;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.event.SseEventType;
import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.llm.IncidentTraceContext;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.StateModels.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 3. SummaryNode (reasoning-pro): synthesizes cross-source evidence into a strict
 * RootCauseReport with JSON Schema & ops-tool whitelist validation, up to 2 error-feedback
 * self-repair retries, and graceful fallback when all 3 attempts fail.
 */
@Component
public class SummaryNode implements NodeAction {

    private static final Logger log = LoggerFactory.getLogger(SummaryNode.class);
    public static final String NODE_NAME = "SummaryNode";
    public static final int MAX_SELF_REPAIR_RETRIES = 2;

    private static final String SYSTEM_PROMPT = """
            You are the Principal SRE Root Cause Synthesis Agent (SummaryNode) in Nexus AIOps.
            Cross-correlate the structured DiagnosticEvidence cards from parallel specialists (LOG, SQL, GIT, METRICS)
            to produce a concise, accurate, evidence-backed RootCauseReport in Chinese.

            Valid rootCauseCategory values:
            SLOW_SQL | CODE_BUG_COMMIT | THREAD_POOL_EXHAUSTION | BAD_CONFIG | LLM_GATEWAY_FAULT | COMPOUND_FAULT | UNKNOWN

            Available HIGH_RISK_WRITE remediation tools in mcp-ops-server (for PROPOSAL ONLY — human approval required):
            1. rollback_runtime_config(targetService, configKey, rollbackValue, reason)
               - whitelisted configKeys: order.search.useIndexedQuery ("true"), order.promo.v2.enabled ("false"), order.search.maxPageSize ("100")
            2. apply_endpoint_rate_limit(targetService, endpoint, qpsLimit, durationSeconds, reason)
            3. reset_business_thread_pool(targetService, poolName, newMaxPoolSize, downstreamTimeoutMs, purgeQueuedTasks, reason)
            4. switch_gateway_degrade_policy(targetService, policyMode, fallbackRouteAlias, reason)
               - policyMode: SWITCH_FALLBACK_MODEL | ENABLE_LOCAL_RULE_FALLBACK
               - fallbackRouteAlias: logical route alias in aegis-llm-gateway (e.g. "fast-chat" or "mock-chat", NEVER a physical channelName like "deepseek-flash-primary")

            Output ONLY a single valid JSON object (no markdown fences) matching this exact schema:
            {
              "rootCauseCategory": "ONE_OF_THE_VALID_CATEGORIES",
              "summaryTitle": "concise Chinese incident title",
              "rootCauseDetail": "detailed cross-source causal chain referencing concrete evidence (stack lines, commits, SQL EXPLAIN, metrics)",
              "overallConfidence": 0.0 to 1.0,
              "affectedService": "target-demo-service",
              "alignedTimeline": [{"timestamp":"...", "source":"GIT|METRICS|LOG|SQL", "description":"..."}],
              "manualAdviceList": ["long-term engineering fix 1", "long-term engineering fix 2"],
              "requiresHighRiskAction": true or false,
              "proposedAction": null or {
                "mcpServer": "mcp-ops-server",
                "toolName": "exact tool name from list above",
                "toolArgs": { ...exact parameter map... },
                "riskLevel": "HIGH_RISK_WRITE",
                "impactSummary": "clear Chinese impact & rollback explanation"
              }
            }
            """;

    private final ChatModel reasoningChatModel;
    private final ObjectMapper objectMapper;
    private final EventListenerRegistry listenerRegistry;
    private final RootCauseSchemaValidator schemaValidator;

    @Autowired
    public SummaryNode(
            @Qualifier("reasoningChatModel") ChatModel reasoningChatModel,
            ObjectMapper objectMapper,
            EventListenerRegistry listenerRegistry
    ) {
        this(reasoningChatModel, objectMapper, listenerRegistry, new RootCauseSchemaValidator(objectMapper));
    }

    public SummaryNode(
            ChatModel reasoningChatModel,
            ObjectMapper objectMapper,
            EventListenerRegistry listenerRegistry,
            RootCauseSchemaValidator schemaValidator
    ) {
        this.reasoningChatModel = reasoningChatModel;
        this.objectMapper = objectMapper;
        this.listenerRegistry = listenerRegistry;
        this.schemaValidator = schemaValidator != null
                ? schemaValidator : new RootCauseSchemaValidator(objectMapper);
    }

    @Override
    public Map<String, Object> apply(OverAllState state) {
        String threadId = state.value(GraphStateKeys.THREAD_ID, String.class).orElse("unknown");
        String rawQuery = state.value(GraphStateKeys.RAW_QUERY, String.class).orElse("");
        EvidenceBundle bundle = state.value(GraphStateKeys.MERGED_EVIDENCE_BUNDLE, EvidenceBundle.class).orElse(null);

        long totalStart = System.currentTimeMillis();
        String bundleJson;
        try {
            bundleJson = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(bundle);
        } catch (Exception e) {
            bundleJson = String.valueOf(bundle);
        }

        String userPrompt = "Original Incident Query:\n" + rawQuery + "\n\nMerged Multi-Source Evidence Bundle:\n" + bundleJson;
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(SYSTEM_PROMPT));
        messages.add(new UserMessage(userPrompt));

        int totalTokens = 0;
        String lastRawOutput = "";
        RootCauseReport validatedReport = null;

        for (int attempt = 0; attempt <= MAX_SELF_REPAIR_RETRIES; attempt++) {
            long attemptStart = System.currentTimeMillis();
            Prompt prompt = new Prompt(List.copyOf(messages));
            ChatResponse response = IncidentTraceContext.withContext(
                    threadId, NODE_NAME, () -> reasoningChatModel.call(prompt));
            long attemptLatencyMs = System.currentTimeMillis() - attemptStart;
            int attemptTokens = extractTokens(response);
            totalTokens += attemptTokens;

            lastRawOutput = safeOutputText(response);
            RootCauseSchemaValidator.ValidationResult validation = schemaValidator.validate(lastRawOutput);
            if (validation.valid()) {
                validatedReport = sanitizeReport(validation.report(), bundle);
                break;
            }

            log.warn("SummaryNode schema validation failed (attempt {}/{}, threadId={}): [{}] {}",
                    attempt + 1, MAX_SELF_REPAIR_RETRIES + 1, threadId,
                    validation.fieldPath(), validation.errorMessage());

            if (attempt < MAX_SELF_REPAIR_RETRIES) {
                emitValidationRetryEvent(
                        threadId,
                        attempt + 1,
                        validation.fieldPath(),
                        validation.errorMessage(),
                        attemptTokens,
                        attemptLatencyMs
                );
                messages.add(new AssistantMessage(lastRawOutput.isBlank() ? "{}" : lastRawOutput));
                messages.add(new UserMessage(buildRepairPrompt(validation.fieldPath(), validation.errorMessage())));
            }
        }

        boolean usedFallback = false;
        if (validatedReport == null) {
            usedFallback = true;
            validatedReport = fallbackReport(bundle, lastRawOutput);
        }

        long totalLatencyMs = System.currentTimeMillis() - totalStart;
        Map<String, Object> completionPayload = new LinkedHashMap<>();
        completionPayload.put("rootCauseCategory", validatedReport.rootCauseCategory());
        completionPayload.put("summaryTitle", validatedReport.summaryTitle());
        completionPayload.put("requiresHighRiskAction", validatedReport.requiresHighRiskAction());
        completionPayload.put("latencyMs", totalLatencyMs);
        if (usedFallback) {
            completionPayload.put("gracefulFallback", true);
        }

        listenerRegistry.get(threadId).onEvent(IncidentEvent.nodeTransition(
                threadId, SseEventType.EVIDENCE_MERGED, NODE_NAME, "reasoning-pro",
                "根因归纳完成: [" + validatedReport.rootCauseCategory() + "] " + validatedReport.summaryTitle(),
                totalTokens, totalLatencyMs, completionPayload));

        int prevTokens = state.value(GraphStateKeys.TOTAL_TOKENS_USED, Integer.class).orElse(0);
        Map<String, Object> updates = new LinkedHashMap<>();
        updates.put(GraphStateKeys.ROOT_CAUSE_REPORT, validatedReport);
        updates.put(GraphStateKeys.TOTAL_TOKENS_USED, prevTokens + totalTokens);
        return updates;
    }

    private void emitValidationRetryEvent(
            String threadId,
            int retryAttempt,
            String fieldPath,
            String errorMessage,
            int tokensUsed,
            long latencyMs
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("retryAttempt", retryAttempt);
        payload.put("maxRetries", MAX_SELF_REPAIR_RETRIES);
        payload.put("fieldPath", fieldPath);
        payload.put("errorMessage", errorMessage);
        payload.put("status", "VALIDATION_RETRY");
        payload.put("latencyMs", latencyMs);

        listenerRegistry.get(threadId).onEvent(new IncidentEvent(
                threadId,
                SseEventType.EVIDENCE_MERGED,
                NODE_NAME,
                retryAttempt,
                "LLM_INFERENCE",
                "reasoning-pro",
                null,
                null,
                null,
                "Schema校验失败，触发自修复重试 (" + retryAttempt + "/" + MAX_SELF_REPAIR_RETRIES + "): [" + fieldPath + "] " + errorMessage,
                false,
                tokensUsed,
                latencyMs,
                "VALIDATION_RETRY",
                payload,
                Instant.now()
        ));
    }

    static String buildRepairPrompt(String fieldPath, String errorMessage) {
        return "Your previous JSON output failed schema validation at field [" + fieldPath + "]: " + errorMessage
                + ". Valid ops tools are [rollback_runtime_config, apply_endpoint_rate_limit, reset_business_thread_pool, switch_gateway_degrade_policy]. Output ONLY corrected valid JSON.";
    }

    private static RootCauseReport sanitizeReport(RootCauseReport r, EvidenceBundle bundle) {
        List<TimelineEvent> timeline = (r.alignedTimeline() != null && !r.alignedTimeline().isEmpty())
                ? r.alignedTimeline()
                : (bundle != null && bundle.alignedTimeline() != null ? bundle.alignedTimeline() : List.of());
        boolean highRisk = r.requiresHighRiskAction() && r.proposedAction() != null;
        return new RootCauseReport(
                r.rootCauseCategory(),
                r.summaryTitle(),
                r.rootCauseDetail(),
                Math.max(0.0, Math.min(1.0, r.overallConfidence())),
                r.affectedService(),
                timeline,
                r.manualAdviceList(),
                highRisk,
                highRisk ? r.proposedAction() : null
        );
    }

    private static RootCauseReport fallbackReport(EvidenceBundle bundle, String rawText) {
        List<String> summaries = new ArrayList<>();
        if (bundle != null && bundle.evidences() != null) {
            for (DiagnosticEvidence e : bundle.evidences()) {
                StringBuilder sb = new StringBuilder("[").append(e.source()).append("] ").append(e.headline());
                if (e.keyFindings() != null && !e.keyFindings().isEmpty()) {
                    sb.append(" (").append(String.join("; ", e.keyFindings())).append(")");
                }
                summaries.add(sb.toString());
            }
        }
        if (summaries.isEmpty()) {
            summaries.add("请结合各专家节点原始诊断信息进行人工复核");
        }
        String detail = (rawText == null || rawText.isBlank())
                ? String.join("; ", summaries)
                : String.join("; ", summaries) + "\n\nRaw LLM Output:\n" + rawText;
        return new RootCauseReport(
                "UNKNOWN",
                "根因汇总降级报告（保留原始多源证据）",
                detail,
                0.3,
                bundle != null && bundle.targetService() != null ? bundle.targetService() : "target-demo-service",
                bundle != null && bundle.alignedTimeline() != null ? bundle.alignedTimeline() : List.of(),
                List.copyOf(summaries),
                false,
                null
        );
    }

    private static String safeOutputText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return "";
        }
        String text = response.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    private static int extractTokens(ChatResponse response) {
        if (response == null || response.getMetadata() == null || response.getMetadata().getUsage() == null) {
            return 0;
        }
        Integer total = response.getMetadata().getUsage().getTotalTokens();
        return total == null ? 0 : total;
    }
}
