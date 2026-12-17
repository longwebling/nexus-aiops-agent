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
import com.nexus.aiops.core.state.StateModels.EvidenceSource;
import com.nexus.aiops.core.state.StateModels.IncidentTimeWindow;
import com.nexus.aiops.core.state.StateModels.TriageDecision;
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
 * 1. TriageNode (fast-chat): parses alert/user query and dynamically selects 1..4
 * specialist branches to run in parallel (defaults to all 4 when ambiguous).
 */
@Component
public class TriageNode implements NodeAction {

    public static final String NODE_NAME = "TriageNode";

    private static final String SYSTEM_PROMPT = """
            You are the Triage Router Agent in an enterprise AIOps troubleshooting platform (Nexus AIOps).
            Analyze the incoming incident query or alert payload and decide which specialist agents should investigate in parallel.
            Available specialist branches:
            - LOG: error logs, Java exception stack traces, traceId chains
            - SQL: MySQL slow_log, EXPLAIN plans, missing indexes, active DB locks/sessions
            - GIT: recent code/config commits, unified diffs, git blame on exception lines
            - METRICS: Prometheus RED metrics (QPS/5xx/P99), JVM heap/GC, thread pools, HikariCP, and upstream aegis-llm-gateway 429/504 metrics

            Rules:
            1. Select 1 to 4 relevant branches in activeAgents. If the symptoms are ambiguous or could be a compound fault, select all 4 ["LOG","SQL","GIT","METRICS"].
            2. Output ONLY a single valid JSON object (no markdown fences) matching:
            {
              "severity": "P0|P1|P2",
              "targetService": "service name (default target-demo-service)",
              "suspectEndpoints": ["/api/..."],
              "activeAgents": ["LOG", "SQL", "GIT", "METRICS"],
              "hypothesis": "concise Chinese initial hypothesis"
            }
            """;

    private final ChatModel fastChatModel;
    private final ObjectMapper objectMapper;
    private final EventListenerRegistry listenerRegistry;

    public TriageNode(
            @Qualifier("fastChatModel") ChatModel fastChatModel,
            ObjectMapper objectMapper,
            EventListenerRegistry listenerRegistry
    ) {
        this.fastChatModel = fastChatModel;
        this.objectMapper = objectMapper;
        this.listenerRegistry = listenerRegistry;
    }

    @Override
    public Map<String, Object> apply(OverAllState state) {
        String threadId = state.value(GraphStateKeys.THREAD_ID, String.class).orElse("unknown");
        String rawQuery = state.value(GraphStateKeys.RAW_QUERY, String.class).orElse("");
        String defaultService = state.value(GraphStateKeys.TARGET_SERVICE, String.class).orElse("target-demo-service");
        IncidentTimeWindow window = state.value(GraphStateKeys.TIME_WINDOW, IncidentTimeWindow.class).orElse(null);

        long start = System.currentTimeMillis();
        String userPrompt = String.format(
                "Target Service Hint: %s\nTime Window: %s\nIncident Description:\n%s",
                defaultService,
                window == null ? "last 15 minutes" : window.startTime() + " to " + window.endTime(),
                rawQuery
        );

        Prompt prompt = new Prompt(List.of(new SystemMessage(SYSTEM_PROMPT), new UserMessage(userPrompt)));
        ChatResponse response = IncidentTraceContext.withContext(threadId, NODE_NAME, () -> fastChatModel.call(prompt));
        long latencyMs = System.currentTimeMillis() - start;

        int tokens = extractTokens(response);
        String text = (response != null && response.getResult() != null && response.getResult().getOutput() != null)
                ? response.getResult().getOutput().getText() : "";

        TriageDecision decision = JsonExtractHelper.tryParse(objectMapper, text, TriageDecision.class)
                .map(d -> sanitizeDecision(d, defaultService))
                .orElseGet(() -> fallbackDecision(defaultService, rawQuery));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("severity", decision.severity());
        payload.put("targetService", decision.targetService());
        payload.put("suspectEndpoints", decision.suspectEndpoints());
        payload.put("activeAgents", decision.activeAgents().stream().map(Enum::name).toList());
        payload.put("hypothesis", decision.hypothesis());
        payload.put("latencyMs", latencyMs);

        listenerRegistry.get(threadId).onEvent(IncidentEvent.nodeTransition(
                threadId, SseEventType.TRIAGE_COMPLETED, NODE_NAME, "fast-chat",
                "路由完成，激活专家分支: " + decision.activeAgents(), tokens, latencyMs, payload));

        int prevTokens = state.value(GraphStateKeys.TOTAL_TOKENS_USED, Integer.class).orElse(0);
        Map<String, Object> updates = new LinkedHashMap<>();
        updates.put(GraphStateKeys.TRIAGE_DECISION, decision);
        updates.put(GraphStateKeys.TOTAL_TOKENS_USED, prevTokens + tokens);
        return updates;
    }

    private static TriageDecision sanitizeDecision(TriageDecision d, String defaultService) {
        String sev = (d.severity() == null || d.severity().isBlank()) ? "P1" : d.severity();
        String svc = (d.targetService() == null || d.targetService().isBlank()) ? defaultService : d.targetService();
        List<String> endpoints = d.suspectEndpoints() == null ? List.of() : d.suspectEndpoints();
        List<EvidenceSource> agents = (d.activeAgents() == null || d.activeAgents().isEmpty())
                ? List.of(EvidenceSource.LOG, EvidenceSource.SQL, EvidenceSource.GIT, EvidenceSource.METRICS)
                : d.activeAgents().stream().distinct().toList();
        String hyp = (d.hypothesis() == null || d.hypothesis().isBlank()) ? "多维度并行排查根因" : d.hypothesis();
        return new TriageDecision(sev, svc, endpoints, agents, hyp);
    }

    private static TriageDecision fallbackDecision(String defaultService, String rawQuery) {
        return new TriageDecision(
                "P1",
                defaultService,
                List.of(),
                List.of(EvidenceSource.LOG, EvidenceSource.SQL, EvidenceSource.GIT, EvidenceSource.METRICS),
                "告警信息较宽泛，默认激活全部 4 个专家并行取证: " + (rawQuery.length() > 80 ? rawQuery.substring(0, 80) : rawQuery)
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
