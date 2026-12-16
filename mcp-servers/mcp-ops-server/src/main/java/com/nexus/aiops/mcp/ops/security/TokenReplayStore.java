package com.nexus.aiops.mcp.ops.security;

import java.time.Duration;

/**
 * Atomic single-use token consumption store preventing approval token replay attacks.
 */
public interface TokenReplayStore {
    /**
     * @return true if tokenId was newly claimed (first use), false if already consumed.
     */
    boolean claimOnce(String tokenId, Duration ttl);
}
