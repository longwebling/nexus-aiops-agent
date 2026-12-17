package com.nexus.aiops.core.guardrail;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe global tool step budget registry keyed by incident threadId.
 * Enforces a bounded global cap (default 16) across all parallel specialist branches
 * while evicting expired/excess entries to prevent unbounded memory retention.
 */
@Component
public class GlobalStepBudgetRegistry {

    public static final int DEFAULT_MAX_GLOBAL_STEPS = 16;
    private static final int MAX_TRACKED_THREADS = 1024;
    private static final Duration ENTRY_TTL = Duration.ofHours(2);

    private static final class BudgetEntry {
        final AtomicInteger steps = new AtomicInteger(0);
        volatile Instant lastAccessedAt = Instant.now();

        void touch(Instant now) {
            this.lastAccessedAt = now;
        }
    }

    private final ConcurrentHashMap<String, BudgetEntry> budgets = new ConcurrentHashMap<>();

    /**
     * Attempts to consume 1 global tool step for {@code threadId} without exceeding {@code maxGlobalSteps}.
     *
     * @return true if consumed within budget; false if global budget is exhausted
     */
    public boolean tryConsume(String threadId, int maxGlobalSteps) {
        String key = normalizeThreadId(threadId);
        int limit = Math.max(1, maxGlobalSteps);
        Instant now = Instant.now();
        evictIfNeeded(now);

        BudgetEntry entry = budgets.computeIfAbsent(key, ignored -> new BudgetEntry());
        entry.touch(now);

        while (true) {
            int current = entry.steps.get();
            if (current >= limit) {
                return false;
            }
            if (entry.steps.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    public int getCount(String threadId) {
        BudgetEntry entry = budgets.get(normalizeThreadId(threadId));
        return entry == null ? 0 : entry.steps.get();
    }

    public void reset(String threadId) {
        budgets.remove(normalizeThreadId(threadId));
    }

    private void evictIfNeeded(Instant now) {
        if (budgets.size() < MAX_TRACKED_THREADS) {
            return;
        }
        Instant cutoff = now.minus(ENTRY_TTL);
        Iterator<Map.Entry<String, BudgetEntry>> it = budgets.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, BudgetEntry> entry = it.next();
            if (entry.getValue().lastAccessedAt.isBefore(cutoff)) {
                it.remove();
            }
        }
        if (budgets.size() >= MAX_TRACKED_THREADS) {
            String oldestKey = null;
            Instant oldestTime = Instant.MAX;
            for (Map.Entry<String, BudgetEntry> entry : budgets.entrySet()) {
                Instant ts = entry.getValue().lastAccessedAt;
                if (ts.isBefore(oldestTime)) {
                    oldestTime = ts;
                    oldestKey = entry.getKey();
                }
            }
            if (oldestKey != null) {
                budgets.remove(oldestKey);
            }
        }
    }

    private static String normalizeThreadId(String threadId) {
        return (threadId == null || threadId.isBlank()) ? "unknown" : threadId;
    }
}
