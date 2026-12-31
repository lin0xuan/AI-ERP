package com.aierp.erp.auth;

import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 内存态 Redis 字符串替身：按脚本类型真实维护 HashMap 计数/TTL/删除语义（非预编程 thenReturn 序列），
 * 用于在 CI 无外部 Redis 的环境下确定性地验证登录防爆破计数与一次性票据的原子消费逻辑。
 */
public class FakeStringRedisTemplate extends StringRedisTemplate {

    private final Map<String, String> store = new ConcurrentHashMap<>();
    private final Map<String, Long> expireAtMs = new ConcurrentHashMap<>();
    public final AtomicInteger scriptExecutions = new AtomicInteger();

    @Override
    @SuppressWarnings("unchecked")
    public ValueOperations<String, String> opsForValue() {
        return Mockito.mock(ValueOperations.class, invocation -> {
            String name = invocation.getMethod().getName();
            String key = String.valueOf((Object) invocation.getArgument(0));
            switch (name) {
                case "get" -> {
                    evictIfExpired(key);
                    return store.get(key);
                }
                case "setIfAbsent" -> {
                    evictIfExpired(key);
                    String value = String.valueOf((Object) invocation.getArgument(1));
                    long ttlSeconds = -1;
                    if (invocation.getArguments().length == 3) {
                        Object third = invocation.getArgument(2);
                        if (third instanceof Duration d) ttlSeconds = d.getSeconds();
                        else if (third instanceof Long l) ttlSeconds = l;
                    }
                    String prev = store.putIfAbsent(key, value);
                    if (prev != null) return false;
                    if (ttlSeconds > 0) expireAtMs.put(key, System.currentTimeMillis() + ttlSeconds * 1000L);
                    else expireAtMs.remove(key);
                    return true;
                }
                case "set" -> {
                    String value = String.valueOf((Object) invocation.getArgument(1));
                    long ttlSeconds = -1;
                    if (invocation.getArguments().length == 3) {
                        Object third = invocation.getArgument(2);
                        if (third instanceof Duration d) ttlSeconds = d.getSeconds();
                        else if (third instanceof Long l) ttlSeconds = l;
                    } else if (invocation.getArguments().length == 4) {
                        long t = ((Number) invocation.getArgument(2)).longValue();
                        TimeUnit unit = (TimeUnit) invocation.getArgument(3);
                        ttlSeconds = unit.toSeconds(t);
                    }
                    store.put(key, value);
                    if (ttlSeconds > 0) expireAtMs.put(key, System.currentTimeMillis() + ttlSeconds * 1000L);
                    else expireAtMs.remove(key);
                    return null;
                }
                default -> throw new UnsupportedOperationException("Fake opsForValue method: " + name);
            }
        });
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
        scriptExecutions.incrementAndGet();
        String lua = script.getScriptAsString().toLowerCase(Locale.ROOT);
        String key = keys.get(0);
        evictIfExpired(key);
        if (lua.contains("==") && lua.contains("'del'")) {
            String expected = String.valueOf(args.length > 0 ? args[0] : "");
            String current = store.get(key);
            if (current != null && current.equals(expected)) {
                store.remove(key);
                expireAtMs.remove(key);
                return (T) Long.valueOf(1L);
            }
            return (T) Long.valueOf(0L);
        }
        if (lua.contains("incr")) {
            long ttl = args.length > 0 ? Long.parseLong(String.valueOf(args[0])) : 600L;
            long cur = store.containsKey(key) ? Long.parseLong(store.get(key)) : 0L;
            long next = cur + 1;
            store.put(key, String.valueOf(next));
            if (ttl > 0) expireAtMs.put(key, System.currentTimeMillis() + ttl * 1000L);
            return (T) Long.valueOf(next);
        }
        if (lua.contains("'get'") && lua.contains("'del'")) {
            String v = store.remove(key);
            expireAtMs.remove(key);
            return (T) v;
        }
        throw new IllegalArgumentException("FakeStringRedisTemplate 未识别的脚本语义: " + script.getScriptAsString());
    }

    @Override
    public Long getExpire(String key, TimeUnit timeUnit) {
        evictIfExpired(key);
        Long at = expireAtMs.get(key);
        if (at == null) return -1L;
        long remainMs = at - System.currentTimeMillis();
        if (remainMs < 0) return -2L;
        return timeUnit.convert(Math.max(1L, remainMs), TimeUnit.MILLISECONDS);
    }

    @Override
    public Boolean delete(String key) {
        expireAtMs.remove(key);
        return store.remove(key) != null;
    }

    private void evictIfExpired(String key) {
        Long at = expireAtMs.get(key);
        if (at != null && System.currentTimeMillis() > at) {
            store.remove(key);
            expireAtMs.remove(key);
        }
    }
}
