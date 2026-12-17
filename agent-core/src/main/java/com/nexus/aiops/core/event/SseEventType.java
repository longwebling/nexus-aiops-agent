package com.nexus.aiops.core.event;

/**
 * Canonical 11 SSE event types defined in docs/03-api-sse-and-db-schema.md.
 */
public enum SseEventType {
    SESSION_STARTED,
    TRIAGE_COMPLETED,
    AGENT_NODE_STARTED,
    MCP_TOOL_CALLED,
    MCP_TOOL_RESULT,
    EVIDENCE_MERGED,
    APPROVAL_REQUIRED,
    APPROVAL_DECIDED,
    REMEDIATION_VERIFIED,
    REPORT_COMPLETED,
    SESSION_FAILED
}
