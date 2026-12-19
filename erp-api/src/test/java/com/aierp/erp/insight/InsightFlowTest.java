package com.aierp.erp.insight;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.annotation.Tool;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class InsightFlowTest {
    InsightFixture fx;
    RecordingPublisher publisher;
    InsightAlertService alertService;
    BriefNarrativeService narrativeService;
    InsightBriefService briefs;

    static class RecordingPublisher implements AlertPublisher {
        final List<Map<String, Object>> events = new ArrayList<>();

        @Override
        public void publish(String type, String level, String title, String content, String link, boolean needNotify) {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("type", type);
            event.put("level", level);
            event.put("title", title);
            event.put("content", content);
            event.put("link", link);
            event.put("needNotify", needNotify);
            events.add(event);
        }

        long count(String type) {
            return events.stream().filter(e -> type.equals(e.get("type"))).count();
        }
    }

    @BeforeEach
    void setup() {
        fx = new InsightFixture(); // 固定时钟：2026-11-22 09:30（Asia/Shanghai），昨日 = 2026-11-21
        fx.seedMain();
        publisher = new RecordingPublisher();
        alertService = new InsightAlertService(fx.store, publisher, fx.settings, fx.clock);
        narrativeService = new BriefNarrativeService((system, user, timeout) -> {
            throw new IllegalStateException("未配置默认AI模型");
        }, fx.settings);
        briefs = new InsightBriefService(fx.briefService, fx.attribution, narrativeService, fx.store, alertService,
                fx.decisions, fx.service, fx.clock);
    }

    static void amount(String expected, Object actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(String.valueOf(actual))),
                "expected=" + expected + " actual=" + actual);
    }

    List<Map<String, Object>> rows(Object listResult) {
        return (List<Map<String, Object>>) ((Map<?, ?>) listResult).get("rows");
    }

    long decisionId(String sourceType) {
        for (Map<String, Object> row : rows(fx.decisions.list(null, null, 1, 50))) {
            if (sourceType.equals(row.get("sourceType"))) return ((Number) row.get("id")).longValue();
        }
        throw new AssertionError("未找到建议类型：" + sourceType);
    }

    @Test
    void generatePersistsBriefDecisionsAndAlertsIdempotently() {
        assertNull(briefs.get(InsightFixture.DAY1, null, null));
        Map<String, Object> first = briefs.generate(null, null, null);
        assertEquals(Boolean.TRUE, first.get("generated"));
        assertEquals("2026-11-21", first.get("briefDate"));
        assertEquals("FALLBACK", first.get("status"));
        assertEquals("rule-template", first.get("adviceMode"));
        assertEquals("未配置默认AI模型", first.get("fallbackReason"));
        assertTrue(String.valueOf(first.get("narrative")).contains("【经营概览】"));
        assertTrue(String.valueOf(first.get("narrative")).contains("净销售额 60.00 元"));

        JSONObject data = (JSONObject) first.get("data");
        assertTrue(data.getBooleanValue("hasData"));
        assertEquals(2, data.getJSONArray("attributions").size());
        assertEquals(4, data.getJSONArray("suggestions").size());
        Map<?, ?> decisionResult = (Map<?, ?>) first.get("decisionResult");
        assertEquals(4, ((Number) decisionResult.get("created")).intValue());
        assertEquals(0, ((Number) decisionResult.get("skipped")).intValue());
        assertEquals(4, ((Number) first.get("alertsPublished")).intValue());

        // 通知：1 条简报 + 2 条销售异常 + 1 条库存预警
        assertEquals(4, publisher.events.size());
        assertEquals(1, publisher.count("business_brief"));
        assertEquals(2, publisher.count("sales_anomaly"));
        assertEquals(1, publisher.count("stock_forecast_alert"));
        Map<String, Object> briefEvent = publisher.events.stream().filter(e -> "business_brief".equals(e.get("type"))).findFirst().orElseThrow();
        assertEquals("low", briefEvent.get("level"));
        assertEquals(Boolean.FALSE, briefEvent.get("needNotify"));
        assertTrue(String.valueOf(briefEvent.get("link")).startsWith("/insight/brief?date=2026-11-21"));
        Map<String, Object> stockEvent = publisher.events.stream().filter(e -> "stock_forecast_alert".equals(e.get("type"))).findFirst().orElseThrow();
        assertEquals("high", stockEvent.get("level"));
        assertEquals(Boolean.TRUE, stockEvent.get("needNotify"));
        assertTrue(String.valueOf(stockEvent.get("title")).contains("SKU-A"));
        assertTrue(String.valueOf(stockEvent.get("content")).contains("建议补货 7 件"));
        assertEquals(4, fx.store.alertKeys().size());
        assertTrue(fx.store.alertKeys().stream().anyMatch(k -> k.startsWith("anomaly:REFUND_RATE_HIGH:2026-11-21:")));
        assertTrue(fx.store.alertKeys().stream().anyMatch(k -> k.startsWith("stock:SKU-A:2026-11-21:")));

        // 决策建议 4 条（2 条异常 + 缺货 + 积压），基线含批次与指标
        Map<String, Object> open = fx.decisions.list("OPEN", null, 1, 20);
        assertEquals(4L, ((Number) open.get("total")).longValue());
        Map<String, Object> skuDecision = rows(fx.decisions.list(null, "STOCK_SHORTAGE", 1, 20)).get(0);
        assertEquals("SKU-A", skuDecision.get("targetKey"));
        assertEquals("SKU", skuDecision.get("targetType"));
        JSONObject baseline = (JSONObject) skuDecision.get("baseline");
        assertNotNull(baseline.getString("batchId"));
        assertEquals("2026-11-21", baseline.getString("date"));
        assertEquals(7, baseline.getIntValue("suggestedQty"));
        amount("2.3", baseline.get("daysOfStock"));
        assertEquals(16, String.valueOf(skuDecision.get("suggestionKey")).length());

        // 幂等：重复生成直接返回已有记录，不再落库、不再建建议、不再推送
        Map<String, Object> second = briefs.generate(null, null, null);
        assertEquals(Boolean.FALSE, second.get("generated"));
        assertEquals(first.get("id"), second.get("id"));
        assertEquals(4, publisher.events.size());
        assertEquals(4L, ((Number) fx.decisions.list(null, null, 1, 20).get("total")).longValue());

        // 查询接口视图
        JSONObject got = JSON.parseObject(JSON.toJSONString(briefs.get(InsightFixture.DAY2, null, null)));
        assertEquals("2026-11-21", got.getString("briefDate"));
        assertEquals("FALLBACK", got.getString("status"));
        assertTrue(got.getJSONObject("data").getBooleanValue("hasData"));
        JSONObject latest = JSON.parseObject(JSON.toJSONString(briefs.get(null, null, null)));
        assertEquals("2026-11-21", latest.getString("briefDate"));
        List<Map<String, Object>> list = briefs.list(10);
        assertEquals(1, list.size());
        assertTrue(String.valueOf(list.get(0).get("narrativePreview")).startsWith("【经营概览】"));
        assertFalse(list.get(0).containsKey("data"));

        // 无数据日期：返回 EMPTY，不落库
        Map<String, Object> empty = briefs.generate(InsightFixture.DAY1.minusDays(30), null, null);
        assertEquals("EMPTY", empty.get("status"));
        assertEquals(1, briefs.list(10).size());
    }

    @Test
    void alertServiceHonorsSwitchAndDedupesEveryEvent() {
        Map<String, Object> brief = fx.briefService.brief(InsightFixture.DAY2, null, null);
        BriefNarrativeService.Narrative narrative = narrativeService.narrate(brief);
        brief.put("attributions", List.of(fx.attribution.attribute(InsightFixture.DAY2, InsightFixture.DAY2, "NET_SALES_DROP", null, null)));

        assertEquals(4, alertService.publishForBrief(brief)); // 简报 + NET_SALES_DROP + REFUND_RATE_HIGH + SKU-A 缺货
        assertEquals(0, alertService.publishForBrief(brief));
        assertEquals(4, publisher.events.size());

        InsightAlertService disabled = new InsightAlertService(fx.store, publisher,
                new InsightSettings(key -> "insight.alert.enabled".equals(key) ? "false" : null), fx.clock);
        assertEquals(0, disabled.publishForBrief(brief));
        assertEquals(4, publisher.events.size());
    }

    @Test
    void schedulerGeneratesOnceDefersThenReviewsAfterNewBatchAndExpiresOpenDecisions() {
        InsightScheduler scheduler = new InsightScheduler(briefs, fx.decisions, fx.settings, fx.clock, true);
        Map<String, Object> run1 = scheduler.runForDate(InsightFixture.DAY3);
        assertEquals("GENERATED", run1.get("briefStatus"), run1.toString());
        assertEquals(1, briefs.list(10).size());
        assertEquals(4, publisher.events.size());

        Map<String, Object> run2 = scheduler.runForDate(InsightFixture.DAY3);
        assertEquals("EXISTS", run2.get("briefStatus"), run2.toString());
        assertEquals(1, briefs.list(10).size());
        assertEquals(4, publisher.events.size());

        long salesId = decisionId("NET_SALES_DROP");
        long stockId = decisionId("STOCK_SHORTAGE");
        fx.decisions.adopt(salesId, 7L, "先核对退款", InsightFixture.DAY3);
        fx.decisions.adopt(stockId, 7L, "按建议补货", InsightFixture.DAY3);

        // 到期但还没有新快照：保持 PENDING 并顺延一天
        Map<String, Object> run3 = scheduler.runForDate(InsightFixture.DAY3.plusDays(7));
        @SuppressWarnings("unchecked")
        Map<String, Object> review3 = (Map<String, Object>) run3.get("review");
        assertEquals(2, ((Number) review3.get("deferred")).intValue());
        assertEquals(0, ((Number) review3.get("reviewed")).intValue());
        assertEquals("PENDING", fx.decisions.get(salesId).get("effectStatus"));
        assertEquals("2026-11-30", fx.decisions.get(salesId).get("reviewDate"));

        // 新快照到达：恢复销售 + 补齐库存 → 两条建议都判定为 IMPROVED
        String recovered = fx.seedAfterRecovery();
        fx.jdbc.update("UPDATE dc_job SET started_at=? WHERE id=?", java.time.Instant.parse("2026-11-25T00:00:00Z").toEpochMilli(), recovered);
        Map<String, Object> run4 = scheduler.runForDate(InsightFixture.DAY3.plusDays(8));
        @SuppressWarnings("unchecked")
        Map<String, Object> review4 = (Map<String, Object>) run4.get("review");
        assertEquals(2, ((Number) review4.get("reviewed")).intValue());
        assertEquals(2, ((Number) review4.get("improved")).intValue());
        Map<String, Object> salesAfter = fx.decisions.get(salesId);
        assertEquals("IMPROVED", salesAfter.get("effectStatus"));
        assertTrue(String.valueOf(salesAfter.get("effectConclusion")).contains("判定：改善"));
        JSONObject salesAfterJson = (JSONObject) salesAfter.get("after");
        assertNotNull(salesAfterJson.getString("batchId"));
        assertEquals("2026-11-22", salesAfterJson.getString("from"));
        assertEquals("2026-11-24", salesAfterJson.getString("to"));
        Map<String, Object> stockAfter = fx.decisions.get(stockId);
        assertEquals("IMPROVED", stockAfter.get("effectStatus"));
        assertEquals(35.0, ((Number) ((JSONObject) stockAfter.get("after")).get("daysOfStock")).doubleValue(), 0.01);
        assertTrue(String.valueOf(stockAfter.get("effectConclusion")).contains("可用库存 30 件"));

        // 超期未处理：其余两条 OPEN 建议（11-21 创建）在 12-07 过期
        Map<String, Object> run5 = scheduler.runForDate(InsightFixture.DAY3.plusDays(15));
        assertEquals(2, ((Number) run5.get("expired")).intValue());
        assertEquals(2L, ((Number) fx.decisions.list("EXPIRED", null, 1, 20).get("total")).longValue());
        assertEquals(0L, ((Number) fx.decisions.list("OPEN", null, 1, 20).get("total")).longValue());

        // 调度关闭时不执行
        InsightBriefService probe = new InsightBriefService(fx.briefService, fx.attribution, narrativeService, fx.store,
                alertService, fx.decisions, fx.service, fx.clock);
        InsightScheduler disabled = new InsightScheduler(probe, fx.decisions, fx.settings, fx.clock, false);
        disabled.scheduledDailyBrief();
        assertEquals(1, probe.list(10).size());
    }

    @Test
    void decisionStateMachineRejectsIllegalTransitions() {
        briefs.generate(null, null, null);
        long salesId = decisionId("NET_SALES_DROP");
        long refundId = decisionId("REFUND_RATE_HIGH");

        Map<String, Object> adopted = fx.decisions.adopt(salesId, 9L, "已安排排查", InsightFixture.DAY3);
        assertEquals("ADOPTED", adopted.get("status"));
        assertEquals(9L, ((Number) adopted.get("decidedBy")).longValue());
        assertEquals("2026-11-29", adopted.get("reviewDate"));
        assertEquals("已安排排查", adopted.get("note"));
        assertThrows(IllegalStateException.class, () -> fx.decisions.adopt(salesId, 9L, "重复采纳", InsightFixture.DAY3));
        assertThrows(IllegalStateException.class, () -> fx.decisions.reject(salesId, 9L, "已采纳后拒绝", InsightFixture.DAY3));

        Map<String, Object> rejected = fx.decisions.reject(refundId, 9L, "误报", InsightFixture.DAY3);
        assertEquals("REJECTED", rejected.get("status"));
        assertNull(rejected.get("reviewDate"));
        assertThrows(IllegalStateException.class, () -> fx.decisions.adopt(refundId, 9L, "拒绝后采纳", InsightFixture.DAY3));
        assertThrows(IllegalArgumentException.class, () -> fx.decisions.adopt(999999L, 9L, null, InsightFixture.DAY3));
        assertNull(fx.decisions.get(999999L));

        // 过滤 + 分页
        Map<String, Object> onlyAdopted = fx.decisions.list("ADOPTED", null, 1, 10);
        assertEquals(1L, ((Number) onlyAdopted.get("total")).longValue());
        Map<String, Object> page = fx.decisions.list(null, null, 2, 2);
        assertEquals(4L, ((Number) page.get("total")).longValue());
        assertEquals(2, rows(page).size());
    }

    @Test
    void reviewOutcomesCoverDeferredImprovedNoChangeWorsenedAndInsufficient() {
        // 独立夹具：动作后三天每天支付 60 元（合计 180 元），其中 DAY3 退款 20 元；SKU-A 库存补到 2 件
        InsightFixture f2 = new InsightFixture();
        String mainBatch = f2.seedMain();
        String salesBaseline = "{\"batchId\":\"" + mainBatch + "\",\"date\":\"2026-11-21\",\"shop\":\"\",\"metrics\":{\"netSales\":60.00,\"refundRate\":0.4000}}";
        // MySQL 夹具共用测试库，在同一夹具发布恢复批次前验证无新批次的顺延。
        assertTrue(f2.decisions.reviewOne(raw("NET_SALES_DROP", salesBaseline, ""), InsightFixture.DAY3.plusDays(3)).deferred());
        long day3 = InsightFixture.T0 + 2 * 86400 + 3600, day4 = day3 + 86400, day5 = day4 + 86400;
        for (int i = 0; i < 3; i++) {
            long id = 5L + i;
            String key = "AFTER-" + i;
            long time = day3 + i * 86400L;
            f2.order(id, 1, key, 6000, time);
            f2.item(20 + i, 1, key, "SKU-A", 1, "60.00");
        }
        f2.refund(10, 1, "RAFTER", "AFTER-0", 2000, 3);
        f2.jdbc.update("UPDATE o_goods_inventory SET quantity=2, available_quantity=2 WHERE id=1");
        String afterBatch = f2.sync(true);
        assertNotEquals(mainBatch, afterBatch);
        f2.jdbc.update("UPDATE dc_job SET started_at=? WHERE id=?", java.time.Instant.parse("2026-11-25T00:00:00Z").toEpochMilli(), afterBatch);

        String stockBaseline = "{\"batchId\":\"" + mainBatch + "\",\"date\":\"2026-11-21\",\"shop\":\"\",\"windowDays\":7,\"skuCode\":\"SKU-A\",\"availableStock\":1,\"daysOfStock\":2.3}";

        // 新批次 + 异常日之后无数据：销售类 INSUFFICIENT_DATA
        var noData = f2.decisions.reviewOne(raw("NET_SALES_DROP", "{\"batchId\":\"" + mainBatch + "\",\"date\":\"2026-01-01\",\"shop\":\"\",\"metrics\":{\"netSales\":60.00,\"refundRate\":0.4}}", ""), InsightFixture.DAY3);
        assertFalse(noData.deferred());
        assertEquals("INSUFFICIENT_DATA", noData.effectStatus());

        // SKU 在新窗口中无销量：库存类 INSUFFICIENT_DATA
        var noSku = f2.decisions.reviewOne(raw("STOCK_SHORTAGE", "{\"batchId\":\"" + mainBatch + "\",\"date\":\"2026-11-21\",\"windowDays\":7,\"skuCode\":\"SKU-NONE\",\"daysOfStock\":1.0}", "SKU-NONE"), InsightFixture.DAY3);
        assertEquals("INSUFFICIENT_DATA", noSku.effectStatus());

        // 销售：后 3 日日均 53.33 元 vs 异常日 60 元 → -11.12% → WORSENED
        var sales = f2.decisions.reviewOne(raw("NET_SALES_DROP", salesBaseline, ""), InsightFixture.DAY3.plusDays(3));
        assertFalse(sales.deferred());
        assertEquals("WORSENED", sales.effectStatus());
        assertTrue(sales.conclusion().contains("判定：恶化"), sales.conclusion());
        JSONObject salesAfter = JSON.parseObject(sales.afterJson());
        amount("53.33", salesAfter.get("avgNetSales"));
        amount("-0.1112", salesAfter.get("changeRate"));

        // 退款率：11.11% vs 40.00% → 相对变化 -72% → IMPROVED
        var refund = f2.decisions.reviewOne(raw("REFUND_RATE_HIGH", salesBaseline, ""), InsightFixture.DAY3.plusDays(3));
        assertEquals("IMPROVED", refund.effectStatus());

        // 库存：补到 2 件后仍为 2.3 天 → NO_CHANGE
        var stock = f2.decisions.reviewOne(raw("STOCK_SHORTAGE", stockBaseline, "SKU-A"), InsightFixture.DAY3);
        assertEquals("NO_CHANGE", stock.effectStatus());
        assertTrue(stock.conclusion().contains("判定：无变化"), stock.conclusion());

        // 基线缺失：INSUFFICIENT_DATA
        var badBaseline = f2.decisions.reviewOne(raw("NET_SALES_DROP", "not-json", ""), InsightFixture.DAY3);
        assertEquals("INSUFFICIENT_DATA", badBaseline.effectStatus());
    }

    private static Map<String, Object> raw(String sourceType, String baselineJson, String targetKey) {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("id", 1L);
        raw.put("sourceType", sourceType);
        raw.put("targetKey", targetKey);
        raw.put("baselineJson", baselineJson);
        raw.put("status", "ADOPTED");
        raw.put("effectStatus", "PENDING");
        return raw;
    }

    @Test
    void insightToolsAreReadOnlyAndPermissionGated() throws Exception {
        briefs.generate(null, null, null);
        InsightTools tools = new InsightTools(briefs, fx.attribution, fx.forecast, true, fx.clock);

        JSONObject brief = JSON.parseObject(tools.getBusinessBrief("2026-11-21", ""));
        assertEquals("2026-11-21", brief.getString("briefDate"));
        assertTrue(brief.getString("narrative").contains("【经营概览】"));
        assertEquals("2026-11-21", JSON.parseObject(tools.getBusinessBrief(null, "")).getString("briefDate"));
        assertTrue(tools.getBusinessBrief("2020-01-01", "").contains("尚未生成"));
        assertTrue(tools.getBusinessBrief("not-a-date", "").contains("日期格式"));

        JSONObject attribution = JSON.parseObject(tools.getBusinessAttribution("2026-11-21", "REFUND_RATE_HIGH", ""));
        assertEquals("REFUND_RATE_HIGH", attribution.getString("type"));
        assertTrue(attribution.getString("conclusion").contains("退款率"));
        assertFalse(attribution.getJSONArray("drivers").isEmpty());
        assertNotNull(attribution.getJSONObject("refundStructure"));
        assertNull(attribution.get("byShop"), "工具返回精简版，避免重复的大数组");
        assertTrue(tools.getBusinessAttribution("bad", "", "").contains("归因不可用"));

        JSONObject replenish = JSON.parseObject(tools.getReplenishmentForecast(null, "SKU-A", 5, ""));
        assertEquals(1, replenish.getIntValue("total"));
        assertEquals(7, replenish.getJSONArray("rows").getJSONObject(0).getIntValue("suggestedQty"));
        JSONObject missing = JSON.parseObject(tools.getReplenishmentForecast(null, "NOT-EXIST", 5, ""));
        assertEquals(0, missing.getIntValue("total"));
        assertTrue(missing.getJSONArray("rows").isEmpty());

        InsightTools denied = new InsightTools(briefs, fx.attribution, fx.forecast, false, fx.clock);
        assertTrue(denied.getBusinessBrief("2026-11-21", "").contains("没有"));
        assertTrue(denied.getBusinessAttribution("2026-11-21", "", "").contains("没有"));
        assertTrue(denied.getReplenishmentForecast(null, null, 5, "").contains("没有"));

        long toolCount = 0;
        for (Method method : InsightTools.class.getDeclaredMethods()) {
            if (method.isAnnotationPresent(Tool.class)) toolCount++;
        }
        assertEquals(3, toolCount, "第二阶段新增 3 个只读工具");
    }
}