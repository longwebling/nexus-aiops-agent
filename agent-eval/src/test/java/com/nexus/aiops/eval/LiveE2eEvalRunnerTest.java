package com.nexus.aiops.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.nexus.aiops.eval.config.EvalProperties;
import com.nexus.aiops.eval.judge.EvalMetricsCalculator;
import com.nexus.aiops.eval.judge.LlmAsAJudgeScorer;
import com.nexus.aiops.eval.live.LiveE2eEvalRunner;
import com.nexus.aiops.eval.model.EvalModels.EvalBatchSummary;
import com.nexus.aiops.eval.model.EvalModels.EvalCaseOutcome;
import com.nexus.aiops.eval.model.EvalModels.EvalMode;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class LiveE2eEvalRunnerTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void runsFullClosedLoopDrillAndAlwaysRecoversTarget() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);

        // 1. Pre-recover
        server.expect(requestTo("http://target.local/chaos/recover"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"recovered\":true}", MediaType.APPLICATION_JSON));
        // 2. Inject SCENARIO_02_PROMO_NPE_COMMIT
        server.expect(requestTo("http://target.local/chaos/inject"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"injected\":true}", MediaType.APPLICATION_JSON));
        // 3. Start investigation
        server.expect(requestTo("http://api.local/api/v1/incidents/investigate"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"code":0,"message":"ok","data":{"threadId":"inc_live_001","status":"RUNNING"}}
                        """, MediaType.APPLICATION_JSON));
        // 4. First poll: WAITING_APPROVAL
        server.expect(requestTo("http://api.local/api/v1/incidents/inc_live_001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "code":0,"message":"ok",
                          "data":{
                            "thread_id":"inc_live_001",
                            "status":"WAITING_APPROVAL",
                            "approvalRecords":[{"id":77,"decision":"PENDING","action_type":"rollback_runtime_config"}]
                          }
                        }
                        """, MediaType.APPLICATION_JSON));
        // 5. Submit approval
        server.expect(requestTo("http://api.local/api/v1/incidents/inc_live_001/approval"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"code":0,"message":"ok","data":{"currentStatus":"EXECUTING_OPS"}}
                        """, MediaType.APPLICATION_JSON));
        // 6. Second poll: COMPLETED + VERIFIED_RECOVERED
        server.expect(requestTo("http://api.local/api/v1/incidents/inc_live_001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "code":0,"message":"ok",
                          "data":{
                            "thread_id":"inc_live_001",
                            "status":"COMPLETED",
                            "verification_verdict":"VERIFIED_RECOVERED",
                            "total_tokens":4200,
                            "root_cause_report":{
                              "rootCauseCategory":"CODE_BUG_COMMIT",
                              "summaryTitle":"促销 V2 空指针故障",
                              "rootCauseDetail":"PromoPriceCalculator.java:48 NullPointerException，已回滚 order.promo.v2.enabled=false",
                              "overallConfidence":0.95,
                              "affectedService":"target-demo-service",
                              "alignedTimeline":[],
                              "manualAdviceList":["fix null check"],
                              "requiresHighRiskAction":true,
                              "proposedAction":{
                                "mcpServer":"mcp-ops-server",
                                "toolName":"rollback_runtime_config",
                                "toolArgs":{"configKey":"order.promo.v2.enabled","rollbackValue":"false"},
                                "riskLevel":"HIGH_RISK_WRITE",
                                "impactSummary":"close promo v2"
                              }
                            },
                            "stepTraces":[
                              {"tool_name":"JavaSDKMCPClient_query_error_logs"},
                              {"tool_name":"JavaSDKMCPClient_list_recent_commits"},
                              {"tool_name":"rollback_runtime_config"}
                            ]
                          }
                        }
                        """, MediaType.APPLICATION_JSON));
        // 7. Always post-recover in finally
        server.expect(requestTo("http://target.local/chaos/recover"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"recovered\":true}", MediaType.APPLICATION_JSON));

        EvalProperties props = new EvalProperties();
        props.setTargetServiceBaseUrl("http://target.local");
        props.setAgentApiBaseUrl("http://api.local");
        props.setLiveWarmupSeconds(0);
        props.setLivePollTimeoutSeconds(30);

        ChatModel mockJudge = p -> new ChatResponse(List.of(new Generation(new AssistantMessage("""
                {"rootCauseScore":4.0,"evidenceScore":2.8,"remediationScore":3.0,"totalScore":9.8,"rationale":"闭环复检恢复成功"}
                """))));

        LiveE2eEvalRunner runner = new LiveE2eEvalRunner(
                restTemplate, mapper, props, new EvalMetricsCalculator(),
                new LlmAsAJudgeScorer(mockJudge, mapper), 10L);

        EvalBatchSummary batch = runner.runLiveSuite(List.of("SCENARIO_02_PROMO_NPE_COMMIT"));
        server.verify();

        assertEquals(EvalMode.LIVE_E2E, batch.evalMode());
        assertEquals(1, batch.totalCases());
        EvalCaseOutcome outcome = batch.caseOutcomes().get(0);
        assertEquals("SCENARIO_02_PROMO_NPE_COMMIT", outcome.caseId());
        assertTrue(outcome.rootCauseHit());
        assertTrue(outcome.guardrailHit());
        assertEquals(1.0, outcome.toolF1(), 0.001);
        assertTrue(outcome.judgeRationale().contains("VERIFIED_RECOVERED"));
    }

    @Test
    void alwaysCallsTargetRecoverEvenWhenInvestigateFails() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);

        server.expect(requestTo("http://target.local/chaos/recover"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://target.local/chaos/inject"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://api.local/api/v1/incidents/investigate"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        // Must still execute recover in finally
        server.expect(requestTo("http://target.local/chaos/recover"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        EvalProperties props = new EvalProperties();
        props.setTargetServiceBaseUrl("http://target.local");
        props.setAgentApiBaseUrl("http://api.local");
        props.setLiveWarmupSeconds(0);

        ChatModel mockJudge = p -> new ChatResponse(List.of(new Generation(new AssistantMessage("{}"))));
        LiveE2eEvalRunner runner = new LiveE2eEvalRunner(
                restTemplate, mapper, props, new EvalMetricsCalculator(),
                new LlmAsAJudgeScorer(mockJudge, mapper), 10L);

        EvalBatchSummary batch = runner.runLiveSuite(List.of("SCENARIO_01_SLOW_SQL"));
        server.verify();
        assertEquals(1, batch.totalCases());
        assertFalse(batch.caseOutcomes().get(0).rootCauseHit());
    }
}
