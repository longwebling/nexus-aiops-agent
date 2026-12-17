package com.nexus.aiops.core.nodes;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.action.NodeAction;
import com.nexus.aiops.core.checkpoint.ApprovalTokenSigner;
import com.nexus.aiops.core.event.IncidentEvent;
import com.nexus.aiops.core.event.IncidentEventListener;
import com.nexus.aiops.core.graph.EventListenerRegistry;
import com.nexus.aiops.core.mcp.OpsMcpClient;
import com.nexus.aiops.core.state.GraphStateKeys;
import com.nexus.aiops.core.state.StateModels.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Controlled High-Risk Remediation Node (resumed only after Human Approval + Redis Checkpoint).
 * Never reachable without a valid APPROVED ApprovalTicket carrying a single-use HMAC _approvalToken.
 */
@Component
public class OpsExecuteNode implements NodeAction {

    private static final Logger log = LoggerFactory.getLogger(OpsExecuteNode.class);
    public static final String NODE_NAME = "OpsExecuteNode";

    private final OpsMcpClient opsMcpClient;
    private final ApprovalTokenSigner tokenSigner;
    private final EventListenerRegistry listenerRegistry;

    public OpsExecuteNode(
            OpsMcpClient opsMcpClient,
            ApprovalTokenSigner tokenSigner,
            EventListenerRegistry listenerRegistry
    ) {
        this.opsMcpClient = opsMcpClient;
        this.tokenSigner = tokenSigner;
        this.listenerRegistry = listenerRegistry;
    }

    @Override
    public Map<String, Object> apply(OverAllState state) {
        String threadId = state.value(GraphStateKeys.THREAD_ID, String.class).orElse("unknown");
        IncidentEventListener listener = listenerRegistry.get(threadId);
        RootCauseReport report = state.value(GraphStateKeys.ROOT_CAUSE_REPORT, RootCauseReport.class).orElse(null);
        ProposedOpsAction proposed = report != null ? report.proposedAction() : null;

        ApprovalTicket ticket = state.value(GraphStateKeys.APPROVAL_TICKET, ApprovalTicket.class).orElse(null);
        if (ticket == null && state.humanFeedback() != null && state.humanFeedback().data() != null) {
            Object fbTicket = state.humanFeedback().data().get(GraphStateKeys.APPROVAL_TICKET);
            if (fbTicket instanceof ApprovalTicket t) {
                ticket = t;
            }
        }

        String mcpServer = ticket != null && ticket.mcpServer() != null
                ? ticket.mcpServer()
                : (proposed != null && proposed.mcpServer() != null ? proposed.mcpServer() : OpsMcpClient.OPS_SERVER_NAME);
        String toolName = ticket != null && ticket.toolName() != null
                ? ticket.toolName()
                : (proposed != null ? proposed.toolName() : "unknown_ops_tool");

        Map<String, Object> rawParams = Map.of();
        if (ticket != null) {
            rawParams = (ticket.finalParams() != null && !ticket.finalParams().isEmpty())
                    ? ticket.finalParams()
                    : (ticket.originalParams() != null ? ticket.originalParams() : Map.of());
        } else if (proposed != null && proposed.toolArgs() != null) {
            rawParams = proposed.toolArgs();
        }
        Map<String, Object> normalizedParams = tokenSigner.normalizeBusinessParams(toolName, rawParams);

        if (ticket == null || ticket.decision() != ApprovalDecisionStatus.APPROVED
                || ticket.approvalToken() == null || ticket.approvalToken().isBlank()) {
            String err = "403 UNAUTHORIZED_HIGH_RISK_ACTION: Missing approved ApprovalTicket or single-use _approvalToken";
            log.warn("OpsExecuteNode blocked execution for threadId={}: {}", threadId, err);
            OpsExecutionResult denied = new OpsExecutionResult(
                    false, mcpServer, toolName, normalizedParams, err, Map.of(), err, Instant.now());
            emitResultEvent(listener, threadId, mcpServer, toolName, normalizedParams, denied, 0L);
            return Map.of(GraphStateKeys.OPS_EXECUTION_RESULT, denied);
        }

        Map<String, Object> callPayload = new LinkedHashMap<>();
        callPayload.put("stepIndex", 1);
        callPayload.put("agentName", NODE_NAME);
        callPayload.put("mcpServer", mcpServer);
        callPayload.put("toolName", toolName);
        callPayload.put("toolArgs", normalizedParams);
        listener.onEvent(IncidentEvent.toolCalled(
                threadId, NODE_NAME, 1, mcpServer, toolName, normalizedParams, callPayload));

        long start = System.currentTimeMillis();
        OpsExecutionResult result;
        try {
            result = opsMcpClient.executeTool(toolName, normalizedParams, ticket.approvalToken());
        } catch (Exception ex) {
            log.error("OpsExecuteNode exception calling {} for threadId={}: {}", toolName, threadId, ex.getMessage(), ex);
            result = new OpsExecutionResult(
                    false, mcpServer, toolName, normalizedParams,
                    "高危运维工具执行异常: " + ex.getMessage(), Map.of(), ex.getMessage(), Instant.now());
        }
        long latencyMs = System.currentTimeMillis() - start;

        emitResultEvent(listener, threadId, mcpServer, toolName, normalizedParams, result, latencyMs);
        return Map.of(GraphStateKeys.OPS_EXECUTION_RESULT, result);
    }

    private void emitResultEvent(
            IncidentEventListener listener,
            String threadId,
            String mcpServer,
            String toolName,
            Map<String, Object> params,
            OpsExecutionResult result,
            long latencyMs
    ) {
        String status = result.success() ? "SUCCESS" : "FAILED";
        String summary = result.success()
                ? result.summary()
                : (result.errorMessage() != null && !result.errorMessage().isBlank()
                ? result.errorMessage() : result.summary());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("stepIndex", 1);
        payload.put("agentName", NODE_NAME);
        payload.put("mcpServer", mcpServer);
        payload.put("toolName", toolName);
        payload.put("success", result.success());
        payload.put("truncated", false);
        payload.put("summary", summary);
        payload.put("latencyMs", latencyMs);
        payload.put("status", status);
        if (result.data() != null && !result.data().isEmpty()) {
            payload.put("data", result.data());
        }

        listener.onEvent(IncidentEvent.toolResult(
                threadId, NODE_NAME, 1, mcpServer, toolName, params,
                summary, false, latencyMs, status, payload));
    }
}
