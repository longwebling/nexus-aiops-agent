package com.nexus.aiops.core.nodes;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.event.SseEventType;
import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.llm.IncidentTraceContext;
import com.nexus.aiops.core.react.JsonExtractHelper;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.StateModels.*;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 3. SummaryNode (reasoning-pro): synthesizes cross-source evidence into a strict
 * RootCauseReport and optionally proposes (never directly executes) a high-risk mcp-ops-server action.
 */
@Component
public class SummaryNode implements NodeAction {

    public static final String NODE_NAME = "SummaryNode";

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

    public SummaryNode(
            @Qualifier("reasoningChatModel") ChatModel reasoningChatModel,
            ObjectMapper objectMapper,
            EventListenerRegistry listenerRegistry
    ) {
        this.reasoningChatModel = reasoningChatModel;
        this.objectMapper = objectMapper;
        this.listenerRegistry = listenerRegistry;
    }

    @Override
    public Map<String, Object> apply(OverAllState state) {
        String threadId = state.value(GraphStateKeys.THREAD_ID, String.class).orElse("unknown");
        String rawQuery = state.value(GraphStateKeys.RAW_QUERY, String.class).orElse("");
        EvidenceBundle bundle = state.value(GraphStateKeys.MERGED_EVIDENCE_BUNDLE, EvidenceBundle.class).orElse(null);

        long start = System.currentTimeMillis();
        String bundleJson;
        try {
            bundleJson = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(bundle);
        } catch (Exception e) {
            bundleJson = String.valueOf(bundle);
        }

        String userPrompt = "Original Incident Query:\n" + rawQuery + "\n\nMerged Multi-Source Evidence Bundle:\n" + bundleJson;
        Prompt prompt = new Prompt(List.of(new SystemMessage(SYSTEM_PROMPT), new UserMessage(userPrompt)));

        ChatResponse response = IncidentTraceContext.withContext(
                threadId, NODE_NAME, () -> reasoningChatModel.call(prompt));
        long latencyMs = System.currentTimeMillis() - start;
        int tokens = extractTokens(response);
        String text = (response != null && response.getResult() != null && response.getResult().getOutput() != null)
                ? response.getResult().getOutput().getText() : "";

        RootCauseReport report = JsonExtractHelper.tryParse(objectMapper, text, RootCauseReport.class)
                .map(r -> sanitizeReport(r, bundle))
                .orElseGet(() -> fallbackReport(bundle, text));

        listenerRegistry.get(threadId).onEvent(IncidentEvent.nodeTransition(
                threadId, SseEventType.EVIDENCE_MERGED, NODE_NAME, "reasoning-pro",
                "根因归纳完成: [" + report.rootCauseCategory() + "] " + report.summaryTitle(),
                tokens, latencyMs,
                Map.of("rootCauseCategory", report.rootCauseCategory(),
                        "summaryTitle", report.summaryTitle(),
                        "requiresHighRiskAction", report.requiresHighRiskAction(),
                        "latencyMs", latencyMs)));

        int prevTokens = state.value(GraphStateKeys.TOTAL_TOKENS_USED, Integer.class).orElse(0);
        Map<String, Object> updates = new LinkedHashMap<>();
        updates.put(GraphStateKeys.ROOT_CAUSE_REPORT, report);
        updates.put(GraphStateKeys.TOTAL_TOKENS_USED, prevTokens + tokens);
        return updates;
    }

    private static RootCauseReport sanitizeReport(RootCauseReport r, EvidenceBundle bundle) {
        String category = (r.rootCauseCategory() == null || r.rootCauseCategory().isBlank()) ? "UNKNOWN" : r.rootCauseCategory();
        String title = (r.summaryTitle() == null || r.summaryTitle().isBlank()) ? "排障根因分析报告" : r.summaryTitle();
        String detail = (r.rootCauseDetail() == null || r.rootCauseDetail().isBlank()) ? title : r.rootCauseDetail();
        String svc = (r.affectedService() == null || r.affectedService().isBlank())
                ? (bundle != null ? bundle.targetService() : "target-demo-service") : r.affectedService();
        List<TimelineEvent> timeline = (r.alignedTimeline() != null && !r.alignedTimeline().isEmpty())
                ? r.alignedTimeline() : (bundle != null ? bundle.alignedTimeline() : List.of());
        List<String> advice = r.manualAdviceList() != null ? r.manualAdviceList() : List.of();
        boolean highRisk = r.requiresHighRiskAction() && r.proposedAction() != null;
        return new RootCauseReport(
                category, title, detail,
                Math.max(0.0, Math.min(1.0, r.overallConfidence())),
                svc, timeline, advice, highRisk, highRisk ? r.proposedAction() : null
        );
    }

    private static RootCauseReport fallbackReport(EvidenceBundle bundle, String rawText) {
        List<String> summaries = bundle == null ? List.of() : bundle.evidences().stream()
                .map(e -> "[" + e.source() + "] " + e.headline())
                .toList();
        return new RootCauseReport(
                "UNKNOWN",
                "根因汇总降级报告（保留原始多源证据）",
                (rawText == null || rawText.isBlank()) ? String.join("; ", summaries) : rawText,
                0.3,
                bundle != null ? bundle.targetService() : "target-demo-service",
                bundle != null ? bundle.alignedTimeline() : List.of(),
                summaries,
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
}
