package com.tomatolive.dispatch;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

// A delayed queue: a Redis sorted set where the score is "do not process before this time"
@Component
public class DispatchQueue {
    private static final String KEY = "dispatch:queue";
    private final StringRedisTemplate redis;

    public DispatchQueue(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void add(long orderId, long delayMs) {
        redis.opsForZSet().add(KEY, Long.toString(orderId), System.currentTimeMillis() + delayMs);
    }

    // Returns one due order id, or null. Only the caller whose remove succeeds gets it.
    public Long poll() {
        var due = redis.opsForZSet().rangeByScore(KEY, 0, System.currentTimeMillis(), 0, 1);
        if (due == null || due.isEmpty()) {
            return null;
        }
        String id = due.iterator().next();
        Long removed = redis.opsForZSet().remove(KEY, id);
        return removed != null && removed == 1 ? Long.parseLong(id) : null;
    }
}
