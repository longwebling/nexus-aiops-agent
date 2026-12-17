package com.nexus.aiops.core.llm;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "nexus.llm")
public class NexusLlmProperties {

    private String baseUrl = "http://localhost:8080/v1";
    private String apiKey = "ag-nexus-internal-key";
    private String fastChatModel = "fast-chat";
    private String reasoningProModel = "reasoning-pro";
    private double fastTemperature = 0.1;
    private double reasoningTemperature = 0.2;
    private int fastTimeoutSeconds = 30;
    private int reasoningTimeoutSeconds = 90;

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getFastChatModel() {
        return fastChatModel;
    }

    public void setFastChatModel(String fastChatModel) {
        this.fastChatModel = fastChatModel;
    }

    public String getReasoningProModel() {
        return reasoningProModel;
    }

    public void setReasoningProModel(String reasoningProModel) {
        this.reasoningProModel = reasoningProModel;
    }

    public double getFastTemperature() {
        return fastTemperature;
    }

    public void setFastTemperature(double fastTemperature) {
        this.fastTemperature = fastTemperature;
    }

    public double getReasoningTemperature() {
        return reasoningTemperature;
    }

    public void setReasoningTemperature(double reasoningTemperature) {
        this.reasoningTemperature = reasoningTemperature;
    }

    public int getFastTimeoutSeconds() {
        return fastTimeoutSeconds;
    }

    public void setFastTimeoutSeconds(int fastTimeoutSeconds) {
        this.fastTimeoutSeconds = fastTimeoutSeconds;
    }

    public int getReasoningTimeoutSeconds() {
        return reasoningTimeoutSeconds;
    }

    public void setReasoningTimeoutSeconds(int reasoningTimeoutSeconds) {
        this.reasoningTimeoutSeconds = reasoningTimeoutSeconds;
    }
}
