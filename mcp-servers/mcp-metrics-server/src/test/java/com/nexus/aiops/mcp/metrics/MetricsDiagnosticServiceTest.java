package com.nexus.aiops.mcp.metrics;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.mcp.common.McpToolEnvelope;
import com.nexus.aiops.mcp.metrics.service.AegisAdminMetricsClient;
import com.nexus.aiops.mcp.metrics.service.MetricsDiagnosticService;
import com.nexus.aiops.mcp.metrics.service.PrometheusQueryClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.Map;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.ExpectedCount.manyTimes;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MetricsDiagnosticServiceTest {

    @Test
    void queriesPrometheusRedAndGatewayMetricsCleanly() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();

        String scalarResp = """
                {"status":"success","data":{"resultType":"vector","result":[{"metric":{},"value":[1700000000,"42.5"]}]}}
                """;
        String rangeResp = """
                {"status":"success","data":{"resultType":"matrix","result":[{"metric":{},"values":[[1700000000,"120.0"],[1700000030,"4200.5"]]}]}}
                """;

        server.expect(manyTimes(), requestTo(startsWith("http://prom.local:9090/api/v1/query?")))
                .andRespond(withSuccess(scalarResp, MediaType.APPLICATION_JSON));
        server.expect(manyTimes(), requestTo(startsWith("http://prom.local:9090/api/v1/query_range?")))
                .andRespond(withSuccess(rangeResp, MediaType.APPLICATION_JSON));
        server.expect(manyTimes(), requestTo("http://prom.local:9090/-/healthy"))
                .andRespond(withSuccess("Prometheus Server is Healthy.", MediaType.TEXT_PLAIN));

        PrometheusQueryClient client = new PrometheusQueryClient(builder, new ObjectMapper(), "http://prom.local:9090");
        MetricsDiagnosticService service = new MetricsDiagnosticService(client);

        McpToolEnvelope<Map<String, Object>> red = service.queryEndpointRedMetrics("target-demo-service", "/api/orders/search", 15, 30);
        assertTrue(red.success());
        assertEquals(42.5, red.data().get("currentQps"));
        assertEquals(4200.5, red.data().get("peakP99LatencyMs"));
        assertNotNull(red.data().get("anomalyStartTime"));

        McpToolEnvelope<Map<String, Object>> jvm = service.queryJvmAndThreadPoolMetrics("target-demo-service", 15);
        assertTrue(jvm.success());
        assertEquals(42.5, jvm.data().get("jvmHeapUsedPercent"));

        McpToolEnvelope<Map<String, Object>> gw = service.queryLlmGatewayMetrics("reasoning-pro", 15);
        assertTrue(gw.success());
        assertEquals(true, gw.data().get("gatewayAvailable"));
        assertEquals(100.0, gw.data().get("rateLimited429Percent"));
    }

    @Test
    void mergesLiveAegisGatewayAdminTelemetryIntoGatewayMetrics() {
        RestClient.Builder promBuilder = RestClient.builder();
        MockRestServiceServer promServer = MockRestServiceServer.bindTo(promBuilder).ignoreExpectOrder(true).build();
        String scalarResp = """
                {"status":"success","data":{"resultType":"vector","result":[{"metric":{},"value":[1700000000,"25.0"]}]}}
                """;
        promServer.expect(manyTimes(), requestTo(startsWith("http://prom.local:9090/api/v1/query?")))
                .andRespond(withSuccess(scalarResp, MediaType.APPLICATION_JSON));
        promServer.expect(manyTimes(), requestTo("http://prom.local:9090/-/healthy"))
                .andRespond(withSuccess("OK", MediaType.TEXT_PLAIN));

        RestClient.Builder aegisBuilder = RestClient.builder();
        MockRestServiceServer aegisServer = MockRestServiceServer.bindTo(aegisBuilder).ignoreExpectOrder(true).build();
        aegisServer.expect(requestTo("http://aegis.local:8080/admin/metrics/summary"))
                .andRespond(withSuccess("""
                        {"totalRequests":142,"successRate":0.92,"avgTtftMs":210,"totalTokens":18500,"totalCostAmount":0.021,"blockedByStage":{"RATE_LIMIT":7}}
                        """, MediaType.APPLICATION_JSON));
        aegisServer.expect(requestTo("http://aegis.local:8080/admin/config/overview"))
                .andRespond(withSuccess("""
                        {"routes":[{"logicalModel":"reasoning-pro","strategy":"WEIGHT"}],"channels":[{"channelName":"deepseek-pro-primary","circuitBreakerState":"OPEN","failureRate":60.0}]}
                        """, MediaType.APPLICATION_JSON));

        ObjectMapper mapper = new ObjectMapper();
        PrometheusQueryClient promClient = new PrometheusQueryClient(promBuilder, mapper, "http://prom.local:9090");
        AegisAdminMetricsClient aegisClient = new AegisAdminMetricsClient(aegisBuilder, mapper, "http://aegis.local:8080");
        MetricsDiagnosticService service = new MetricsDiagnosticService(promClient, aegisClient);

        McpToolEnvelope<Map<String, Object>> gw = service.queryLlmGatewayMetrics("reasoning-pro", 15);
        assertTrue(gw.success());
        assertEquals(true, gw.data().get("liveGatewayConnected"));
        assertEquals("OPEN", gw.data().get("circuitBreakerState"));
        assertNotNull(gw.data().get("liveGatewaySummary"));
        assertNotNull(gw.data().get("liveGatewayChannels"));
    }
}
