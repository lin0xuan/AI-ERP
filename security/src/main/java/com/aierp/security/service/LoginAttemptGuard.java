package com.aierp.security.service;

import com.aierp.common.constant.CacheConstants;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Redis Lua 原子自增 + 过期窗口的登录失败计数器（跨实例共享、防并发穿透）。
 * 仅对真实口令认证失败计数；基础设施故障不计数，避免数据库抖动导致全站账号被锁。
 */
@Component
public class LoginAttemptGuard {

    private static final String INCR_AND_EXPIRE_LUA =
            "local c = redis.call('incr', KEYS[1]); redis.call('expire', KEYS[1], ARGV[1]); return c";

    private static final DefaultRedisScript<Long> INCR_SCRIPT = new DefaultRedisScript<>(INCR_AND_EXPIRE_LUA, Long.class);

    private final StringRedisTemplate stringRedisTemplate;

    public LoginAttemptGuard(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    private static String key(String username) {
        String normalized = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        return CacheConstants.PWD_ERR_CNT_KEY + normalized;
    }

    /** 记录一次口令失败并返回当前窗口累计失败次数。 */
    public long recordFailure(String username, long windowSeconds) {
        Long count = stringRedisTemplate.execute(INCR_SCRIPT, Collections.singletonList(key(username)), String.valueOf(Math.max(1L, windowSeconds)));
        return count == null ? 1L : count;
    }

    /** 查询当前窗口已累计失败次数。 */
    public long currentFailures(String username) {
        String value = stringRedisTemplate.opsForValue().get(key(username));
        if (value == null || value.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    public long remainingSeconds(String username) {
        Long remain = stringRedisTemplate.getExpire(key(username), TimeUnit.SECONDS);
        return remain == null ? -2L : remain;
    }

    /** 登录成功后清零失败计数。 */
    public void reset(String username) {
        stringRedisTemplate.delete(key(username));
    }
}
