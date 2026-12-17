package com.nexus.aiops.core.react;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.event.IncidentEventListener;
import com.nexus.aiops.core.llm.IncidentTraceContext;
import com.nexus.aiops.core.state.StateModels.DiagnosticEvidence;
import com.nexus.aiops.core.state.StateModels.EvidenceSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Explicit, bounded ReAct loop driver using Spring AI ToolCallingManager with
 * internalToolExecutionEnabled(false). Enforces max 4 tool steps per specialist,
 * tracks per-turn tokens, emits real-time MCP tool events, and guarantees a structured
 * DiagnosticEvidence output.
 */
@Component
public class SpecialistReActRunner {

    private static final Logger log = LoggerFactory.getLogger(SpecialistReActRunner.class);
    public static final int DEFAULT_MAX_TOOL_STEPS = 4;

    private final ChatModel fastChatModel;
    private final ToolCallingManager toolCallingManager;
    private final ObjectMapper objectMapper;

    public record SpecialistRunResult(
            DiagnosticEvidence evidence,
            int stepsExecuted,
            int tokensUsed,
            Set<String> toolFingerprints
    ) {
    }

    public SpecialistReActRunner(
            @Qualifier("fastChatModel") ChatModel fastChatModel,
            ObjectMapper objectMapper
    ) {
        this.fastChatModel = fastChatModel;
        this.toolCallingManager = ToolCallingManager.builder().build();
        this.objectMapper = objectMapper;
    }

    public SpecialistRunResult run(
            String threadId,
            String agentName,
            EvidenceSource source,
            String mcpServer,
            String systemPrompt,
            String userPrompt,
            List<ToolCallback> rawTools,
            int maxSteps,
            IncidentEventListener eventListener
    ) {
        AtomicInteger stepCounter = new AtomicInteger(0);
        Set<String> fingerprints = ConcurrentHashMap.newKeySet();
        int totalTokens = 0;

        List<ToolCallback> tracedTools = rawTools.stream()
                .map(t -> (ToolCallback) new TracingToolCallback(
                        t, threadId, agentName, mcpServer, stepCounter, fingerprints, eventListener, objectMapper))
                .toList();

        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(systemPrompt));
        messages.add(new UserMessage(userPrompt));

        ToolCallingChatOptions withToolsOptions = ToolCallingChatOptions.builder()
                .toolCallbacks(tracedTools)
                .internalToolExecutionEnabled(false)
                .build();

        String lastAssistantText = "";
        int effectiveMax = Math.max(1, maxSteps);

        for (int turn = 0; turn < effectiveMax; turn++) {
            Prompt prompt = new Prompt(messages, withToolsOptions);
            ChatResponse response = IncidentTraceContext.withContext(
                    threadId, agentName, () -> fastChatModel.call(prompt));
            totalTokens += extractTokens(response);

            if (response == null || response.getResult() == null) {
                break;
            }
            if (!response.hasToolCalls()) {
                lastAssistantText = safeOutputText(response);
                break;
            }

            // Execute tool calls via ToolCallingManager (triggers TracingToolCallback)
            ToolExecutionResult toolResult = toolCallingManager.executeToolCalls(prompt, response);
            messages = new ArrayList<>(toolResult.conversationHistory());

            if (stepCounter.get() >= effectiveMax) {
                log.info("{} reached max tool step limit ({}), forcing final evidence synthesis", agentName, effectiveMax);
                break;
            }
        }

        // If the loop ended after tool execution (or without valid JSON), run one final tool-free synthesis turn
        Optional<DiagnosticEvidence> parsed = parseEvidence(lastAssistantText, source, agentName);
        if (parsed.isEmpty()) {
            messages.add(new UserMessage(buildFinalSynthesisInstruction(source, agentName)));
            Prompt finalPrompt = new Prompt(messages);
            ChatResponse finalResp = IncidentTraceContext.withContext(
                    threadId, agentName, () -> fastChatModel.call(finalPrompt));
            totalTokens += extractTokens(finalResp);
            lastAssistantText = safeOutputText(finalResp);
            parsed = parseEvidence(lastAssistantText, source, agentName);
        }

        final String finalAssistantText = lastAssistantText;
        DiagnosticEvidence finalEvidence = parsed.orElseGet(() -> fallbackEvidence(source, agentName, finalAssistantText));
        return new SpecialistRunResult(finalEvidence, stepCounter.get(), totalTokens, Set.copyOf(fingerprints));
    }

    private Optional<DiagnosticEvidence> parseEvidence(String text, EvidenceSource source, String agentName) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        return JsonExtractHelper.tryParse(objectMapper, text, DiagnosticEvidence.class)
                .map(ev -> new DiagnosticEvidence(
                        source,
                        agentName,
                        ev.anomalyDetected(),
                        Math.max(0.0, Math.min(1.0, ev.confidence())),
                        ev.firstAnomalyTime(),
                        ev.headline() != null && !ev.headline().isBlank() ? ev.headline() : agentName + " 诊断完成",
                        ev.keyFindings() != null ? ev.keyFindings() : List.of(),
                        trimSnippet(ev.rawSnippetSummary())
                ));
    }

    private DiagnosticEvidence fallbackEvidence(EvidenceSource source, String agentName, String rawText) {
        String snippet = trimSnippet(rawText == null ? "未获得模型结构化输出" : rawText);
        return new DiagnosticEvidence(
                source,
                agentName,
                false,
                0.3,
                Instant.now(),
                agentName + " 输出非标准 JSON，已保留原始诊断摘要",
                List.of(snippet.length() > 200 ? snippet.substring(0, 200) : snippet),
                snippet
        );
    }

    private static String buildFinalSynthesisInstruction(EvidenceSource source, String agentName) {
        return """
                You have collected sufficient tool evidence. Do NOT call any more tools.
                Output ONLY a single valid JSON object matching this exact schema (no markdown fences):
                {
                  "source": "%s",
                  "agentName": "%s",
                  "anomalyDetected": true or false,
                  "confidence": 0.0 to 1.0,
                  "firstAnomalyTime": "ISO-8601 UTC timestamp or null",
                  "headline": "concise Chinese one-sentence finding (<= 100 chars)",
                  "keyFindings": ["quantitative finding 1", "quantitative finding 2"],
                  "rawSnippetSummary": "key stack trace / SQL EXPLAIN / Git diff / metric summary (<= 1200 chars)"
                }
                """.formatted(source.name(), agentName);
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

    private static String trimSnippet(String snippet) {
        if (snippet == null) {
            return "";
        }
        return snippet.length() > 1500 ? snippet.substring(0, 1500) + "...[truncated]" : snippet;
    }
}
