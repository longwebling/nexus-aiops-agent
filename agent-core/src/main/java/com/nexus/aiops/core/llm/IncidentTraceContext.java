package com.nexus.aiops.core.llm;

import java.util.function.Supplier;

/**
 * Propagates current troubleshooting threadId and agentNode name into outgoing
 * LLM HTTP headers (X-Source-App, X-Thread-Id, X-Agent-Node) for aegis-llm-gateway observability.
 */
public final class IncidentTraceContext {

    public record TraceScope(String threadId, String agentNode) {
    }

    private static final ThreadLocal<TraceScope> CURRENT = new ThreadLocal<>();

    private IncidentTraceContext() {
    }

    public static TraceScope current() {
        return CURRENT.get();
    }

    public static <T> T withContext(String threadId, String agentNode, Supplier<T> supplier) {
        TraceScope previous = CURRENT.get();
        CURRENT.set(new TraceScope(threadId, agentNode));
        try {
            return supplier.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }
}
