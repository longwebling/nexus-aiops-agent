package com.nexus.aiops.api.controller;

import com.nexus.aiops.api.dto.ApiResponse;
import com.nexus.aiops.api.dto.InvestigateRequest;
import com.nexus.aiops.api.service.IncidentOrchestrationService;
import com.nexus.aiops.api.watchdog.AnomalyWatchdogService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Convenience proxy forwarding workbench chaos commands to target-demo-service (port 8082)
 * with optional auto-investigation trigger.
 */
@RestController
@RequestMapping("/api/v1/demo/chaos")
@CrossOrigin(origins = "*")
public class DemoChaosProxyController {

    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE = new ParameterizedTypeReference<>() {};

    private final RestClient targetClient;
    private final IncidentOrchestrationService orchestrationService;
    private AnomalyWatchdogService watchdogService;

    public DemoChaosProxyController(
            RestClient.Builder restClientBuilder,
            IncidentOrchestrationService orchestrationService,
            @Value("${nexus.target.base-url:http://localhost:8082}") String targetBaseUrl
    ) {
        this.targetClient = restClientBuilder.baseUrl(targetBaseUrl).build();
        this.orchestrationService = orchestrationService;
    }

    @Autowired(required = false)
    public void setWatchdogService(AnomalyWatchdogService watchdogService) {
        this.watchdogService = watchdogService;
    }

    public record DemoInjectRequest(String scenarioCode, Boolean autoTraffic, Boolean autoInvestigate) {
    }

    @PostMapping("/inject")
    public ApiResponse<Map<String, Object>> inject(@RequestBody DemoInjectRequest req) {
        Map<String, Object> targetResp = targetClient.post()
                .uri("/chaos/inject")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "scenarioCode", req.scenarioCode(),
                        "autoTraffic", req.autoTraffic() == null || req.autoTraffic()
                ))
                .retrieve()
                .body(MAP_TYPE);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("chaosStatus", targetResp);
        if (Boolean.TRUE.equals(req.autoInvestigate())) {
            String query = "线上 target-demo-service 触发异常演练场景 " + req.scenarioCode()
                    + "，请并行排查日志、慢 SQL、近期 Git 变更与监控指标，定位根因并给出修复方案。";
            result.put("investigation", orchestrationService.startManualInvestigation(
                    new InvestigateRequest("故障演练排查: " + req.scenarioCode(), query, "target-demo-service", 15)));
        }
        return ApiResponse.ok(result);
    }

    @PostMapping("/recover")
    public ApiResponse<Map<String, Object>> recover() {
        Map<String, Object> resp = targetClient.post()
                .uri("/chaos/recover")
                .retrieve()
                .body(MAP_TYPE);
        if (watchdogService != null) {
            watchdogService.resetCooldownAndCounters();
        }
        return ApiResponse.ok(resp);
    }

    @GetMapping("/status")
    public ApiResponse<Map<String, Object>> status() {
        Map<String, Object> resp = targetClient.get()
                .uri("/chaos/status")
                .retrieve()
                .body(MAP_TYPE);
        return ApiResponse.ok(resp);
    }
}
