package com.nexus.aiops.core.context;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexus.aiops.core.react.JsonExtractHelper;
import com.nexus.aiops.core.state.StateModels.ProposedOpsAction;
import com.nexus.aiops.core.state.StateModels.RootCauseReport;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strict JSON Schema & semantic validator for {@link RootCauseReport},
 * verifying enum values, non-empty required fields, and mcp-ops-server tool/parameter whitelists.
 */
@Component
public class RootCauseSchemaValidator {

    public static final Set<String> VALID_CATEGORIES = Set.of(
            "SLOW_SQL",
            "CODE_BUG_COMMIT",
            "THREAD_POOL_EXHAUSTION",
            "BAD_CONFIG",
            "LLM_GATEWAY_FAULT",
            "COMPOUND_FAULT",
            "UNKNOWN"
    );

    public static final List<String> VALID_OPS_TOOLS = List.of(
            "rollback_runtime_config",
            "apply_endpoint_rate_limit",
            "reset_business_thread_pool",
            "switch_gateway_degrade_policy"
    );

    public static final Set<String> WHITELISTED_CONFIG_KEYS = Set.of(
            "order.search.useIndexedQuery",
            "order.promo.v2.enabled",
            "order.search.maxPageSize",
            "order.fulfill.downstreamTimeoutMs",
            "order.ai.policyMode",
            "order.ai.fallbackRoute"
    );

    public static final Set<String> VALID_GATEWAY_POLICY_MODES = Set.of(
            "SWITCH_FALLBACK_MODEL",
            "ENABLE_LOCAL_RULE_FALLBACK"
    );

    public record ValidationResult(
            boolean valid,
            String fieldPath,
            String errorMessage,
            RootCauseReport report
    ) {
        public static ValidationResult ok(RootCauseReport report) {
            return new ValidationResult(true, null, null, report);
        }

        public static ValidationResult fail(String fieldPath, String errorMessage) {
            return new ValidationResult(false, fieldPath, errorMessage, null);
        }
    }

    private final ObjectMapper objectMapper;

    public RootCauseSchemaValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public ValidationResult validate(String rawOutput) {
        if (rawOutput == null || rawOutput.isBlank()) {
            return ValidationResult.fail("$", "Output is empty; expected a valid RootCauseReport JSON object");
        }

        String json = JsonExtractHelper.extractJsonObject(rawOutput);
        RootCauseReport report;
        try {
            report = objectMapper.readValue(json, RootCauseReport.class);
        } catch (JsonProcessingException e) {
            return ValidationResult.fail("$", "Invalid JSON or schema deserialization error: " + e.getOriginalMessage());
        } catch (Exception e) {
            return ValidationResult.fail("$", "Failed to parse RootCauseReport JSON: " + e.getMessage());
        }

        if (report == null) {
            return ValidationResult.fail("$", "Deserialized RootCauseReport is null");
        }

        if (isBlank(report.rootCauseCategory()) || !VALID_CATEGORIES.contains(report.rootCauseCategory())) {
            return ValidationResult.fail("rootCauseCategory",
                    "Must be one of " + VALID_CATEGORIES + ", got: " + report.rootCauseCategory());
        }
        if (isBlank(report.summaryTitle())) {
            return ValidationResult.fail("summaryTitle", "Must be a non-blank string");
        }
        if (isBlank(report.rootCauseDetail())) {
            return ValidationResult.fail("rootCauseDetail", "Must be a non-blank string");
        }
        if (isBlank(report.affectedService())) {
            return ValidationResult.fail("affectedService", "Must be a non-blank string");
        }

        double confidence = report.overallConfidence();
        if (Double.isNaN(confidence) || Double.isInfinite(confidence) || confidence < 0.0 || confidence > 1.0) {
            return ValidationResult.fail("overallConfidence",
                    "Must be a finite number in [0.0, 1.0], got: " + confidence);
        }

        if (report.alignedTimeline() == null) {
            return ValidationResult.fail("alignedTimeline", "Must not be null (use [] if empty)");
        }
        if (report.manualAdviceList() == null || report.manualAdviceList().isEmpty()
                || report.manualAdviceList().stream().anyMatch(RootCauseSchemaValidator::isBlank)) {
            return ValidationResult.fail("manualAdviceList",
                    "Must be a non-empty array of non-blank advice strings");
        }

        if (report.requiresHighRiskAction()) {
            ValidationResult actionValidation = validateProposedAction(report.proposedAction());
            if (!actionValidation.valid()) {
                return actionValidation;
            }
        }

        return ValidationResult.ok(report);
    }

    private ValidationResult validateProposedAction(ProposedOpsAction action) {
        if (action == null) {
            return ValidationResult.fail("proposedAction",
                    "Must not be null when requiresHighRiskAction is true");
        }
        if (isBlank(action.toolName()) || !VALID_OPS_TOOLS.contains(action.toolName())) {
            return ValidationResult.fail("proposedAction.toolName",
                    "Unknown or hallucinated ops tool '" + action.toolName()
                            + "'; valid tools are " + VALID_OPS_TOOLS);
        }
        Map<String, Object> args = action.toolArgs();
        if (args == null) {
            return ValidationResult.fail("proposedAction.toolArgs", "Must not be null");
        }

        return switch (action.toolName()) {
            case "rollback_runtime_config" -> validateRollbackConfigArgs(args);
            case "apply_endpoint_rate_limit" -> validateRateLimitArgs(args);
            case "reset_business_thread_pool" -> validateThreadPoolResetArgs(args);
            case "switch_gateway_degrade_policy" -> validateGatewayDegradeArgs(args);
            default -> ValidationResult.fail("proposedAction.toolName",
                    "Unsupported ops tool: " + action.toolName());
        };
    }

    private ValidationResult validateRollbackConfigArgs(Map<String, Object> args) {
        if (!isNonBlankString(args.get("targetService"))) {
            return ValidationResult.fail("proposedAction.toolArgs.targetService", "Required non-blank string");
        }
        Object configKeyObj = args.get("configKey");
        if (!isNonBlankString(configKeyObj)) {
            return ValidationResult.fail("proposedAction.toolArgs.configKey", "Required non-blank string");
        }
        String configKey = ((String) configKeyObj).trim();
        if (!WHITELISTED_CONFIG_KEYS.contains(configKey)) {
            return ValidationResult.fail("proposedAction.toolArgs.configKey",
                    "Config key '" + configKey + "' is not in whitelist " + WHITELISTED_CONFIG_KEYS);
        }
        if (!isNonBlankScalar(args.get("rollbackValue"))) {
            return ValidationResult.fail("proposedAction.toolArgs.rollbackValue", "Required non-blank value");
        }
        if (!isNonBlankString(args.get("reason"))) {
            return ValidationResult.fail("proposedAction.toolArgs.reason", "Required non-blank string");
        }
        return ValidationResult.ok(null);
    }

    private ValidationResult validateRateLimitArgs(Map<String, Object> args) {
        if (!isNonBlankString(args.get("targetService"))) {
            return ValidationResult.fail("proposedAction.toolArgs.targetService", "Required non-blank string");
        }
        if (!isNonBlankString(args.get("endpoint"))) {
            return ValidationResult.fail("proposedAction.toolArgs.endpoint", "Required non-blank string");
        }
        if (!isWholeNumberInRange(args.get("qpsLimit"), 1, 5000)) {
            return ValidationResult.fail("proposedAction.toolArgs.qpsLimit",
                    "Required integer in range [1, 5000], got: " + args.get("qpsLimit"));
        }
        Object durationObj = args.get("durationSeconds");
        if (durationObj != null && !isWholeNumberInRange(durationObj, 1, 86400)) {
            return ValidationResult.fail("proposedAction.toolArgs.durationSeconds",
                    "Optional durationSeconds must be an integer in range [1, 86400], got: " + durationObj);
        }
        if (!isNonBlankString(args.get("reason"))) {
            return ValidationResult.fail("proposedAction.toolArgs.reason", "Required non-blank string");
        }
        return ValidationResult.ok(null);
    }

    private ValidationResult validateThreadPoolResetArgs(Map<String, Object> args) {
        if (!isNonBlankString(args.get("targetService"))) {
            return ValidationResult.fail("proposedAction.toolArgs.targetService", "Required non-blank string");
        }
        if (!isNonBlankString(args.get("poolName"))) {
            return ValidationResult.fail("proposedAction.toolArgs.poolName", "Required non-blank string");
        }
        if (!isWholeNumberInRange(args.get("newMaxPoolSize"), 4, 128)) {
            return ValidationResult.fail("proposedAction.toolArgs.newMaxPoolSize",
                    "Required integer in range [4, 128], got: " + args.get("newMaxPoolSize"));
        }
        Object timeoutObj = args.get("downstreamTimeoutMs");
        if (timeoutObj != null && !isWholeNumberInRange(timeoutObj, 50, 60000)) {
            return ValidationResult.fail("proposedAction.toolArgs.downstreamTimeoutMs",
                    "Optional downstreamTimeoutMs must be an integer in range [50, 60000], got: " + timeoutObj);
        }
        Object purgeObj = args.get("purgeQueuedTasks");
        if (purgeObj != null && !(purgeObj instanceof Boolean)) {
            return ValidationResult.fail("proposedAction.toolArgs.purgeQueuedTasks",
                    "Optional purgeQueuedTasks must be a boolean, got: " + purgeObj);
        }
        if (!isNonBlankString(args.get("reason"))) {
            return ValidationResult.fail("proposedAction.toolArgs.reason", "Required non-blank string");
        }
        return ValidationResult.ok(null);
    }

    private ValidationResult validateGatewayDegradeArgs(Map<String, Object> args) {
        if (!isNonBlankString(args.get("targetService"))) {
            return ValidationResult.fail("proposedAction.toolArgs.targetService", "Required non-blank string");
        }
        Object policyModeObj = args.get("policyMode");
        if (!isNonBlankString(policyModeObj) || !VALID_GATEWAY_POLICY_MODES.contains(((String) policyModeObj).trim())) {
            return ValidationResult.fail("proposedAction.toolArgs.policyMode",
                    "Required policyMode in " + VALID_GATEWAY_POLICY_MODES + ", got: " + policyModeObj);
        }
        Object fallbackObj = args.get("fallbackRouteAlias");
        if (fallbackObj != null && !isNonBlankString(fallbackObj)) {
            return ValidationResult.fail("proposedAction.toolArgs.fallbackRouteAlias",
                    "Optional fallbackRouteAlias must be a non-blank string");
        }
        if (!isNonBlankString(args.get("reason"))) {
            return ValidationResult.fail("proposedAction.toolArgs.reason", "Required non-blank string");
        }
        return ValidationResult.ok(null);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static boolean isNonBlankString(Object obj) {
        return obj instanceof String s && !s.isBlank();
    }

    private static boolean isNonBlankScalar(Object obj) {
        if (obj instanceof String s) {
            return !s.isBlank();
        }
        return obj instanceof Number || obj instanceof Boolean;
    }

    private static boolean isWholeNumberInRange(Object obj, long min, long max) {
        if (!(obj instanceof Number num)) {
            return false;
        }
        if (num instanceof Double d) {
            if (!Double.isFinite(d) || d != Math.rint(d)) {
                return false;
            }
            return d >= min && d <= max;
        }
        if (num instanceof Float f) {
            if (!Float.isFinite(f) || f != Math.rint(f)) {
                return false;
            }
            return f >= min && f <= max;
        }
        if (num instanceof BigDecimal bd) {
            try {
                long v = bd.longValueExact();
                return v >= min && v <= max;
            } catch (ArithmeticException ex) {
                return false;
            }
        }
        long val = num.longValue();
        return val >= min && val <= max;
    }
}
