package com.nexus.aiops.core.graph;

import com.nexus.aiops.core.event.IncidentEventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry mapping active troubleshooting threadIds to their SSE/audit event listeners.
 */
@Component
public class EventListenerRegistry {

    private final ConcurrentHashMap<String, IncidentEventListener> listeners = new ConcurrentHashMap<>();

    public void register(String threadId, IncidentEventListener listener) {
        if (threadId != null && listener != null) {
            listeners.put(threadId, listener);
        }
    }

    public IncidentEventListener get(String threadId) {
        if (threadId == null) {
            return IncidentEventListener.noop();
        }
        return listeners.getOrDefault(threadId, IncidentEventListener.noop());
    }

    public void unregister(String threadId) {
        if (threadId != null) {
            listeners.remove(threadId);
        }
    }
}
