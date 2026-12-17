package com.nexus.aiops.core.event;

@FunctionalInterface
public interface IncidentEventListener {
    void onEvent(IncidentEvent event);

    static IncidentEventListener noop() {
        return event -> {};
    }
}
