package com.nexus.aiops.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.api.controller.GatewayObservabilityController;
import com.nexus.aiops.api.dto.ApiResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GatewayObservabilityControllerTest {

    @Test
    @SuppressWarnings("unchecked")
    void aggregatesIncidentTraceCostAndRoutingFromAegisGateway() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();

        server.expect(requestTo("http://aegis.local:8080/admin/metrics/summary"))
                .andRespond(withSuccess("""
                        {"totalRequests":200,"successRate":0.95,"totalTokens":50000,"totalCostAmount":0.05}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://aegis.local:8080/admin/config/overview"))
                .andRespond(withSuccess("""
                        {"rateLimitMode":"redis","semanticCacheEnabled":true,"routes":[{"logicalModel":"fast-chat"}],"channels":[{"channelName":"deepseek-flash-primary","circuitBreakerState":"CLOSED"}]}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://aegis.local:8080/admin/metrics/recent?limit=100"))
                .andRespond(withSuccess("""
                        [
                          {"traceId":"inc_20261221_aaa:TriageNode","logicalModel":"fast-chat","actualChannel":"deepseek-flash-primary","httpStatus":200,"ttftMs":300,"promptTokens":200,"completionTokens":80,"costAmount":0.000078},
                          {"traceId":"inc_20261221_aaa:SummaryNode","logicalModel":"reasoning-pro","actualChannel":"deepseek-pro-primary","httpStatus":200,"ttftMs":900,"promptTokens":1000,"completionTokens":400,"costAmount":0.001452},
                          {"traceId":"other-trace-id","logicalModel":"mock-chat","actualChannel":"local-mock-primary","httpStatus":200,"ttftMs":50,"promptTokens":10,"completionTokens":10,"costAmount":0.000001}
                        ]
                        """, MediaType.APPLICATION_JSON));

        GatewayObservabilityController controller = new GatewayObservabilityController(
                builder, new ObjectMapper(), "http://aegis.local:8080");

        ApiResponse<Map<String, Object>> resp = controller.getGatewayObservability("inc_20261221_aaa", 100);
        assertEquals(200, resp.code());
        assertEquals(true, resp.data().get("connected"));

        Map<String, Object> trace = (Map<String, Object>) resp.data().get("incidentTrace");
        assertNotNull(trace);
        assertEquals(2, trace.get("callCount"));
        assertEquals(1680, trace.get("totalTokens"));
        assertEquals(600L, trace.get("avgTtftMs"));
        assertEquals(new BigDecimal("0.001530"), trace.get("totalCostAmount"));
        Map<String, Integer> models = (Map<String, Integer>) trace.get("modelBreakdown");
        assertEquals(1, models.get("fast-chat"));
        assertEquals(1, models.get("reasoning-pro"));
        server.verify();
    }
}
