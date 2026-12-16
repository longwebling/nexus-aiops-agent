package com.nexus.aiops.mcp.ops.security;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class RedisTokenReplayStore implements TokenReplayStore {

    private static final String KEY_PREFIX = "nexus:ops:used_token:";
    private final StringRedisTemplate redisTemplate;

    public RedisTokenReplayStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public boolean claimOnce(String tokenId, Duration ttl) {
        Boolean newlyClaimed = redisTemplate.opsForValue().setIfAbsent(KEY_PREFIX + tokenId, "1", ttl);
        return Boolean.TRUE.equals(newlyClaimed);
    }
}
