package com.aierp.erp.insight;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class BusinessBriefServiceTest {
    InsightFixture fx;

    @BeforeEach
    void setup() {
        fx = new InsightFixture();
        fx.seedMain();
    }

    static void amount(String expected, Object actual) {
        assertNotNull(actual, "actual should not be null");
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(String.valueOf(actual))),
                "expected=" + expected + " actual=" + actual);
    }

    @Test
    void briefMatchesDataCenterMetricsAndExposesComparisonsAndRisks() {
        String batch = fx.service.publishedBatch(null);
        JSONObject brief = JSON.parseObject(JSON.toJSONString(fx.briefService.brief(InsightFixture.DAY2, null, null)));
        assertEquals("2026-11-21", brief.getString("date"));
        assertEquals(batch, brief.getString("batchId"));
        assertEquals("payment-cohort-v1", brief.getString("metricVersion"));
        assertTrue(brief.getBooleanValue("hasData"));

        JSONObject core = brief.getJSONObject("metrics");
        amount("100.00", core.get("paidAmount"));
        amount("40.00", core.get("refundAmount"));
        amount("60.00", core.get("netSales"));
        amount("50.00", core.get("purchaseAmount"));
        assertEquals(2, core.getIntValue("paidOrders"));
        amount("50.00", core.get("avgOrderValue"));
        amount("0.4000", core.get("refundRate"));

        // 与数据中台 metrics 同源一致
        var raw = fx.service.metrics(InsightFixture.DAY2, InsightFixture.DAY2, "", batch);
        amount(String.valueOf(raw.get("netSales")), core.get("netSales"));
        amount(String.valueOf(raw.get("paidAmount")), core.get("paidAmount"));
        amount(String.valueOf(raw.get("refundAmount")), core.get("refundAmount"));

        JSONObject dod = brief.getJSONObject("dayOverDay");
        assertEquals("2026-11-20", dod.getString("previousDate"));
        JSONObject comparison = dod.getJSONObject("comparison");
        amount("150.00", comparison.getJSONObject("previous").get("netSales"));
        JSONObject netChange = null;
        for (int i = 0; i < comparison.getJSONArray("changes").size(); i++) {
            JSONObject change = comparison.getJSONArray("changes").getJSONObject(i);
            if ("netSales".equals(change.getString("metric"))) netChange = change;
        }
        assertNotNull(netChange);
        amount("-90.00", netChange.get("delta"));
        amount("-0.6000", netChange.get("changeRate"));

        JSONObject vs7 = brief.getJSONObject("vsPrev7Days");
        amount("210.00", vs7.get("current7NetSales"));
        amount("30.00", vs7.get("current7AvgNetSales"));
        amount("150.00", vs7.get("previous7NetSales"));
        amount("21.43", vs7.get("previous7AvgNetSales"));

        JSONArray topShops = brief.getJSONArray("topShops");
        assertEquals(2, topShops.size());
        assertEquals("1:2", topShops.getJSONObject(0).getString("shopCode"));
        amount("40.00", topShops.getJSONObject(0).get("netSales"));
        JSONArray movers = brief.getJSONArray("shopMovers");
        assertEquals(2, movers.size());
        assertEquals("1:1", movers.getJSONObject(0).getString("shopCode"));
        amount("-80.00", movers.getJSONObject(0).get("delta"));

        JSONArray anomalies = brief.getJSONArray("anomalies");
        assertEquals(2, brief.getIntValue("anomalyTotal"));
        boolean drop = false, rateHigh = false;
        for (int i = 0; i < anomalies.size(); i++) {
            String type = anomalies.getJSONObject(i).getString("type");
            drop |= "NET_SALES_DROP".equals(type);
            rateHigh |= "REFUND_RATE_HIGH".equals(type);
        }
        assertTrue(drop && rateHigh, anomalies.toJSONString());

        JSONObject stock = brief.getJSONObject("stockRisks");
        assertEquals(7, stock.getIntValue("periodDays"));
        JSONArray shortage = stock.getJSONArray("shortage");
        assertEquals(1, shortage.size());
        JSONObject skuA = shortage.getJSONObject(0);
        assertEquals("SKU-A", skuA.getString("skuCode"));
        amount("2.3", skuA.get("daysOfStock"));
        assertEquals("HIGH", skuA.get("riskLevel"));
        assertEquals(7, skuA.getIntValue("suggestedQty"));
        assertEquals("default", skuA.getString("ruleSource"));
        JSONArray overstock = stock.getJSONArray("overstock");
        assertEquals(1, overstock.size());
        assertEquals("SKU-B", overstock.getJSONObject(0).getString("skuCode"));
        assertEquals(0, overstock.getJSONObject(0).getIntValue("suggestedQty"));

        assertEquals(batch, brief.getJSONObject("dataQuality").getString("snapshotBatchId"));
        assertEquals(0, brief.getJSONObject("dataQuality").getIntValue("excludedRows"));
        assertTrue(brief.getJSONArray("notes").toJSONString().contains("不包含利润"));
    }

    @Test
    void briefHandlesEmptyFutureAndShopScopedDates() {
        JSONObject empty = JSON.parseObject(JSON.toJSONString(fx.briefService.brief(InsightFixture.DAY1.minusDays(30), null, null)));
        assertFalse(empty.getBooleanValue("hasData"));
        assertTrue(empty.getString("message").contains("没有有效支付数据"));
        assertTrue(empty.getJSONArray("anomalies").isEmpty());
        assertTrue(empty.getJSONObject("stockRisks").getJSONArray("shortage").isEmpty());

        assertThrows(IllegalArgumentException.class, () -> fx.briefService.brief(InsightFixture.DAY3.plusDays(1), null, null));
        assertThrows(IllegalArgumentException.class, () -> fx.briefService.brief(InsightFixture.DAY3.plusDays(40), null, null));

        JSONObject scoped = JSON.parseObject(JSON.toJSONString(fx.briefService.brief(InsightFixture.DAY2, "1:1", null)));
        amount("20.00", scoped.getJSONObject("metrics").get("netSales"));
        assertEquals(1, scoped.getJSONArray("topShops").size());
        assertEquals("1:1", scoped.getJSONArray("topShops").getJSONObject(0).getString("shopCode"));
    }

    @Test
    void forecastComputesDaysOfStockAndSuggestedQuantity() {
        JSONObject result = JSON.parseObject(JSON.toJSONString(fx.forecast.forecast(null, null, null, InsightFixture.DAY2)));
        assertEquals(7, result.getIntValue("windowDays"));
        assertEquals("2026-11-15", result.getString("from"));
        assertEquals("2026-11-21", result.getString("to"));
        JSONArray rows = result.getJSONArray("rows");
        assertEquals(3, rows.size());

        JSONObject skuA = rows.getJSONObject(0);
        assertEquals("SKU-A", skuA.getString("skuCode"));
        assertEquals(1, skuA.getIntValue("availableStock"));
        assertEquals(3, skuA.getIntValue("soldQty"));
        amount("0.43", skuA.get("avgDailySales"));
        amount("2.3", skuA.get("daysOfStock"));
        assertEquals("HIGH", skuA.getString("riskLevel"));
        assertEquals(7, skuA.getIntValue("suggestedQty"));
        assertEquals(0, skuA.getIntValue("inTransit"));

        JSONObject skuC = rows.getJSONObject(1);
        assertEquals("SKU-C", skuC.getString("skuCode"));
        amount("15.6", skuC.get("daysOfStock"));
        assertEquals("OK", skuC.getString("riskLevel"));
        assertEquals(2, skuC.getIntValue("suggestedQty"));

        JSONObject skuB = rows.getJSONObject(2);
        assertEquals("SKU-B", skuB.getString("skuCode"));
        amount("3500.2", skuB.get("daysOfStock"));
        assertEquals("OVERSTOCK", skuB.getString("riskLevel"));
        assertEquals(0, skuB.getIntValue("suggestedQty"));

        JSONObject summary = result.getJSONObject("summary");
        assertEquals(3, summary.getIntValue("skus"));
        assertEquals(1, summary.getIntValue("high"));
        assertEquals(0, summary.getIntValue("warn"));
        assertEquals(1, summary.getIntValue("overstock"));
        assertEquals(1, summary.getIntValue("ok"));
        assertEquals(2, summary.getIntValue("suggestedSkus"));
        assertEquals(9, summary.getIntValue("totalSuggestedQty"));
        assertEquals(14, summary.getIntValue("unitsSold"));
        assertTrue(result.getJSONArray("notes").toJSONString().contains("inTransit"));
    }

    @Test
    void forecastHonorsReorderRulesWindowAndShopFilter() {
        // 没有 ef_reorder 表时使用默认参数（上一测试已验证）；这里补上规则表验证优先级与箱规/起订量
        fx.jdbc.execute("CREATE TABLE ef_reorder (inventory_id BIGINT PRIMARY KEY, reorder_point BIGINT NOT NULL, target_quantity BIGINT NOT NULL, "
                + "min_order BIGINT NOT NULL, pack_size BIGINT NOT NULL, lead_days INT NOT NULL, daily_demand DECIMAL(18,4) NOT NULL, "
                + "supplier_id BIGINT NOT NULL, unit_cost DECIMAL(18,6) NOT NULL, enabled INT NOT NULL, version BIGINT NOT NULL)");
        // o_goods_inventory 是数据源表：seedMain 里的 stock() 已写入 id=1 SKU-A、id=2 SKU-B、id=3 SKU-C
        fx.jdbc.update("INSERT INTO ef_reorder VALUES(1,0,0,12,12,10,0,1,0,1,0)"); // SKU-A：交期 10 天，箱规 12，最小起订 12
        fx.jdbc.update("INSERT INTO ef_reorder VALUES(3,0,0,5,5,0,0,1,0,1,0)");   // SKU-C：交期 0，箱规 5，最小起订 5
        fx.jdbc.update("INSERT INTO ef_reorder VALUES(2,0,0,1,1,1,0,1,0,0,0)");   // SKU-B：规则停用，走默认参数

        JSONObject result = JSON.parseObject(JSON.toJSONString(fx.forecast.forecast(null, null, null, InsightFixture.DAY2)));
        JSONArray rows = result.getJSONArray("rows");
        JSONObject skuA = rows.getJSONObject(0);
        assertEquals("ef_reorder", skuA.getString("ruleSource"));
        assertEquals(10, skuA.getIntValue("leadDays"));
        assertEquals(12, skuA.getIntValue("packSize"));
        assertEquals(12, skuA.getIntValue("minOrder"));
        // ceil((3/7) × (10+7+3)) = 9；raw = 9 − 1 = 8 → 按箱规 12 向上取整且不小于起订量 12
        assertEquals(12, skuA.getIntValue("suggestedQty"));

        JSONObject skuC = rows.getJSONObject(1);
        assertEquals("ef_reorder", skuC.getString("ruleSource"));
        assertEquals(0, skuC.getIntValue("suggestedQty"));

        JSONObject skuB = rows.getJSONObject(2);
        assertEquals("default", skuB.getString("ruleSource"));
        assertEquals(7, skuB.getIntValue("leadDays"));
        assertEquals("OVERSTOCK", skuB.getString("riskLevel"));

        // 自定义窗口与店铺过滤：仅 1 天窗口，只看 1:2 店铺 → 仅 SKU-C（当日 4 件）
        fx.stock(4, 2, "SKU-NO-SALES", 5);
        JSONObject oneDay = JSON.parseObject(JSON.toJSONString(fx.forecast.forecast(1, "1:2", null, InsightFixture.DAY2)));
        assertEquals(1, oneDay.getIntValue("windowDays"));
        assertEquals("2026-11-21", oneDay.getString("from"));
        assertEquals(1, oneDay.getJSONArray("rows").size());
        JSONObject only = oneDay.getJSONArray("rows").getJSONObject(0);
        assertEquals("SKU-C", only.getString("skuCode"));
        assertEquals(4, only.getIntValue("soldQty"));
        // 1 天窗口：日均 4，目标 ceil(4 × 10) = 40，库存 20 → 建议 20
        assertEquals(20, only.getIntValue("suggestedQty"));

        JSONObject all = JSON.parseObject(JSON.toJSONString(fx.forecast.forecast(null, null, null, InsightFixture.DAY2)));
        for (int i = 0; i < all.getJSONArray("rows").size(); i++) {
            assertNotEquals("SKU-NO-SALES", all.getJSONArray("rows").getJSONObject(i).getString("skuCode"));
        }
    }
}