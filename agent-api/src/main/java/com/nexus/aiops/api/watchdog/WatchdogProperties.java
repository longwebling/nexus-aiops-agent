package com.nexus.aiops.api.watchdog;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

@ConfigurationProperties(prefix = "nexus.watchdog")
public class WatchdogProperties {

    private boolean enabled = true;
    private long pollIntervalMs = 5000L;
    private int consecutiveBreachesRequired = 2;
    private String prometheusBaseUrl = "http://localhost:9090";
    private String targetService = "target-demo-service";

    // Rule thresholds aligned with deploy/prometheus/alert_rules.yml
    private double p99LatencyThresholdMs = 1500.0;
    private double error5xxRateThresholdPercent = 5.0;
    private double threadPoolRejectedThreshold = 0.0;
    private double jvmHeapThresholdPercent = 85.0;
    private double gatewayFaultRateThresholdPercent = 10.0;

    // Policy-guarded auto-remediation (default OFF — Human-in-the-loop stays primary safety baseline)
    private boolean autoRemediationEnabled = false;
    private double autoRemediationMinConfidence = 0.85;
    private String autoRemediationAllowedTools =
            "rollback_runtime_config,apply_endpoint_rate_limit,reset_business_thread_pool,switch_gateway_degrade_policy";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public long getPollIntervalMs() {
        return pollIntervalMs;
    }

    public void setPollIntervalMs(long pollIntervalMs) {
        this.pollIntervalMs = pollIntervalMs;
    }

    public int getConsecutiveBreachesRequired() {
        return consecutiveBreachesRequired;
    }

    public void setConsecutiveBreachesRequired(int consecutiveBreachesRequired) {
        this.consecutiveBreachesRequired = consecutiveBreachesRequired;
    }

    public String getPrometheusBaseUrl() {
        return prometheusBaseUrl;
    }

    public void setPrometheusBaseUrl(String prometheusBaseUrl) {
        this.prometheusBaseUrl = prometheusBaseUrl;
    }

    public String getTargetService() {
        return targetService;
    }

    public void setTargetService(String targetService) {
        this.targetService = targetService;
    }

    public double getP99LatencyThresholdMs() {
        return p99LatencyThresholdMs;
    }

    public void setP99LatencyThresholdMs(double p99LatencyThresholdMs) {
        this.p99LatencyThresholdMs = p99LatencyThresholdMs;
    }

    public double getError5xxRateThresholdPercent() {
        return error5xxRateThresholdPercent;
    }

    public void setError5xxRateThresholdPercent(double error5xxRateThresholdPercent) {
        this.error5xxRateThresholdPercent = error5xxRateThresholdPercent;
    }

    public double getThreadPoolRejectedThreshold() {
        return threadPoolRejectedThreshold;
    }

    public void setThreadPoolRejectedThreshold(double threadPoolRejectedThreshold) {
        this.threadPoolRejectedThreshold = threadPoolRejectedThreshold;
    }

    public double getJvmHeapThresholdPercent() {
        return jvmHeapThresholdPercent;
    }

    public void setJvmHeapThresholdPercent(double jvmHeapThresholdPercent) {
        this.jvmHeapThresholdPercent = jvmHeapThresholdPercent;
    }

    public double getGatewayFaultRateThresholdPercent() {
        return gatewayFaultRateThresholdPercent;
    }

    public void setGatewayFaultRateThresholdPercent(double gatewayFaultRateThresholdPercent) {
        this.gatewayFaultRateThresholdPercent = gatewayFaultRateThresholdPercent;
    }

    public boolean isAutoRemediationEnabled() {
        return autoRemediationEnabled;
    }

    public void setAutoRemediationEnabled(boolean autoRemediationEnabled) {
        this.autoRemediationEnabled = autoRemediationEnabled;
    }

    public double getAutoRemediationMinConfidence() {
        return autoRemediationMinConfidence;
    }

    public void setAutoRemediationMinConfidence(double autoRemediationMinConfidence) {
        this.autoRemediationMinConfidence = autoRemediationMinConfidence;
    }

    public String getAutoRemediationAllowedTools() {
        return autoRemediationAllowedTools;
    }

    public void setAutoRemediationAllowedTools(String autoRemediationAllowedTools) {
        this.autoRemediationAllowedTools = autoRemediationAllowedTools;
    }

    public Set<String> allowedToolSet() {
        Set<String> set = new LinkedHashSet<>();
        if (autoRemediationAllowedTools != null) {
            Arrays.stream(autoRemediationAllowedTools.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .forEach(set::add);
        }
        return Set.copyOf(set);
    }
}
