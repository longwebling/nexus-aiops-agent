package com.nexus.aiops.api.controller;

import com.nexus.aiops.api.dto.ApiResponse;
import com.nexus.aiops.api.watchdog.AnomalyWatchdogService;
import com.nexus.aiops.api.watchdog.AutoRemediationPolicy;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Runtime management and live telemetry APIs for the autonomous anomaly watchdog
 * and policy-guarded auto-remediation controls.
 */
@RestController
@RequestMapping("/api/v1/watchdog")
@CrossOrigin(origins = "*")
public class WatchdogController {

    private final AnomalyWatchdogService watchdogService;
    private final AutoRemediationPolicy policy;

    public WatchdogController(AnomalyWatchdogService watchdogService, AutoRemediationPolicy policy) {
        this.watchdogService = watchdogService;
        this.policy = policy;
    }

    public record WatchdogConfigUpdateRequest(
            Boolean enabled,
            Boolean autoRemediationEnabled,
            Double autoRemediationMinConfidence
    ) {
    }

    @GetMapping("/status")
    public ApiResponse<Map<String, Object>> getStatus() {
        return ApiResponse.ok(watchdogService.getStatusSnapshot());
    }

    @PutMapping("/config")
    public ApiResponse<Map<String, Object>> updateConfig(@RequestBody WatchdogConfigUpdateRequest req) {
        if (req != null) {
            if (req.enabled() != null) {
                policy.setWatchdogEnabled(req.enabled());
            }
            if (req.autoRemediationEnabled() != null) {
                policy.setAutoRemediationEnabled(req.autoRemediationEnabled());
            }
            if (req.autoRemediationMinConfidence() != null) {
                policy.setMinConfidence(req.autoRemediationMinConfidence());
            }
        }
        return ApiResponse.ok(watchdogService.getStatusSnapshot());
    }

    @PostMapping("/check-now")
    public ApiResponse<Map<String, Object>> checkNow() {
        return ApiResponse.ok(watchdogService.evaluateOnce(true));
    }

    @PostMapping("/reset-cooldown")
    public ApiResponse<Map<String, Object>> resetCooldown() {
        int cleared = watchdogService.resetCooldownAndCounters();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("clearedCooldownKeys", cleared);
        res.put("status", watchdogService.getStatusSnapshot());
        return ApiResponse.ok(res);
    }
}
