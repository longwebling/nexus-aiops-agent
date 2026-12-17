package com.nexus.aiops.api.controller;

import com.nexus.aiops.api.dto.AlertmanagerWebhookPayload;
import com.nexus.aiops.api.dto.ApiResponse;
import com.nexus.aiops.api.service.IncidentOrchestrationService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/webhooks")
@CrossOrigin(origins = "*")
public class AlertWebhookController {

    private final IncidentOrchestrationService orchestrationService;

    public AlertWebhookController(IncidentOrchestrationService orchestrationService) {
        this.orchestrationService = orchestrationService;
    }

    @PostMapping("/alertmanager")
    public ApiResponse<Map<String, Object>> onAlertmanagerWebhook(@RequestBody AlertmanagerWebhookPayload payload) {
        return ApiResponse.ok(orchestrationService.handleAlertmanagerWebhook(payload));
    }
}
