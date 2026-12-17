package com.nexus.aiops.api.service;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

@Component
public class RedisAlertDedupStore implements AlertDedupStore {

    private static final String KEY_PREFIX = "nexus:alert:dedup:";
    private final StringRedisTemplate redisTemplate;

    public RedisAlertDedupStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public Optional<String> claimOrGetExisting(String fingerprint, String candidateThreadId, Duration cooldown) {
        String key = KEY_PREFIX + fingerprint;
        Boolean claimed = redisTemplate.opsForValue().setIfAbsent(key, candidateThreadId, cooldown);
        if (Boolean.TRUE.equals(claimed)) {
            return Optional.empty();
        }
        String existing = redisTemplate.opsForValue().get(key);
        return Optional.ofNullable(existing);
    }
}
