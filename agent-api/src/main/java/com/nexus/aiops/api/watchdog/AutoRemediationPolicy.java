package com.nexus.aiops.api.watchdog;

import com.nexus.aiops.core.state.StateModels.ProposedOpsAction;
import com.nexus.aiops.core.state.StateModels.RootCauseReport;
import com.nexus.aiops.core.state.StateModels.TriggerSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runtime-mutable policy governing both built-in anomaly patrol and policy-guarded auto-remediation.
 * Auto-remediation defaults to OFF (Human-in-the-loop primary safety baseline) and never bypasses
 * distributed approval locks, single-use HMAC tokens, approval_record auditing, or VerifyNode checks.
 */
@Component
@EnableConfigurationProperties(WatchdogProperties.class)
public class AutoRemediationPolicy {

    private final AtomicBoolean watchdogEnabled;
    private final AtomicBoolean autoRemediationEnabled;
    private final AtomicReference<Double> minConfidence;
    private final Set<String> allowedTools;

    public AutoRemediationPolicy(WatchdogProperties properties) {
        this.watchdogEnabled = new AtomicBoolean(properties.isEnabled());
        this.autoRemediationEnabled = new AtomicBoolean(properties.isAutoRemediationEnabled());
        this.minConfidence = new AtomicReference<>(clampConfidence(properties.getAutoRemediationMinConfidence()));
        this.allowedTools = properties.allowedToolSet();
    }

    public boolean isWatchdogEnabled() {
        return watchdogEnabled.get();
    }

    public void setWatchdogEnabled(boolean enabled) {
        watchdogEnabled.set(enabled);
    }

    public boolean isAutoRemediationEnabled() {
        return autoRemediationEnabled.get();
    }

    public void setAutoRemediationEnabled(boolean enabled) {
        autoRemediationEnabled.set(enabled);
    }

    public double getMinConfidence() {
        return minConfidence.get();
    }

    public void setMinConfidence(double confidence) {
        minConfidence.set(clampConfidence(confidence));
    }

    public Set<String> getAllowedTools() {
        return allowedTools;
    }

    public boolean shouldAutoApprove(TriggerSource triggerSource, RootCauseReport report) {
        if (!autoRemediationEnabled.get()) {
            return false;
        }
        if (triggerSource != TriggerSource.ALERT_WEBHOOK) {
            return false;
        }
        if (report == null || !report.requiresHighRiskAction() || report.proposedAction() == null) {
            return false;
        }
        ProposedOpsAction action = report.proposedAction();
        if (action.toolName() == null || !allowedTools.contains(action.toolName().trim())) {
            return false;
        }
        return report.overallConfidence() >= minConfidence.get();
    }

    private static double clampConfidence(double v) {
        return Math.max(0.5, Math.min(1.0, v));
    }
}
