package com.aierp.erp.memory;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 工具结果缓存：
 * 1) 每轮对话内相同工具+相同参数直接复用，兼容模型重复调用同一查询；
 * 2) 非中台实时工具在短 TTL 内跨轮复用，TTL 到期或容量淘汰；
 * 3) key 包含 ToolDataScope 签名，不同数据权限之间不会串数据；
 * 4) 中台指标/趋势/洞察依赖快照批次，不跨轮缓存，只在同一轮内复用；readWorkMemory 动态读取工作记忆，不缓存。
 * 只缓存成功结果；失败调用仍走原路径并记录。
 */
@Component
public class ToolResultCache {
    private static final long MAX_TTL_SECONDS = 300;
    private final long ttlMillis;
    private final int maxEntries;
    private final ConcurrentHashMap<String, Entry> shared = new ConcurrentHashMap<>();

    public ToolResultCache(@Value("${ai.tool-cache.ttl-seconds:30}") long ttlSeconds,
                           @Value("${ai.tool-cache.max-entries:1000}") int maxEntries) {
        long bounded = Math.max(0, Math.min(MAX_TTL_SECONDS, ttlSeconds));
        this.ttlMillis = bounded * 1000L;
        this.maxEntries = Math.max(10, Math.min(10000, maxEntries));
    }

    public Turn begin(String scopeKey) {
        return new Turn(scopeKey == null ? "" : scopeKey);
    }

    public void clear() {
        shared.clear();
    }

    public int sharedSize() {
        evictExpired();
        return shared.size();
    }

    private record Entry(String value, long expiresAt) {}

    public final class Turn {
        private final String scopeKey;
        private final Map<String, String> local = new LinkedHashMap<>();
        private final AtomicInteger hits = new AtomicInteger();

        private Turn(String scopeKey) {
            this.scopeKey = scopeKey;
        }

        /** 返回 null 表示未命中；命中会同时增加本轮 cacheHits。 */
        public String get(String tool, String input) {
            if (!cacheable(tool)) return null;
            String args = normalizeArguments(input);
            String cacheKey = scopeKey + "\u0000" + tool + "\u0000" + args;
            String value = local.get(cacheKey);
            if (value != null) {
                hits.incrementAndGet();
                return value;
            }
            if (sharedEligible(tool) && ttlMillis > 0) {
                Entry entry = shared.get(cacheKey);
                if (entry != null) {
                    if (entry.expiresAt() > System.currentTimeMillis()) {
                        local.put(cacheKey, entry.value());
                        hits.incrementAndGet();
                        return entry.value();
                    }
                    shared.remove(cacheKey, entry);
                }
            }
            return null;
        }

        public void put(String tool, String input, String output) {
            if (output == null || !cacheable(tool)) return;
            String args = normalizeArguments(input);
            String cacheKey = scopeKey + "\u0000" + tool + "\u0000" + args;
            local.put(cacheKey, output);
            if (sharedEligible(tool) && ttlMillis > 0) {
                if (shared.size() >= maxEntries) evictExpired();
                if (shared.size() >= maxEntries) evictOne();
                shared.put(cacheKey, new Entry(output, System.currentTimeMillis() + ttlMillis));
            }
        }

        public int hits() {
            return hits.get();
        }
    }

    private static boolean cacheable(String tool) {
        return tool != null && !tool.startsWith("readWorkMemory");
    }

    /** 中台结果随快照批次变化，只做轮内缓存，不做跨轮短缓存。 */
    static boolean sharedEligible(String tool) {
        return !(tool.startsWith("getDataCenter") || tool.startsWith("getBusinessInsights"));
    }

    private void evictExpired() {
        long now = System.currentTimeMillis();
        shared.entrySet().removeIf(e -> e.getValue().expiresAt() <= now);
    }

    private void evictOne() {
        Iterator<String> it = shared.keySet().iterator();
        if (it.hasNext()) {
            it.next();
            it.remove();
        }
    }

    /** 参数规范化：对象 key 排序、去除空白差异，确保 {"a":1,"b":2} 与 {"b":2,"a":1} 命中同一缓存。 */
    static String normalizeArguments(String input) {
        if (input == null || input.isBlank()) return "";
        try {
            Object parsed = JSON.parse(input);
            if (parsed instanceof JSONObject obj) return JSON.toJSONString(sortObject(obj));
            return JSON.toJSONString(parsed);
        } catch (RuntimeException ignored) {
            return input.trim();
        }
    }

    private static Object sortObject(Map<?, ?> source) {
        Map<String, Object> sorted = new TreeMap<>();
        for (var entry : source.entrySet()) {
            sorted.put(String.valueOf(entry.getKey()), sortValue(entry.getValue()));
        }
        return sorted;
    }

    private static Object sortValue(Object value) {
        if (value instanceof Map<?, ?> map) return sortObject(map);
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object item : list) out.add(sortValue(item));
            return out;
        }
        return value;
    }
}