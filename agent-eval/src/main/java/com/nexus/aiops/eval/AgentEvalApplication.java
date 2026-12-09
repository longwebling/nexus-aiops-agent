package com.nexus.aiops.eval;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.nexus.aiops")
public class AgentEvalApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgentEvalApplication.class, args);
    }
}
