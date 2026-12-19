package com.nexus.aiops.eval.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Arrays;
import java.util.List;

@ConfigurationProperties(prefix = "eval")
public class EvalProperties {

    private boolean enabled = false;
    private String mode = "offline";
    private String variants = "SINGLE_AGENT_RAW,MULTI_AGENT_RAW,MULTI_AGENT_COMPRESSED";
    private int limit = 40;
    private int concurrency = 4;
    private boolean persistToDb = true;
    private String reportOutputDir = "./runtime-data/eval-reports";
    private String scenarios = "ALL";
    private String agentApiBaseUrl = "http://localhost:8081";
    private String targetServiceBaseUrl = "http://localhost:8082";
    private int liveWarmupSeconds = 10;
    private int livePollTimeoutSeconds = 180;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public String getVariants() {
        return variants;
    }

    public void setVariants(String variants) {
        this.variants = variants;
    }

    public List<String> variantList() {
        return Arrays.stream(variants.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    public int getLimit() {
        return limit;
    }

    public void setLimit(int limit) {
        this.limit = limit;
    }

    public int getConcurrency() {
        return concurrency;
    }

    public void setConcurrency(int concurrency) {
        this.concurrency = concurrency;
    }

    public boolean isPersistToDb() {
        return persistToDb;
    }

    public void setPersistToDb(boolean persistToDb) {
        this.persistToDb = persistToDb;
    }

    public String getReportOutputDir() {
        return reportOutputDir;
    }

    public void setReportOutputDir(String reportOutputDir) {
        this.reportOutputDir = reportOutputDir;
    }

    public String getScenarios() {
        return scenarios;
    }

    public void setScenarios(String scenarios) {
        this.scenarios = scenarios;
    }

    public List<String> scenarioList() {
        return Arrays.stream(scenarios.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    public String getAgentApiBaseUrl() {
        return agentApiBaseUrl;
    }

    public void setAgentApiBaseUrl(String agentApiBaseUrl) {
        this.agentApiBaseUrl = agentApiBaseUrl;
    }

    public String getTargetServiceBaseUrl() {
        return targetServiceBaseUrl;
    }

    public void setTargetServiceBaseUrl(String targetServiceBaseUrl) {
        this.targetServiceBaseUrl = targetServiceBaseUrl;
    }

    public int getLiveWarmupSeconds() {
        return liveWarmupSeconds;
    }

    public void setLiveWarmupSeconds(int liveWarmupSeconds) {
        this.liveWarmupSeconds = liveWarmupSeconds;
    }

    public int getLivePollTimeoutSeconds() {
        return livePollTimeoutSeconds;
    }

    public void setLivePollTimeoutSeconds(int livePollTimeoutSeconds) {
        this.livePollTimeoutSeconds = livePollTimeoutSeconds;
    }
}
