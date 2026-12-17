package com.aierp.erp.serviceImpl;

import com.alibaba.fastjson2.JSON;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ChatChartTest {
    @Test
    void trendToolResultBecomesLineChart() {
        String output = """
                {"from":"2026-12-10","to":"2026-12-16","granularity":"day","batchId":"b1",
                 "series":[
                   {"bucket":"2026-12-10","paidAmount":100.00,"refundAmount":10.00,"netSales":90.00},
                   {"bucket":"2026-12-11","paidAmount":120.50,"refundAmount":20.50,"netSales":100.00}]}
                """;
        Map<String, Object> chart = ChatService.chartForTool("getDataCenterTrend", output);
        assertNotNull(chart);
        assertEquals("line", chart.get("type"));
        assertEquals("元", chart.get("unit"));
        var x = (java.util.List<?>) chart.get("xAxis");
        assertEquals(2, x.size());
        assertEquals("2026-12-10", x.get(0));
        var series = (java.util.List<?>) chart.get("series");
        assertEquals(3, series.size());
        assertTrue(String.valueOf(chart.get("title")).contains("经营趋势"));
        assertTrue(String.valueOf(chart.get("source")).contains("b1"));
    }

    @Test
    void insightsToolResultAlsoBuildsLineChart() {
        String output = """
                {"from":"2026-12-15","to":"2026-12-16","batchId":"b2",
                 "series":[{"bucket":"2026-12-15","paidAmount":50,"refundAmount":0,"netSales":50}]}
                """;
        Map<String, Object> chart = ChatService.chartForTool("getBusinessInsights", output);
        assertNotNull(chart);
        assertEquals("line", chart.get("type"));
        assertTrue(String.valueOf(chart.get("title")).contains("经营洞察"));
    }

    @Test
    void breakdownToolResultBecomesBarChartWithMetricLabel() {
        String output = """
                {"from":"2026-12-10","to":"2026-12-16","batchId":"b1","sortBy":"netSales",
                 "rows":[{"shopCode":"1:1","shopName":"一号店","netSales":160.00},
                         {"shopCode":"1:2","shopName":"1:2","netSales":10.00}]}
                """;
        Map<String, Object> chart = ChatService.chartForTool("getDataCenterBreakdown", output);
        assertNotNull(chart);
        assertEquals("bar", chart.get("type"));
        assertEquals("店铺排行 · 净销售额", chart.get("title"));
        var x = (java.util.List<?>) chart.get("xAxis");
        assertEquals("一号店", x.get(0));
    }

    @Test
    void nonChartToolsAndMalformedOutputAreIgnored() {
        assertNull(ChatService.chartForTool("getDataCenterMetrics", "{\"series\":[]}"));
        assertNull(ChatService.chartForTool("getDataCenterTrend", "not-json"));
        assertNull(ChatService.chartForTool("getDataCenterTrend", "{\"series\":[]}"));
        assertNull(ChatService.chartForTool("getDataCenterBreakdown", "{\"rows\":[]}"));
        String output = JSON.toJSONString(Map.of("series", java.util.List.of()));
        assertNull(ChatService.chartForTool("getBusinessInsights", output));
    }
}