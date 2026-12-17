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
    void breakdownChartUsesSelectedMetricAndUnitForAllSixSortFields() {
        String rows = """
                {"from":"2026-12-11","to":"2026-12-17","batchId":"b1","sortBy":"%SORT%",
                 "rows":[
                   {"shopCode":"1:1","shopName":"一号店","paidOrders":2,"paidAmount":300.00,"refundAmount":50.00,"netSales":250.00,"refundRate":0.1667,"avgOrderValue":150.00},
                   {"shopCode":"1:2","shopName":"","paidOrders":1,"paidAmount":100.00,"refundAmount":0.00,"netSales":100.00,"refundRate":0.0000,"avgOrderValue":100.00}]}
                """;
        var expected = new java.util.LinkedHashMap<String, Object[]>();
        expected.put("netSales", new Object[]{"净销售额", "元", new double[]{250.00, 100.00}});
        expected.put("paidAmount", new Object[]{"支付金额", "元", new double[]{300.00, 100.00}});
        expected.put("refundAmount", new Object[]{"成功退款", "元", new double[]{50.00, 0.00}});
        expected.put("paidOrders", new Object[]{"支付订单数", "单", new double[]{2, 1}});
        expected.put("refundRate", new Object[]{"退款率", "%", new double[]{16.67, 0.00}});
        expected.put("avgOrderValue", new Object[]{"客单价", "元/单", new double[]{150.00, 100.00}});
        for (var entry : expected.entrySet()) {
            String output = rows.replace("%SORT%", entry.getKey());
            Map<String, Object> chart = ChatService.chartForTool("getDataCenterBreakdown", output);
            assertNotNull(chart, entry.getKey());
            assertEquals("店铺排行 · " + entry.getValue()[0], chart.get("title"), entry.getKey());
            assertEquals(entry.getValue()[1], chart.get("unit"), entry.getKey());
            var x = (java.util.List<?>) chart.get("xAxis");
            assertEquals(2, x.size(), entry.getKey());
            assertEquals("一号店", x.get(0), entry.getKey());
            assertEquals("1:2", x.get(1), entry.getKey());
            var series = (java.util.List<?>) chart.get("series");
            var first = (Map<?, ?>) series.get(0);
            assertEquals(entry.getValue()[0], first.get("name"), entry.getKey());
            var data = (java.util.List<?>) first.get("data");
            double[] values = (double[]) entry.getValue()[2];
            assertEquals(values[0], ((Number) data.get(0)).doubleValue(), 0.001, entry.getKey());
            assertEquals(values[1], ((Number) data.get(1)).doubleValue(), 0.001, entry.getKey());
        }
    }

    @Test
    void breakdownChartFallsBackToNetSalesForUnknownSortField() {
        String output = """
                {"from":"2026-12-11","to":"2026-12-17","batchId":"b1","sortBy":"unknown",
                 "rows":[{"shopCode":"1:1","shopName":"一号店","netSales":250.00}]}
                """;
        Map<String, Object> chart = ChatService.chartForTool("getDataCenterBreakdown", output);
        assertNotNull(chart);
        assertEquals("店铺排行 · 净销售额", chart.get("title"));
        assertEquals("元", chart.get("unit"));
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