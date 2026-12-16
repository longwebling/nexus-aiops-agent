package com.nexus.aiops.target.controller;

import com.nexus.aiops.target.chaos.ChaosTrafficGenerator;
import com.nexus.aiops.target.chaos.FaultScenarioCode;
import com.nexus.aiops.target.config.TargetRuntimeConfig;
import com.nexus.aiops.target.config.TargetThreadPoolConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/chaos")
public class ChaosController {

    private static final Logger log = LoggerFactory.getLogger(ChaosController.class);

    private final TargetRuntimeConfig runtimeConfig;
    private final TargetThreadPoolConfig threadPoolConfig;
    private final ChaosTrafficGenerator trafficGenerator;

    public ChaosController(
            TargetRuntimeConfig runtimeConfig,
            TargetThreadPoolConfig threadPoolConfig,
            ChaosTrafficGenerator trafficGenerator
    ) {
        this.runtimeConfig = runtimeConfig;
        this.threadPoolConfig = threadPoolConfig;
        this.trafficGenerator = trafficGenerator;
    }

    public record InjectRequest(FaultScenarioCode scenarioCode, Boolean autoTraffic) {
    }

    @PostMapping("/inject")
    public Map<String, Object> inject(@RequestBody InjectRequest request) {
        if (request == null || request.scenarioCode() == null) {
            throw new IllegalArgumentException("scenarioCode is required");
        }
        runtimeConfig.activateScenario(request.scenarioCode());
        boolean enableTraffic = request.autoTraffic() == null || request.autoTraffic();
        if (enableTraffic) {
            trafficGenerator.enableTraffic(true);
        }
        log.warn("Chaos fault injected: scenario={} autoTraffic={}", request.scenarioCode(), enableTraffic);
        return buildStatus();
    }

    @PostMapping("/recover")
    public Map<String, Object> recoverAll() {
        trafficGenerator.enableTraffic(false);
        runtimeConfig.resetDefaults();
        threadPoolConfig.resetToInitial();
        log.info("Chaos state recovered to healthy baseline");
        return buildStatus();
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return buildStatus();
    }

    private Map<String, Object> buildStatus() {
        Map<String, Object> res = new LinkedHashMap<>(runtimeConfig.snapshot());
        res.put("autoTrafficEnabled", trafficGenerator.isTrafficEnabled());
        res.put("threadPool", Map.of(
                "poolName", TargetThreadPoolConfig.POOL_NAME,
                "activeThreads", threadPoolConfig.getExecutor().getActiveCount(),
                "maxThreads", threadPoolConfig.getExecutor().getMaximumPoolSize(),
                "queuedTasks", threadPoolConfig.getExecutor().getQueue().size()
        ));
        res.put("checkedAt", Instant.now().toString());
        return res;
    }
}
