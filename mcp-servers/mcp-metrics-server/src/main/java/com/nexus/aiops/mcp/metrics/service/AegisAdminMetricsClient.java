package com.nexus.aiops.mcp.metrics.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * Lightweight read-only client querying live aegis-llm-gateway Admin telemetry
 * (/admin/metrics/summary and /admin/config/overview) with short timeouts and graceful fallback.
 */
@Component
public class AegisAdminMetricsClient {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    @Autowired
    public AegisAdminMetricsClient(
            ObjectMapper objectMapper,
            @Value("${nexus.mcp.aegis-admin-base-url:http://localhost:8080}") String aegisAdminBaseUrl
    ) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.restClient = RestClient.builder()
                .baseUrl(aegisAdminBaseUrl)
                .requestFactory(factory)
                .build();
        this.objectMapper = objectMapper;
    }

    public AegisAdminMetricsClient(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            String aegisAdminBaseUrl
    ) {
        this.restClient = restClientBuilder
                .baseUrl(aegisAdminBaseUrl)
                .build();
        this.objectMapper = objectMapper;
    }

    public Optional<Map<String, Object>> fetchMetricsSummary() {
        return fetchJsonMap("/admin/metrics/summary");
    }

    public Optional<Map<String, Object>> fetchConfigOverview() {
        return fetchJsonMap("/admin/config/overview");
    }

    private Optional<Map<String, Object>> fetchJsonMap(String path) {
        try {
            String body = restClient.get()
                    .uri(path)
                    .retrieve()
                    .body(String.class);
            if (body == null || body.isBlank()) {
                return Optional.empty();
            }
            Map<String, Object> parsed = objectMapper.readValue(body, new TypeReference<>() {});
            return Optional.of(parsed);
        } catch (Exception ignored) {
            return Optional.empty();
        }
    }
}
