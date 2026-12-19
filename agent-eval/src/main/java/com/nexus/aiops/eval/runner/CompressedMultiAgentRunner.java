package com.nexus.aiops.eval.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.graph.TroubleshootingGraphService;
import com.nexus.aiops.core.guardrail.GlobalStepBudgetRegistry;
import com.nexus.aiops.core.nodes.*;
import com.nexus.aiops.core.react.SpecialistReActRunner;
import com.nexus.aiops.core.state.StateModels.RootCauseReport;
import com.nexus.aiops.core.state.StateModels.TriggerSource;
import com.nexus.aiops.eval.model.EvalModels.ArchitectureVariant;
import com.nexus.aiops.eval.model.EvalModels.EvalCase;
import com.nexus.aiops.eval.model.EvalModels.EvalExecutionOutput;
import com.nexus.aiops.eval.replay.SnapshotReplayToolCallbackProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Production Architecture (MULTI_AGENT_COMPRESSED):
 * Invokes the exact production agent-core StateGraph pipeline with:
 * - Dynamic TriageNode + Parallel Specialists (LOG/SQL/GIT/METRICS)
 * - L1 folded/deduplicated snapshot tools (compressL1 = true)
 * - L2 4,000-char tool output truncation & Week 7 deep guardrails (4-step/16-step cap, 2nd warn / 3rd block duplicates)
 * - L3 structured DiagnosticEvidence cards + deterministic EvidenceMergeNode
 * - SummaryNode with RootCauseSchemaValidator + 2x error-feedback self-repair
 */
@Component
public class CompressedMultiAgentRunner implements ArchitectureEvalRunner {

    private static final Logger log = LoggerFactory.getLogger(CompressedMultiAgentRunner.class);

    private final ChatModel fastChatModel;
    private final ChatModel reasoningChatModel;
    private final ObjectMapper objectMapper;

    public CompressedMultiAgentRunner(
            @Qualifier("fastChatModel") ChatModel fastChatModel,
            @Qualifier("reasoningChatModel") ChatModel reasoningChatModel,
            ObjectMapper objectMapper
    ) {
        this.fastChatModel = fastChatModel;
        this.reasoningChatModel = reasoningChatModel;
        this.objectMapper = objectMapper;
    }

    @Override
    public ArchitectureVariant variant() {
        return ArchitectureVariant.MULTI_AGENT_COMPRESSED;
    }

    @Override
    public EvalExecutionOutput execute(EvalCase evalCase) {
        long startMs = System.currentTimeMillis();
        String threadId = "eval-comp-" + evalCase.caseId() + "-" + UUID.randomUUID().toString().substring(0, 8);
        SnapshotReplayToolCallbackProvider provider = new SnapshotReplayToolCallbackProvider(evalCase, true, objectMapper);

        try {
            EventListenerRegistry listenerRegistry = new EventListenerRegistry();
            GlobalStepBudgetRegistry budgetRegistry = new GlobalStepBudgetRegistry();
            SpecialistReActRunner reActRunner = new SpecialistReActRunner(fastChatModel, objectMapper, budgetRegistry);

            TriageNode triageNode = new TriageNode(fastChatModel, objectMapper, listenerRegistry);
            LogAgentNode logNode = new LogAgentNode(provider, reActRunner, listenerRegistry);
            SqlAgentNode sqlNode = new SqlAgentNode(provider, reActRunner, listenerRegistry);
            GitAgentNode gitNode = new GitAgentNode(provider, reActRunner, listenerRegistry);
            MetricsAgentNode metricsNode = new MetricsAgentNode(provider, reActRunner, listenerRegistry);
            EvidenceMergeNode mergeNode = new EvidenceMergeNode(listenerRegistry);
            SummaryNode summaryNode = new SummaryNode(reasoningChatModel, objectMapper, listenerRegistry);

            TroubleshootingGraphService graphService = new TroubleshootingGraphService(
                    triageNode, logNode, sqlNode, gitNode, metricsNode, mergeNode, summaryNode, listenerRegistry);

            String targetService = evalCase.targetService() != null ? evalCase.targetService() : "target-demo-service";
            String query = evalCase.alertInput() != null ? evalCase.alertInput().query() : evalCase.title();

            TroubleshootingGraphService.TroubleshootingRunResult result = graphService.execute(
                    new TroubleshootingGraphService.InvestigationCommand(
                            threadId,
                            TriggerSource.EVAL_RUNNER,
                            targetService,
                            query,
                            Map.of("evalCaseId", evalCase.caseId()),
                            15
                    ),
                    event -> {}
            );

            return new EvalExecutionOutput(
                    threadId,
                    result.rootCauseReport(),
                    provider.getCalledTools(),
                    result.totalSteps(),
                    result.totalTokens(),
                    System.currentTimeMillis() - startMs,
                    null
            );
        } catch (Exception ex) {
            log.warn("CompressedMultiAgentRunner failed for {}: {}", evalCase.caseId(), ex.getMessage());
            return new EvalExecutionOutput(
                    threadId,
                    new RootCauseReport(
                            "UNKNOWN",
                            "CompressedMultiAgent 执行异常降级",
                            "Execution error: " + ex.getMessage(),
                            0.1,
                            evalCase.targetService() != null ? evalCase.targetService() : "target-demo-service",
                            List.of(),
                            List.of(),
                            false,
                            null
                    ),
                    provider.getCalledTools(),
                    provider.getTotalToolCalls(),
                    0,
                    System.currentTimeMillis() - startMs,
                    ex.getMessage()
            );
        }
    }
}
