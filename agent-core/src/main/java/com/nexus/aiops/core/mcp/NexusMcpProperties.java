package com.nexus.aiops.core.mcp;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "nexus.mcp.servers")
public class NexusMcpProperties {

    private String logUrl = "http://localhost:8091";
    private String mysqlUrl = "http://localhost:8092";
    private String gitUrl = "http://localhost:8093";
    private String metricsUrl = "http://localhost:8094";
    private String opsUrl = "http://localhost:8095";
    private int requestTimeoutSeconds = 15;

    public String getLogUrl() {
        return logUrl;
    }

    public void setLogUrl(String logUrl) {
        this.logUrl = logUrl;
    }

    public String getMysqlUrl() {
        return mysqlUrl;
    }

    public void setMysqlUrl(String mysqlUrl) {
        this.mysqlUrl = mysqlUrl;
    }

    public String getGitUrl() {
        return gitUrl;
    }

    public void setGitUrl(String gitUrl) {
        this.gitUrl = gitUrl;
    }

    public String getMetricsUrl() {
        return metricsUrl;
    }

    public void setMetricsUrl(String metricsUrl) {
        this.metricsUrl = metricsUrl;
    }

    public String getOpsUrl() {
        return opsUrl;
    }

    public void setOpsUrl(String opsUrl) {
        this.opsUrl = opsUrl;
    }

    public int getRequestTimeoutSeconds() {
        return requestTimeoutSeconds;
    }

    public void setRequestTimeoutSeconds(int requestTimeoutSeconds) {
        this.requestTimeoutSeconds = requestTimeoutSeconds;
    }
}
