package com.nexus.aiops.api.dto;

import java.util.List;
import java.util.Map;

/**
 * Compatible with Prometheus Alertmanager v4 Webhook JSON payload.
 */
public record AlertmanagerWebhookPayload(
        String status,
        List<AlertItem> alerts
) {
    public record AlertItem(
            String status,
            String fingerprint,
            Map<String, String> labels,
            Map<String, String> annotations,
            String startsAt
    ) {
    }
}
