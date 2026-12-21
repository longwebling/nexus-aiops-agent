package com.nexus.aiops.core.react;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.context.ToolOutputTruncator;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.event.IncidentEventListener;
import com.nexus.aiops.core.guardrail.AgentRunGuardrailState;
import com.nexus.aiops.core.guardrail.CanonicalToolFingerprint;
import com.nexus.aiops.core.guardrail.GlobalStepBudgetRegistry;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Intercepting ToolCallback wrapper enforcing:
 * 1) Loop-break / budget short-circuiting
 * 2) Canonical (toolName, argsSha256) duplicate call warning (2nd) & hard block (3rd+)
 * 3) Per-agent step cap BEFORE shared global step budget
 * 4) Consecutive error loop-breaking (>= 2) & L2 output truncation (4,000 chars)
 */
public class TracingToolCallback implements ToolCallback {

    public static final int L2_MAX_RESULT_CHARS = ToolOutputTruncator.L2_MAX_RESULT_CHARS;

    private final ToolCallback delegate;
    private final String threadId;
    private final String agentName;
    private final String mcpServer;
    private final AtomicInteger stepCounter;
    private final Set<String> fingerprints;
    private final IncidentEventListener eventListener;
    private final ObjectMapper objectMapper;
    private final AgentRunGuardrailState guardrailState;

    public TracingToolCallback(
            ToolCallback delegate,
            String threadId,
            String agentName,
            String mcpServer,
            AtomicInteger stepCounter,
            Set<String> fingerprints,
            IncidentEventListener eventListener,
            ObjectMapper objectMapper
    ) {
        this(delegate, threadId, agentName, mcpServer, stepCounter, fingerprints, eventListener, objectMapper,
                new AgentRunGuardrailState(threadId, SpecialistReActRunner.DEFAULT_MAX_TOOL_STEPS,
                        GlobalStepBudgetRegistry.DEFAULT_MAX_GLOBAL_STEPS, null));
    }

    public TracingToolCallback(
            ToolCallback delegate,
            String threadId,
            String agentName,
            String mcpServer,
            AtomicInteger stepCounter,
            Set<String> fingerprints,
            IncidentEventListener eventListener,
            ObjectMapper objectMapper,
            AgentRunGuardrailState guardrailState
    ) {
        this.delegate = delegate;
        this.threadId = threadId;
        this.agentName = agentName;
        this.mcpServer = mcpServer;
        this.stepCounter = stepCounter;
        this.fingerprints = fingerprints;
        this.eventListener = eventListener;
        this.objectMapper = objectMapper;
        this.guardrailState = guardrailState;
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
        String toolName = delegate.getToolDefinition().name();

        // 1) Short-circuit immediately if loop-break or step budget is already triggered
        if (guardrailState.isLoopBreakTriggered()) {
            return "BLOCKED: Loop break triggered for " + toolName
                    + ". Stop calling tools and synthesize final DiagnosticEvidence immediately.";
        }
        if (guardrailState.isBudgetExhausted()) {
            return budgetExceededMessage();
        }

        // 2) Canonical (toolName, argsSha256) duplicate call check — never consumes step budgets or hits delegate
        String argsSha256 = CanonicalToolFingerprint.argsSha256(objectMapper, toolInput);
        int duplicateAttempt = guardrailState.recordDuplicateAttempt(toolName, argsSha256);
        Map<String, Object> parsedArgs = parseArgs(toolInput);

        if (duplicateAttempt == 2) {
            String warnMsg = "WARN: Duplicate tool call with identical arguments for " + toolName
                    + ". Reuse previous output and proceed to conclusion.";
            emitDuplicateBlockedEvent(toolName, parsedArgs, warnMsg, duplicateAttempt, false);
            return warnMsg;
        }
        if (duplicateAttempt >= 3) {
            guardrailState.triggerLoopBreak();
            String blockMsg = "BLOCKED: Repeated duplicate tool call (#" + duplicateAttempt + ") for " + toolName
                    + ". Stop calling tools and synthesize final DiagnosticEvidence immediately.";
            emitDuplicateBlockedEvent(toolName, parsedArgs, blockMsg, duplicateAttempt, true);
            return blockMsg;
        }

        // 3) Check/increment per-agent step cap BEFORE global budget so capped calls never starve siblings
        if (!guardrailState.tryConsumeAgentStep()) {
            return budgetExceededMessage();
        }
        if (!guardrailState.tryConsumeGlobalStep()) {
            return budgetExceededMessage();
        }

        // 4) Authorized tool execution
        int step = stepCounter.incrementAndGet();
        fingerprints.add(CanonicalToolFingerprint.agentFingerprint(agentName, toolName, argsSha256));

        Map<String, Object> callPayload = new LinkedHashMap<>();
        callPayload.put("stepIndex", step);
        callPayload.put("agentName", agentName);
        callPayload.put("mcpServer", mcpServer);
        callPayload.put("toolName", toolName);
        callPayload.put("toolArgs", parsedArgs);
        emitEvent(IncidentEvent.toolCalled(
                threadId, agentName, step, mcpServer, toolName, parsedArgs, callPayload));

        long start = System.currentTimeMillis();
        String rawResult;
        boolean success = true;
        try {
            rawResult = delegate.call(toolInput);
            if (rawResult == null) {
                rawResult = "{}";
            }
            if (isEnvelopeFailure(rawResult)) {
                success = false;
            }
        } catch (Exception ex) {
            success = false;
            rawResult = "{\"success\":false,\"errorMessage\":\"" + escapeJson(ex.getMessage()) + "\"}";
        }
        long latencyMs = System.currentTimeMillis() - start;

        if (success) {
            guardrailState.resetToolErrors();
        } else {
            guardrailState.recordToolError();
        }

        ToolOutputTruncator.TruncationResult truncation = ToolOutputTruncator.truncate(rawResult);
        String finalResult = truncation.content();
        boolean truncated = truncation.truncated();

        String summary = extractSummary(rawResult, toolName, success);
        Map<String, Object> resPayload = new LinkedHashMap<>();
        resPayload.put("stepIndex", step);
        resPayload.put("agentName", agentName);
        resPayload.put("mcpServer", mcpServer);
        resPayload.put("toolName", toolName);
        resPayload.put("success", success);
        resPayload.put("truncated", truncated);
        resPayload.put("summary", summary);
        resPayload.put("latencyMs", latencyMs);

        emitEvent(IncidentEvent.toolResult(
                threadId, agentName, step, mcpServer, toolName, parsedArgs,
                summary, truncated, latencyMs, success ? "SUCCESS" : "FAILED", resPayload));

        return finalResult;
    }

    private String budgetExceededMessage() {
        return "BLOCKED: Tool step budget exceeded (perAgentMax=" + guardrailState.getMaxAgentSteps()
                + ", globalMax=" + guardrailState.getMaxGlobalSteps()
                + "). Do not call more tools; output final DiagnosticEvidence JSON now.";
    }

    private void emitDuplicateBlockedEvent(
            String toolName,
            Map<String, Object> parsedArgs,
            String message,
            int attemptCount,
            boolean loopBreakTriggered
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("stepIndex", stepCounter.get());
        payload.put("agentName", agentName);
        payload.put("mcpServer", mcpServer);
        payload.put("toolName", toolName);
        payload.put("success", false);
        payload.put("blocked", true);
        payload.put("duplicateCount", attemptCount);
        payload.put("loopBreakTriggered", loopBreakTriggered);
        payload.put("summary", message);
        payload.put("latencyMs", 0L);

        emitEvent(IncidentEvent.toolResult(
                threadId, agentName, stepCounter.get(), mcpServer, toolName, parsedArgs,
                message, false, 0L, "DUPLICATE_BLOCKED", payload));
    }

    private void emitEvent(IncidentEvent event) {
        if (eventListener != null) {
            eventListener.onEvent(event);
        }
    }

    private boolean isEnvelopeFailure(String rawResult) {
        try {
            JsonNode root = objectMapper.readTree(rawResult);
            if (root.has("success") && root.get("success").isBoolean() && !root.get("success").asBoolean()) {
                return true;
            }
            if (root.isArray() && !root.isEmpty() && root.get(0).has("text")) {
                JsonNode inner = objectMapper.readTree(root.get(0).path("text").asText("{}"));
                return inner.has("success") && inner.get("success").isBoolean() && !inner.get("success").asBoolean();
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private Map<String, Object> parseArgs(String toolInput) {
        if (toolInput == null || toolInput.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(toolInput, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of("raw", toolInput);
        }
    }

    private String extractSummary(String rawResult, String toolName, boolean success) {
        if (!success) {
            String errorDetail = extractJsonField(rawResult, "errorMessage");
            if (errorDetail != null && !errorDetail.isBlank()) {
                String compact = errorDetail.replaceAll("\\s+", " ").trim();
                if (compact.length() > 180) {
                    compact = compact.substring(0, 180) + "...";
                }
                return "Tool " + toolName + " failed: " + compact;
            }
            return "Tool " + toolName + " execution failed";
        }
        String summaryField = extractJsonField(rawResult, "summary");
        if (summaryField != null && !summaryField.isBlank()) {
            return summaryField;
        }
        String trimmed = rawResult.replaceAll("\\s+", " ").trim();
        return trimmed.length() > 160 ? trimmed.substring(0, 160) + "..." : trimmed;
    }

    private String extractJsonField(String rawResult, String fieldName) {
        try {
            JsonNode root = objectMapper.readTree(rawResult);
            if (root.has(fieldName) && !root.path(fieldName).asText("").isBlank()) {
                return root.path(fieldName).asText();
            }
            if (root.isArray() && !root.isEmpty() && root.get(0).has("text")) {
                JsonNode inner = objectMapper.readTree(root.get(0).path("text").asText("{}"));
                if (inner.has(fieldName) && !inner.path(fieldName).asText("").isBlank()) {
                    return inner.path(fieldName).asText();
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String escapeJson(String s) {
        return s == null ? "unknown error" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
