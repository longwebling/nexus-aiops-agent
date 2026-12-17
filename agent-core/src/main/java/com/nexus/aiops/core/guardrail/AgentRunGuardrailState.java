package com.nexus.aiops.core.guardrail;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-specialist-run guardrail state tracking duplicate tool calls, per-agent step cap,
 * global step budget consumption, consecutive tool errors, and loop-break / budget flags.
 */
public class AgentRunGuardrailState {

    public static final int CONSECUTIVE_ERROR_THRESHOLD = 2;

    private final String threadId;
    private final int maxAgentSteps;
    private final int maxGlobalSteps;
    private final GlobalStepBudgetRegistry globalBudgetRegistry;

    private final AtomicInteger agentSteps = new AtomicInteger(0);
    private final ConcurrentHashMap<String, AtomicInteger> duplicateCallCounts = new ConcurrentHashMap<>();
    private final AtomicInteger consecutiveErrors = new AtomicInteger(0);
    private final AtomicBoolean loopBreakTriggered = new AtomicBoolean(false);
    private final AtomicBoolean budgetExhausted = new AtomicBoolean(false);

    public AgentRunGuardrailState(
            String threadId,
            int maxAgentSteps,
            int maxGlobalSteps,
            GlobalStepBudgetRegistry globalBudgetRegistry
    ) {
        this.threadId = threadId;
        this.maxAgentSteps = Math.max(1, maxAgentSteps);
        this.maxGlobalSteps = Math.max(1, maxGlobalSteps);
        this.globalBudgetRegistry = globalBudgetRegistry != null
                ? globalBudgetRegistry : new GlobalStepBudgetRegistry();
    }

    public String getThreadId() {
        return threadId;
    }

    public int getMaxAgentSteps() {
        return maxAgentSteps;
    }

    public int getMaxGlobalSteps() {
        return maxGlobalSteps;
    }

    public int getAgentSteps() {
        return agentSteps.get();
    }

    public boolean isLoopBreakTriggered() {
        return loopBreakTriggered.get();
    }

    public boolean isBudgetExhausted() {
        return budgetExhausted.get();
    }

    public void triggerLoopBreak() {
        loopBreakTriggered.set(true);
    }

    public void markBudgetExhausted() {
        budgetExhausted.set(true);
    }

    /**
     * Records an invocation attempt for canonical (toolName, argsSha256) and returns
     * the 1-based attempt count (1 = first call, 2 = first duplicate, 3+ = hard block).
     */
    public int recordDuplicateAttempt(String toolName, String argsSha256) {
        String key = CanonicalToolFingerprint.callKey(toolName, argsSha256);
        return duplicateCallCounts.computeIfAbsent(key, ignored -> new AtomicInteger(0)).incrementAndGet();
    }

    /**
     * Checks and increments per-agent step budget BEFORE touching the global registry.
     *
     * @return true if per-agent budget allowed consuming 1 step; false if per-agent cap reached
     */
    public boolean tryConsumeAgentStep() {
        while (true) {
            int current = agentSteps.get();
            if (current >= maxAgentSteps) {
                budgetExhausted.set(true);
                return false;
            }
            if (agentSteps.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    /**
     * Attempts to consume 1 step from the shared global budget for this threadId.
     * Should only be called AFTER {@link #tryConsumeAgentStep()} succeeds.
     */
    public boolean tryConsumeGlobalStep() {
        boolean ok = globalBudgetRegistry.tryConsume(threadId, maxGlobalSteps);
        if (!ok) {
            budgetExhausted.set(true);
        }
        return ok;
    }

    public int recordToolError() {
        int errors = consecutiveErrors.incrementAndGet();
        if (errors >= CONSECUTIVE_ERROR_THRESHOLD) {
            loopBreakTriggered.set(true);
        }
        return errors;
    }

    public void resetToolErrors() {
        consecutiveErrors.set(0);
    }
}
