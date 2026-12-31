package com.aierp.erp.notify;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * 基于 Redis 的轻量分布式任务锁（SET NX + TTL + Lua 校验持有者令牌后删除）。
 * 用于多实例部署下定时任务防重入；锁释放绝不误删其他持有者刚加的锁。
 */
@Component
public class RedisTaskLock {

    private static final Logger log = LoggerFactory.getLogger(RedisTaskLock.class);

    private static final String UNLOCK_LUA =
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end";

    private final StringRedisTemplate stringRedisTemplate;

    public RedisTaskLock(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    /**
     * 尝试获取锁，返回持有令牌；未获取到（已有实例持有或 Redis 异常）返回 null（调用方跳过本轮）。
     */
    public String tryLock(String key, Duration ttl) {
        String token = UUID.randomUUID().toString().replace("-", "");
        try {
            Boolean ok = stringRedisTemplate.opsForValue().setIfAbsent(key, token, ttl);
            return Boolean.TRUE.equals(ok) ? token : null;
        } catch (RuntimeException e) {
            log.warn("获取定时任务分布式锁异常 key={}，本轮安全跳过: {}", key, e.toString());
            return null;
        }
    }

    public void unlock(String key, String token) {
        if (token == null || token.isEmpty()) {
            return;
        }
        try {
            DefaultRedisScript<Long> script = new DefaultRedisScript<>(UNLOCK_LUA, Long.class);
            stringRedisTemplate.execute(script, List.of(key), token);
        } catch (RuntimeException e) {
            log.warn("释放定时任务分布式锁异常 key={}（等待 TTL 自动过期）: {}", key, e.toString());
        }
    }
}
