package com.aierp.erp.datacenter;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DataCenterAnalyticsTest {
    JdbcTemplate jdbc;
    DataCenterService service;
    DataCenterAnalyticsService analytics;
    static final LocalDate DAY = LocalDate.of(2026, 11, 21);
    static final long TIME = DAY.atStartOfDay(DataCenterService.ZONE).toEpochSecond();

    @BeforeEach
    void setup() {
        String url = System.getenv("DATA_CENTER_TEST_JDBC_URL");
        if (url != null && !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/datacenter_test[a-zA-Z0-9_]*.*"))
            throw new IllegalStateException("测试仅允许独立 datacenter_test 数据库");
        var ds = new DriverManagerDataSource(url == null
                ? "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" : url, "root",
                url == null ? "" : System.getenv().getOrDefault("DATA_CENTER_TEST_JDBC_PASSWORD", ""));
        jdbc = new JdbcTemplate(ds);
        if (url != null) {
            for (var source : DataSources.ALL) jdbc.execute("DROP TABLE IF EXISTS " + source.table());
            for (String table : List.of("dc_issue", "dc_fact", "dc_job", "dc_mapping_history", "dc_mapping", "dc_state"))
                jdbc.execute("DROP TABLE IF EXISTS " + table);
        }
        service = new DataCenterService(jdbc, new DataSourceTransactionManager(ds));
        service.initialize();
        analytics = new DataCenterAnalyticsService(jdbc, service);
        for (var source : DataSources.ALL) {
            var cols = Arrays.stream(source.columns().split(",")).map(c -> c.equals("id") ? "id BIGINT PRIMARY KEY" : c + " VARCHAR(200)").toList();
            jdbc.execute("CREATE TABLE " + source.table() + "(" + String.join(",", cols) + ")");
        }
    }

    void order(long id, long shop, String key, long cents, long time) {
        jdbc.update("INSERT INTO oms_shop_order(id,merchant_id,shop_id,shop_type,order_id,pay_time,order_status,payment_amount) VALUES(?,1,?,1,?,?,3,?)",
                id, shop, key, time, cents);
    }

    void refund(long id, long shop, String after, String key, long cents, int status) {
        jdbc.update("INSERT INTO oms_shop_refund(id,merchant_id,shop_id,shop_type,after_id,order_id,refund_status,refund_amount) VALUES(?,1,?,1,?,?,?,?)",
                id, shop, after, key, status, cents);
    }

    void item(long id, long shop, String orderKey, String sku, long qty) {
        jdbc.update("INSERT INTO oms_shop_order_item(id,merchant_id,shop_id,shop_type,order_id,sku_code,quantity) VALUES(?,1,?,1,?,?,?)",
                id, shop, orderKey, sku, qty);
    }

    void stock(long id, long shop, String sku, long available) {
        jdbc.update("INSERT INTO o_goods_inventory(id,merchant_id,shop_id,goods_id,goods_num,sku_id,sku_code,warehouse_id,quantity,locked_quantity,available_quantity,is_delete) "
                + "VALUES(?,1,?,9,'G-9',10,?,1,?,0,?,0)", id, shop, sku, available, available);
    }

    void purchase(long id, long shop, String number, long time, String amount) {
        jdbc.update("INSERT INTO erp_purchase_order(id,merchant_id,shop_id,order_num,order_time,order_amount,status) VALUES(?,1,?,?,?,?,1)",
                id, shop, number, time, amount);
    }

    String seed() {
        // 11-20: 店铺1 支付100，退款20，净销售80
        order(1, 1, "A", 10000, TIME - 86400);
        refund(1, 1, "R1", "A", 2000, 3);
        item(1, 1, "A", "SKU-HIGH", 1);
        // 11-21: 店铺1 支付80（净80）；店铺2 支付50、退款40（净10）
        order(2, 1, "B", 8000, TIME + 3600);
        item(2, 1, "B", "SKU-LOW", 10);
        order(3, 2, "C", 5000, TIME + 7200);
        refund(2, 2, "R2", "C", 4000, 3);
        // 11-22: 店铺1 支付50、退款40（净10），净销售额较前一日 90 明显下降
        order(4, 1, "D", 5000, TIME + 86400);
        refund(3, 1, "R3", "D", 4000, 3);
        purchase(1, 1, "P1", TIME + 3600, "123.45");
        stock(1, 1, "SKU-LOW", 2);
        stock(2, 1, "SKU-HIGH", 1000);
        var job = service.synchronize(1);
        assertEquals("SUCCESS", job.get("status"), job.toString());
        return job.get("id").toString();
    }

    static void amount(String expected, Object actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(String.valueOf(actual))),
                "expected=" + expected + " actual=" + actual);
    }

    @Test
    void trendAndComparisonFollowPaymentCohortSemantics() {
        String batch = seed();
        var result = analytics.trend(DAY, DAY, "day", null, batch);
        JSONObject summary = (JSONObject) JSON.toJSON(result.get("summary"));
        amount("130.00", summary.get("paidAmount"));
        amount("40.00", summary.get("refundAmount"));
        amount("90.00", summary.get("netSales"));
        assertEquals(2, ((Number) summary.get("paidOrders")).intValue());
        amount("123.45", summary.get("purchaseAmount"));
        assertNotNull(summary.get("refundRate"));

        JSONObject comparison = (JSONObject) JSON.toJSON(result.get("comparison"));
        assertEquals("2026-11-20", comparison.getString("previousFrom"));
        assertEquals("2026-11-20", comparison.getString("previousTo"));
        amount("80.00", ((JSONObject) comparison.get("previous")).get("netSales"));
        JSONArray changes = comparison.getJSONArray("changes");
        JSONObject netChange = null;
        for (int i = 0; i < changes.size(); i++) {
            if ("netSales".equals(changes.getJSONObject(i).getString("metric"))) netChange = changes.getJSONObject(i);
        }
        assertNotNull(netChange);
        amount("10.00", netChange.get("delta"));
        amount("0.1250", netChange.get("changeRate"));

        JSONArray series = (JSONArray) JSON.toJSON(result.get("series"));
        assertEquals(1, series.size());
        assertEquals("2026-11-21", series.getJSONObject(0).getString("bucket"));

        // 店铺过滤：店铺 1:1 在 11-21 只有 80 元支付、无退款
        var shopResult = analytics.trend(DAY, DAY, "day", "1:1", batch);
        amount("80.00", ((JSONObject) JSON.toJSON(shopResult.get("summary"))).get("netSales"));

        // 周/月粒度聚合结果与日粒度合计一致
        var week = analytics.trend(DAY.minusDays(1), DAY.plusDays(1), "week", null, batch);
        var month = analytics.trend(DAY.minusDays(1), DAY.plusDays(1), "month", null, batch);
        amount("280.00", ((JSONObject) JSON.toJSON(week.get("summary"))).get("paidAmount"));
        JSONArray monthSeries = (JSONArray) JSON.toJSON(month.get("series"));
        assertEquals(1, monthSeries.size());
        assertEquals("2026-11", monthSeries.getJSONObject(0).getString("bucket"));
        assertEquals("2026-11-20", monthSeries.getJSONObject(0).getString("from"));
        assertEquals("2026-11-22", monthSeries.getJSONObject(0).getString("to"));

        assertThrows(IllegalArgumentException.class, () -> analytics.trend(DAY, DAY, "hour", null, batch));
        assertThrows(IllegalArgumentException.class, () -> analytics.trend(DAY, DAY.minusDays(1), "day", null, batch));
    }

    @Test
    void breakdownRanksShopsBySelectedMetricAndResolvesNames() {
        String batch = seed();
        service.saveMapping(new DataCenterService.Mapping("shop", "1:1", "1:1", "一号店"), 1);
        var byNet = analytics.breakdown(DAY.minusDays(1), DAY, "shop", "netSales", 10, null, batch);
        JSONArray rows = (JSONArray) JSON.toJSON(byNet.get("rows"));
        assertEquals(2, rows.size());
        assertEquals("1:1", rows.getJSONObject(0).getString("shopCode"));
        assertEquals("一号店", rows.getJSONObject(0).getString("shopName"));
        amount("160.00", rows.getJSONObject(0).get("netSales"));
        assertEquals("1:2", rows.getJSONObject(1).getString("shopCode"));
        amount("10.00", rows.getJSONObject(1).get("netSales"));
        assertEquals(1, rows.getJSONObject(0).getIntValue("rank"));
        assertEquals(2, rows.getJSONObject(1).getIntValue("rank"));

        var byRefund = analytics.breakdown(DAY.minusDays(1), DAY, "shop", "refundAmount", 1, null, batch);
        JSONArray refundRows = (JSONArray) JSON.toJSON(byRefund.get("rows"));
        assertEquals(1, refundRows.size());
        assertEquals("1:2", refundRows.getJSONObject(0).getString("shopCode"));
        amount("40.00", refundRows.getJSONObject(0).get("refundAmount"));

        var filtered = analytics.breakdown(DAY.minusDays(1), DAY, "shop", "netSales", 10, "1:1", batch);
        assertEquals(1, ((JSONArray) JSON.toJSON(filtered.get("rows"))).size());
        assertThrows(IllegalArgumentException.class, () -> analytics.breakdown(DAY, DAY, "sku", "netSales", 10, null, batch));
        assertThrows(IllegalArgumentException.class, () -> analytics.breakdown(DAY, DAY, "shop", "profit", 10, null, batch));
    }

    @Test
    void insightsDetectAnomaliesAndStockRisks() {
        String batch = seed();
        var result = analytics.insights(DAY.minusDays(1), DAY.plusDays(1), null, batch);
        JSONObject json = (JSONObject) JSON.toJSON(result);
        amount("180.00", ((JSONObject) json.get("summary")).get("netSales"));
        assertTrue(json.getIntValue("anomalyTotal") >= 2);
        JSONArray anomalies = json.getJSONArray("anomalies");
        boolean rateHigh = false, salesDrop = false;
        for (int i = 0; i < anomalies.size(); i++) {
            String type = anomalies.getJSONObject(i).getString("type");
            if ("REFUND_RATE_HIGH".equals(type)) rateHigh = true;
            if ("NET_SALES_DROP".equals(type)) salesDrop = true;
        }
        assertTrue(rateHigh, "应识别退款率偏高异常");
        assertTrue(salesDrop, "应识别净销售额环比下降异常");

        JSONObject stock = json.getJSONObject("stockRisks");
        JSONArray shortage = stock.getJSONArray("shortage");
        assertEquals(shortage.size(), stock.getIntValue("shortageCount"));
        JSONArray overstock = stock.getJSONArray("overstock");
        assertEquals("SKU-LOW", shortage.getJSONObject(0).getString("skuCode"));
        assertEquals("HIGH", shortage.getJSONObject(0).getString("severity"));
        amount("0.6", shortage.getJSONObject(0).get("daysOfStock"));
        assertEquals("SKU-HIGH", overstock.getJSONObject(0).getString("skuCode"));

        JSONArray recommendations = json.getJSONArray("recommendations");
        assertTrue(recommendations.size() >= 2);
        String joined = recommendations.toJSONString();
        assertTrue(joined.contains("SKU-LOW"));
        assertTrue(joined.contains("SKU-HIGH"));
        assertTrue(joined.contains("退款"));
        assertEquals("rule-based", json.getString("adviceMode"));
        assertThrows(IllegalArgumentException.class, () -> analytics.insights(DAY, DAY.minusDays(1), null, batch));
    }

    @Test
    void toolsReuseDataCenterPermissionAndReturnJson() {
        String batch = seed();
        var tools = new DataCenterTools(service, analytics, true);
        JSONObject trend = JSON.parseObject(tools.getDataCenterTrend(DAY.toString(), DAY.toString(), "day", "", batch));
        amount("90.00", ((JSONObject) JSON.toJSON(trend.get("summary"))).get("netSales"));
        JSONObject breakdown = JSON.parseObject(tools.getDataCenterBreakdown(DAY.minusDays(1).toString(), DAY.toString(), "shop", "netSales", 5, "", batch));
        assertEquals("1:1", breakdown.getJSONArray("rows").getJSONObject(0).getString("shopCode"));
        JSONObject insights = JSON.parseObject(tools.getBusinessInsights(DAY.minusDays(1).toString(), DAY.plusDays(1).toString(), "", batch));
        assertTrue(insights.getJSONArray("recommendations").size() > 0);
        assertTrue(tools.getDataCenterTrend(DAY.toString(), null, "day", "", batch).contains("不可用"));
        assertTrue(tools.getDataCenterBreakdown(DAY.toString(), DAY.toString(), "sku", "netSales", 5, "", batch).contains("不可用"));

        var denied = new DataCenterTools(service, analytics, false);
        assertTrue(denied.getDataCenterTrend(DAY.toString(), DAY.toString(), "day", "", batch).contains("没有"));
        assertTrue(denied.getDataCenterBreakdown(DAY.toString(), DAY.toString(), "shop", "netSales", 5, "", batch).contains("没有"));
        assertTrue(denied.getBusinessInsights(DAY.toString(), DAY.toString(), "", batch).contains("没有"));
    }
}