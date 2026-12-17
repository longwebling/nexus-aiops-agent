package com.nexus.aiops.api.service;

import java.time.Duration;
import java.util.Optional;

/**
 * Deduplication store for Alertmanager webhook storm protection (5-minute cooldown per fingerprint).
 */
public interface AlertDedupStore {

    /**
     * Attempts to claim a fingerprint for the given threadId.
     *
     * @return empty if newly claimed, or the existing threadId if already active in cooldown window.
     */
    Optional<String> claimOrGetExisting(String fingerprint, String candidateThreadId, Duration cooldown);
}
