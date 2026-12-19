package com.aierp.erp.insight;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AttributionServiceTest {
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
    void netSalesDeltaClosesExactlyAndDecomposesByShop() {
        JSONObject result = JSON.parseObject(JSON.toJSONString(fx.attribution.attribute(InsightFixture.DAY2, InsightFixture.DAY2, "NET_SALES_DROP", null, null)));
        JSONObject current = result.getJSONObject("current");
        JSONObject previous = result.getJSONObject("previous");
        amount("100.00", current.get("paidAmount"));
        amount("40.00", current.get("refundAmount"));
        amount("60.00", current.get("netSales"));
        amount("150.00", previous.get("netSales"));
        assertEquals(2, current.getIntValue("paidOrders"));
        amount("50.00", current.get("avgOrderValue"));
        amount("0.4000", current.get("refundRate"));

        JSONObject delta = result.getJSONObject("delta");
        BigDecimal net = delta.getBigDecimal("netSales");
        BigDecimal paid = delta.getBigDecimal("paidAmount");
        BigDecimal refund = delta.getBigDecimal("refundAmount");
        amount("-90.00", net);
        amount("-50.00", paid);
        amount("40.00", refund);
        assertEquals(0, net.compareTo(paid.subtract(refund)), "Δ净销售额 = Δ支付金额 − Δ成功退款 必须严格闭合");
        amount("-0.6000", delta.get("netSalesChangeRate"));

        JSONArray shops = result.getJSONArray("byShop");
        assertEquals(2, shops.size());
        JSONObject first = shops.getJSONObject(0);
        assertEquals("1:1", first.getString("key"));
        amount("-80.00", first.get("delta"));
        amount("0.8889", first.get("contributionPct"));
        assertEquals("same", first.getString("direction"));
        JSONObject second = shops.getJSONObject(1);
        assertEquals("1:2", second.getString("key"));
        amount("-10.00", second.get("delta"));
        amount("0.1111", second.get("contributionPct"));

        assertFalse(result.getBooleanValue("noSignificantDriver"));
        String conclusion = result.getString("conclusion");
        assertTrue(conclusion.contains("减少 90.00 元"), conclusion);
        assertTrue(conclusion.contains("主要店铺变化"), conclusion);
    }

    @Test
    void skuAttributionAllocatesByWeightAndCloses() {
        JSONObject result = JSON.parseObject(JSON.toJSONString(fx.attribution.attribute(InsightFixture.DAY2, InsightFixture.DAY2, "NET_SALES_CHANGE", null, null)));
        assertEquals("weighted", result.getString("allocation"));
        JSONArray skus = result.getJSONArray("bySku");
        assertEquals(3, skus.size());

        BigDecimal sumDelta = BigDecimal.ZERO;
        JSONObject skuA = skus.getJSONObject(0);
        assertEquals("SKU-A", skuA.getString("key"));
        // DAY2 订单 C 支付 60 元按 30:30 分摊 → SKU-A 30、SKU-B 30；退款 40 元同样 20:20 分摊
        amount("10.00", skuA.get("current"));
        amount("60.00", skuA.get("previous"));
        amount("-50.00", skuA.get("delta"));
        assertEquals(1, skuA.getIntValue("soldQty"));
        assertEquals(2, skuA.getIntValue("previousSoldQty"));

        JSONObject skuB = skus.getJSONObject(1);
        assertEquals("SKU-B", skuB.getString("key"));
        amount("10.00", skuB.get("current"));
        amount("-30.00", skuB.get("delta"));

        JSONObject skuC = skus.getJSONObject(2);
        assertEquals("SKU-C", skuC.getString("key"));
        amount("40.00", skuC.get("current"));
        amount("50.00", skuC.get("previous"));
        amount("-10.00", skuC.get("delta"));

        for (int i = 0; i < skus.size(); i++) sumDelta = sumDelta.add(skus.getJSONObject(i).getBigDecimal("delta"));
        amount("-90.00", sumDelta);
        JSONArray caveats = result.getJSONArray("caveats");
        assertTrue(caveats.toJSONString().contains("仅用于归因排序"));
    }

    @Test
    void refundRateDecomposesIntoVolumeAndDenominatorEffects() {
        JSONObject result = JSON.parseObject(JSON.toJSONString(fx.attribution.attribute(InsightFixture.DAY2, InsightFixture.DAY2, "REFUND_RATE_HIGH", null, null)));
        JSONObject refund = result.getJSONObject("refundStructure");
        amount("40.00", refund.get("currentRefundAmount"));
        amount("0.00", refund.get("previousRefundAmount"));
        amount("40.00", refund.get("refundDelta"));
        assertEquals(1, refund.getIntValue("refundCountDelta"));
        amount("0.4000", refund.get("currentRefundRate"));
        amount("0.0000", refund.get("previousRefundRate"));
        amount("0.4000", refund.get("refundRateDelta"));
        BigDecimal volume = refund.getBigDecimal("volumeEffect");
        BigDecimal denominator = refund.getBigDecimal("denominatorEffect");
        amount("0.266667", volume);
        amount("0.133333", denominator);
        BigDecimal diff = refund.getBigDecimal("refundRateDelta").subtract(volume.add(denominator)).abs();
        assertTrue(diff.compareTo(new BigDecimal("0.000002")) <= 0, "量效应 + 分母效应应等于退款率变化，差=" + diff);
        JSONArray topRefundShops = refund.getJSONArray("topRefundShops");
        assertEquals(1, topRefundShops.size());
        assertEquals("1:1", topRefundShops.getJSONObject(0).getString("shopCode"));
        amount("1.0000", topRefundShops.getJSONObject(0).get("contributionToRefundDeltaPct"));

        String conclusion = result.getString("conclusion");
        assertTrue(conclusion.contains("退款率"), conclusion);
        assertTrue(conclusion.contains("量效应"), conclusion);
        assertTrue(conclusion.contains("分母效应"), conclusion);
    }

    @Test
    void shopFilterAndEmptyPeriodAndInvalidType() {
        JSONObject filtered = JSON.parseObject(JSON.toJSONString(fx.attribution.attribute(InsightFixture.DAY2, InsightFixture.DAY2, null, "1:2", null)));
        assertEquals("NET_SALES_CHANGE", filtered.getString("type"));
        amount("-10.00", filtered.getJSONObject("delta").get("netSales"));
        amount("1.0000", filtered.getJSONArray("byShop").getJSONObject(0).get("contributionPct"));
        amount("40.00", filtered.getJSONArray("bySku").getJSONObject(0).get("current"));

        JSONObject empty = JSON.parseObject(JSON.toJSONString(fx.attribution.attribute(InsightFixture.DAY1.minusDays(30), InsightFixture.DAY1.minusDays(30), null, null, null)));
        assertTrue(empty.getBooleanValue("noSignificantDriver"));
        assertTrue(empty.getString("conclusion").contains("无有效支付数据"));
        assertTrue(empty.getJSONArray("drivers").isEmpty());

        // 区间归因：基期为 0，仍须闭合
        JSONObject range = JSON.parseObject(JSON.toJSONString(fx.attribution.attribute(InsightFixture.DAY1, InsightFixture.DAY2, "NET_SALES_CHANGE", null, null)));
        amount("210.00", range.getJSONObject("current").get("netSales"));
        amount("210.00", range.getJSONObject("delta").get("netSales"));
        assertNull(range.getJSONObject("delta").get("netSalesChangeRate"));

        assertThrows(IllegalArgumentException.class, () -> fx.attribution.attribute(InsightFixture.DAY2, InsightFixture.DAY2, "PROFIT_DROP", null, null));
        assertThrows(IllegalArgumentException.class, () -> fx.attribution.attribute(InsightFixture.DAY2, InsightFixture.DAY1, null, null, null));
    }

    @Test
    void allocationHelpersAreExactAndWeightParsingIsSafe() {
        long[] equal = AttributionService.allocate(1000, List.of(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE));
        assertEquals(1000, equal[0] + equal[1] + equal[2]);
        assertEquals(334, equal[0]);
        assertEquals(333, equal[1]);
        assertEquals(333, equal[2]);

        long[] weighted = AttributionService.allocate(10000, List.of(new BigDecimal("60"), new BigDecimal("40")));
        assertArrayEquals(new long[]{6000, 4000}, weighted);

        long[] zero = AttributionService.allocate(0, List.of(BigDecimal.ONE, BigDecimal.TEN));
        assertArrayEquals(new long[]{0, 0}, zero);

        amount("60", AttributionService.weight("{\"sale_price\":30.00}", 2));
        amount("3", AttributionService.weight("not-json", 3));
        amount("2", AttributionService.weight("{\"sale_price\":0}", 2));
    }
}