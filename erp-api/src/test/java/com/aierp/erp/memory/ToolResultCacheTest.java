package com.aierp.erp.memory;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.annotation.Tool;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ToolResultCacheTest {
    public static class CounterTool {
        final AtomicInteger calls = new AtomicInteger();
        @Tool(description = "count") public String lookup(String keyword) {
            return keyword + "#" + calls.incrementAndGet();
        }
    }

    @Test void sameTurnCacheAvoidsDuplicateInvocationAndKeepsTraceRecords() {
        var store = mock(MemoryStore.class);
        when(store.startWork(anyLong(), anyString(), anyString(), anyInt(), anyString(), anyString())).thenReturn("w");
        var cache = new ToolResultCache(30, 100);
        var tool = new CounterTool();
        var turn = cache.begin("ALL");
        var callbacks = MemoryTools.observe(store, 42, "s", "r", null, turn, tool);
        String first = com.alibaba.fastjson2.JSON.parseObject(callbacks[0].call("{\"keyword\":\"库存\"}"), String.class);
        String second = com.alibaba.fastjson2.JSON.parseObject(callbacks[0].call("{\"keyword\":\"库存\"}"), String.class);
        assertEquals("库存#1", first);
        assertEquals(first, second);
        assertEquals(1, tool.calls.get());
        assertEquals(1, turn.hits());
        // 缓存命中仍写入工作记录和 trace 步骤，保证评测/审计可追溯
        verify(store, times(2)).finishWork(eq(42L), eq("w"), anyString(), eq("completed"));
    }

    @Test void scopeIsolationAndArgumentOrderNormalization() {
        var cache = new ToolResultCache(30, 100);
        var tool = new CounterTool();
        var admin = cache.begin("ALL");
        var scoped = cache.begin("(merchant_id=7)");
        var adminCallbacks = MemoryTools.observe(mock(MemoryStore.class), 1, "s", "r", null, admin, tool);
        var scopedCallbacks = MemoryTools.observe(mock(MemoryStore.class), 2, "s", "r", null, scoped, tool);
        String first = String.valueOf(adminCallbacks[0].call("{\"keyword\":\"A\"}"));
        String scopedResult = String.valueOf(scopedCallbacks[0].call("{\"keyword\":\"A\"}"));
        assertEquals("\"A#1\"", first);
        assertEquals("\"A#2\"", scopedResult, "不同数据范围不得共享缓存");
        // 同参数的另一个 scope 内第二次调用走缓存；参数 key 顺序规范化不影响命中
        var adminAgain = cache.begin("ALL");
        var sameScope = MemoryTools.observe(mock(MemoryStore.class), 1, "s2", "r2", null, adminAgain, tool);
        assertEquals(first, String.valueOf(sameScope[0].call("{\"keyword\":\"A\"}")));
        assertEquals(1, adminAgain.hits());
    }

    @Test void dynamicWorkMemoryAndDatacenterToolsAreNotSharedAcrossTurns() {
        assertFalse(ToolResultCache.sharedEligible("getDataCenterMetrics"));
        assertFalse(ToolResultCache.sharedEligible("getBusinessInsightsTrend"));
        assertTrue(ToolResultCache.sharedEligible("getOrderList"));
        var cache = new ToolResultCache(30, 100);
        var turn1 = cache.begin("ALL");
        turn1.put("readWorkMemory", "{}", "v1");
        assertNull(turn1.get("readWorkMemory", "{}"));
        turn1.put("getDataCenterMetrics", "{\"from\":\"2026-01-01\"}", "{\"netSales\":1}");
        assertEquals("{\"netSales\":1}", turn1.get("getDataCenterMetrics", "{\"from\":\"2026-01-01\"}"));
        var turn2 = cache.begin("ALL");
        assertNull(turn2.get("getDataCenterMetrics", "{\"from\":\"2026-01-01\"}"), "中台快照结果不跨轮缓存");
        turn1.put("getOrderList", "{\"a\":2,\"b\":1}", "orders");
        assertEquals("orders", turn2.get("getOrderList", "{\"b\":1,\"a\":2}"));
    }

    @Test void expiredSharedEntryIsRecomputed() throws Exception {
        var cache = new ToolResultCache(0, 100); // 禁用跨轮缓存时只保留轮内缓存
        var turn = cache.begin("ALL");
        turn.put("getOrderList", "{}", "v");
        assertEquals("v", turn.get("getOrderList", "{}"));
        assertNull(cache.begin("ALL").get("getOrderList", "{}"));
    }
}