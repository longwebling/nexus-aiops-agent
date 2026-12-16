package com.nexus.aiops.mcp.metrics.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.*;

@Component
public class PrometheusQueryClient {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public PrometheusQueryClient(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            @Value("${nexus.mcp.prometheus-base-url:http://localhost:9090}") String prometheusBaseUrl
    ) {
        this.restClient = restClientBuilder.baseUrl(prometheusBaseUrl).build();
        this.objectMapper = objectMapper;
    }

    public Optional<Double> queryInstantScalar(String promQl) {
        try {
            String body = restClient.get()
                    .uri(uriBuilder -> uriBuilder.path("/api/v1/query")
                            .queryParam("query", "{promQl}")
                            .build(promQl))
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(body);
            JsonNode results = root.path("data").path("result");
            if (results.isArray() && !results.isEmpty()) {
                String rawVal = results.get(0).path("value").get(1).asText("NaN");
                double d = Double.parseDouble(rawVal);
                return Double.isFinite(d) ? Optional.of(d) : Optional.empty();
            }
            return Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public List<Map<String, Object>> queryRangeSeries(String promQl, Instant start, Instant end, int stepSeconds) {
        try {
            String body = restClient.get()
                    .uri(uriBuilder -> uriBuilder.path("/api/v1/query_range")
                            .queryParam("query", "{promQl}")
                            .queryParam("start", start.getEpochSecond())
                            .queryParam("end", end.getEpochSecond())
                            .queryParam("step", stepSeconds)
                            .build(promQl))
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(body);
            JsonNode results = root.path("data").path("result");
            if (!results.isArray() || results.isEmpty()) {
                return List.of();
            }
            List<Map<String, Object>> points = new ArrayList<>();
            JsonNode values = results.get(0).path("values");
            for (JsonNode pair : values) {
                long epoch = pair.get(0).asLong();
                double val = Double.parseDouble(pair.get(1).asText("0"));
                if (Double.isFinite(val)) {
                    points.add(Map.of(
                            "timestamp", Instant.ofEpochSecond(epoch).toString(),
                            "value", Math.round(val * 1000.0) / 1000.0
                    ));
                }
            }
            return points;
        } catch (Exception e) {
            return List.of();
        }
    }

    public boolean isHealthy() {
        try {
            restClient.get().uri("/-/healthy").retrieve().toBodilessEntity();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
