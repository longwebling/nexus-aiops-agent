package com.nexus.aiops.core.checkpoint;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Distributed SET NX approval anti-duplication lock:
 * SET nexus:lock:approve:{threadId} {requestId} NX EX 30
 * Only the lock owner matching requestId may release the lock.
 */
@Component
public class RedisApprovalLockService {

    public static final String KEY_PREFIX = "nexus:lock:approve:";
    private static final Duration LOCK_TTL = Duration.ofSeconds(30);
    private static final DefaultRedisScript<Long> RELEASE_IF_OWNER_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );

    private final StringRedisTemplate redisTemplate;

    public RedisApprovalLockService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * Attempts to acquire the exclusive approval lock for threadId.
     *
     * @return unique requestId token if lock acquired, or null if already locked.
     */
    public String tryAcquire(String threadId) {
        if (threadId == null || threadId.isBlank()) {
            return null;
        }
        String requestId = UUID.randomUUID().toString();
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(keyFor(threadId), requestId, LOCK_TTL);
        return Boolean.TRUE.equals(acquired) ? requestId : null;
    }

    public void release(String threadId, String requestId) {
        if (threadId == null || threadId.isBlank() || requestId == null || requestId.isBlank()) {
            return;
        }
        String key = keyFor(threadId);
        try {
            redisTemplate.execute(RELEASE_IF_OWNER_SCRIPT, List.of(key), requestId);
        } catch (Exception ignored) {
            // Fallback safe check if script execution is mocked or unsupported
            String current = redisTemplate.opsForValue().get(key);
            if (requestId.equals(current)) {
                redisTemplate.delete(key);
            }
        }
    }

    public static String keyFor(String threadId) {
        return KEY_PREFIX + threadId;
    }
}
