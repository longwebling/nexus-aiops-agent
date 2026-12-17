package com.nexus.aiops.api.controller;

import com.nexus.aiops.api.dto.ApiResponse;
import com.nexus.aiops.api.dto.InvestigateRequest;
import com.nexus.aiops.api.service.IncidentOrchestrationService;
import com.nexus.aiops.api.sse.IncidentSseHub;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/incidents")
@CrossOrigin(origins = "*")
public class IncidentController {

    private final IncidentOrchestrationService orchestrationService;
    private final IncidentSseHub sseHub;

    public IncidentController(IncidentOrchestrationService orchestrationService, IncidentSseHub sseHub) {
        this.orchestrationService = orchestrationService;
        this.sseHub = sseHub;
    }

    @PostMapping("/investigate")
    public ApiResponse<Map<String, Object>> investigate(@Valid @RequestBody InvestigateRequest request) {
        return ApiResponse.ok(orchestrationService.startManualInvestigation(request));
    }

    @GetMapping(value = "/{threadId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @PathVariable String threadId,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventIdHeader,
            @RequestParam(value = "lastEventId", required = false) Integer lastEventIdParam
    ) {
        int lastSeq = 0;
        if (lastEventIdParam != null && lastEventIdParam > 0) {
            lastSeq = lastEventIdParam;
        } else if (lastEventIdHeader != null && !lastEventIdHeader.isBlank()) {
            try {
                lastSeq = Integer.parseInt(lastEventIdHeader.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return sseHub.subscribe(threadId, lastSeq);
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> listIncidents(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String triggerSource,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(orchestrationService.listIncidents(status, triggerSource, category, page, size));
    }

    @GetMapping("/{threadId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getIncident(@PathVariable String threadId) {
        return orchestrationService.getIncidentDetail(threadId)
                .map(detail -> ResponseEntity.ok(ApiResponse.ok(detail)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ApiResponse.fail(404, "Incident session not found: " + threadId)));
    }
}
