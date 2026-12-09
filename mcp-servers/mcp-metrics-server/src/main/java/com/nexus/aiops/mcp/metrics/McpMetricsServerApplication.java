package com.nexus.aiops.mcp.metrics;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class McpMetricsServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(McpMetricsServerApplication.class, args);
    }
}
