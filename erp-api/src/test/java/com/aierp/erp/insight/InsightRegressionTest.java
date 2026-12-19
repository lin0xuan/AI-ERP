package com.aierp.erp.insight;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.aierp.erp.datacenter.DataCenterService;
import com.aierp.sse.SseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 代码审查问题回归测试：决策店铺隔离、积压回看、补货箱规/在途/店铺规则、回看时间窗口、
 * 指定批次严格查询、SSE/通知权限过滤。
 */
class InsightRegressionTest {
    InsightFixture fx;
    InsightBriefService briefs;

    @BeforeEach
    void setup() {
        fx = new InsightFixture();
        fx.seedMain();
        AlertPublisher publisher = (type, level, title, content, link, needNotify) -> { };
        InsightAlertService alertService = new InsightAlertService(fx.store, publisher, fx.settings, fx.clock);
        BriefNarrativeService narrative = new BriefNarrativeService((system, user, timeout) -> {
            throw new IllegalStateException("未配置默认AI模型");
        }, fx.settings);
        briefs = new InsightBriefService(fx.briefService, fx.attribution, narrative, fx.store, alertService,
                fx.decisions, fx.service, fx.clock);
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

    private static List<Map<String, Object>> rows(Object listResult) {
        return (List<Map<String, Object>>) ((Map<?, ?>) listResult).get("rows");
    }

    private static JSONObject rowBySku(JSONObject result, String sku) {
        JSONArray rows = result.getJSONArray("rows");
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (sku.equals(row.getString("skuCode"))) return row;
        }
        throw new AssertionError("未找到 SKU 行：" + sku);
    }

    private static void amount(String expected, Object actual) {
        assertNotNull(actual, "actual should not be null");
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(String.valueOf(actual))),
                "expected=" + expected + " actual=" + actual);
    }

    private static void createRuleTable(InsightFixture f) {
        f.jdbc.execute("CREATE TABLE ef_reorder (inventory_id BIGINT PRIMARY KEY, reorder_point BIGINT NOT NULL, target_quantity BIGINT NOT NULL, "
                + "min_order BIGINT NOT NULL, pack_size BIGINT NOT NULL, lead_days INT NOT NULL, daily_demand DECIMAL(18,4) NOT NULL, "
                + "supplier_id BIGINT NOT NULL, unit_cost DECIMAL(18,6) NOT NULL, enabled INT NOT NULL, version BIGINT NOT NULL)");
    }

    @Test
    void scopedBriefDecisionsAreIsolatedFromGlobalAndLegacyRowsAreReused() {
        briefs.generate(null, null, null);
        Map<String, Long> globalIds = new LinkedHashMap<>();
        for (Map<String, Object> row : rows(fx.decisions.list(null, null, 1, 50))) {
            globalIds.put(String.valueOf(row.get("sourceType")), ((Number) row.get("id")).longValue());
        }
        assertTrue(globalIds.size() >= 4, globalIds.toString());
        assertEquals(4L, ((Number) ((Map<?, ?>) fx.decisions.list(null, null, 1, 50)).get("total")).longValue());

        Map<String, Object> scoped = briefs.generate(null, "1:1", null);
        Map<String, Object> scopedData = (Map<String, Object>) scoped.get("data");
        assertNotNull(scopedData, scoped.toString());
        List<Map<String, Object>> suggestions = (List<Map<String, Object>>) scopedData.get("suggestions");
        assertNotNull(suggestions, scopedData.toString());
        assertFalse(suggestions.isEmpty());
        Long scopedSalesId = null;
        for (Map<String, Object> suggestion : suggestions) {
            String type = String.valueOf(suggestion.get("sourceType"));
            Object decisionId = suggestion.get("decisionId");
            assertNotNull(decisionId, "店铺简报建议必须带 decisionId: " + type);
            long id = ((Number) decisionId).longValue();
            assertNotEquals(globalIds.get(type), id, "店铺建议不应复用全域决策 ID: " + type);
            if ("NET_SALES_DROP".equals(type)) scopedSalesId = id;
        }
        assertNotNull(scopedSalesId);
        assertEquals(8L, ((Number) ((Map<?, ?>) fx.decisions.list(null, null, 1, 50)).get("total")).longValue());

        // 采纳单店建议不应改变全域建议状态
        fx.decisions.adopt(scopedSalesId, 1L, "单店采纳", InsightFixture.DAY3);
        Map<String, Object> scopedRow = fx.decisions.get(scopedSalesId);
        assertEquals("ADOPTED", scopedRow.get("status"));
        Map<String, Object> globalRow = fx.decisions.get(globalIds.get("NET_SALES_DROP"));
        assertEquals("OPEN", globalRow.get("status"));
        assertEquals("PENDING", globalRow.get("effectStatus"));

        // 旧数据兼容：旧版按不含店铺的键保存的店铺记录，重新生成时原地改键复用，不产生重复记录
        InsightFixture f2 = new InsightFixture();
        String batch = f2.seedMain();
        String baselineJson = "{\"batchId\":\"" + batch + "\",\"date\":\"2026-11-21\",\"shop\":\"1:1\",\"skuCode\":\"SKU-A\",\"daysOfStock\":2.3}";
        String legacyKey = DecisionService.legacySuggestionKey("STOCK_SHORTAGE", "SKU-A", InsightFixture.DAY2);
        f2.jdbc.update("INSERT INTO insight_decision(suggestion_key,source_type,title,detail,target_type,target_key,suggested_action,"
                        + "baseline_json,effect_status,status,created_date,created_time,review_date,updated_time) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                legacyKey, "STOCK_SHORTAGE", "旧版店铺缺货建议", "旧数据", "SKU", "SKU-A", "补货", baselineJson,
                "PENDING", "ADOPTED", "2026-11-21", 1L, null, 1L);
        Long legacyId = f2.jdbc.queryForObject("SELECT id FROM insight_decision WHERE suggestion_key=?", Long.class, legacyKey);
        Map<String, Object> suggestion = new LinkedHashMap<>();
        suggestion.put("sourceType", "STOCK_SHORTAGE");
        suggestion.put("title", "缺货");
        suggestion.put("detail", "detail");
        suggestion.put("targetType", "SKU");
        suggestion.put("targetKey", "SKU-A");
        suggestion.put("suggestedAction", "补货");
        suggestion.put("baseline", Map.of("shop", "1:1", "skuCode", "SKU-A"));
        Map<String, Object> recorded = f2.decisions.recordSuggestions(InsightFixture.DAY2, "1:1", List.of(suggestion));
        assertEquals(1, ((Number) recorded.get("created")).intValue());
        assertEquals(1L, f2.jdbc.queryForObject("SELECT COUNT(*) FROM insight_decision WHERE source_type='STOCK_SHORTAGE'", Long.class));
        Map<String, Object> moved = f2.decisions.get(legacyId);
        assertEquals(DecisionService.suggestionKey("STOCK_SHORTAGE", "SKU-A", "1:1", InsightFixture.DAY2), moved.get("suggestionKey"));
        assertEquals("ADOPTED", moved.get("status"), "改键复用应保留原决策状态");

        // 旧版全域记录（baseline shop 为空）不会被店铺建议误改键；店铺建议另建独立记录
        f2.jdbc.update("INSERT INTO insight_decision(suggestion_key,source_type,title,detail,target_type,target_key,suggested_action,"
                        + "baseline_json,effect_status,status,created_date,created_time,review_date,updated_time) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                DecisionService.legacySuggestionKey("STOCK_OVERSTOCK", "SKU-B", InsightFixture.DAY2), "STOCK_OVERSTOCK",
                "旧版全域积压建议", "旧数据", "SKU", "SKU-B", "促销", "{\"date\":\"2026-11-21\",\"shop\":\"\"}",
                "PENDING", "OPEN", "2026-11-21", 1L, null, 1L);
        Map<String, Object> scopedOverstock = new LinkedHashMap<>(suggestion);
        scopedOverstock.put("sourceType", "STOCK_OVERSTOCK");
        scopedOverstock.put("targetKey", "SKU-B");
        scopedOverstock.put("baseline", Map.of("shop", "1:1", "skuCode", "SKU-B"));
        Map<String, Object> recorded2 = f2.decisions.recordSuggestions(InsightFixture.DAY2, "1:1", List.of(scopedOverstock));
        assertEquals(1, ((Number) recorded2.get("created")).intValue());
        assertEquals(2L, f2.jdbc.queryForObject("SELECT COUNT(*) FROM insight_decision WHERE source_type='STOCK_OVERSTOCK'", Long.class));
        assertEquals(1L, f2.jdbc.queryForObject("SELECT COUNT(*) FROM insight_decision WHERE suggestion_key=?",
                Long.class, DecisionService.legacySuggestionKey("STOCK_OVERSTOCK", "SKU-B", InsightFixture.DAY2)));
        assertEquals(1L, f2.jdbc.queryForObject("SELECT COUNT(*) FROM insight_decision WHERE suggestion_key=?",
                Long.class, DecisionService.suggestionKey("STOCK_OVERSTOCK", "SKU-B", "1:1", InsightFixture.DAY2)));
    }

    @Test
    void overstockReviewOnlyImprovesWhenExitingOverstockZone() {
        InsightFixture f = new InsightFixture();
        String mainBatch = f.seedMain();
        long day3 = InsightFixture.T0 + 2 * 86400 + 3600;
        f.order(5, 2, "E", 2000, day3);
        f.item(105, 2, "E", "SKU-C", 1, "20.00");
        String afterBatch = f.sync(true);
        assertNotNull(afterBatch);
        String overstockBaseline = "{\"batchId\":\"" + mainBatch + "\",\"date\":\"2026-11-21\",\"shop\":\"\",\"windowDays\":7,"
                + "\"skuCode\":\"SKU-B\",\"availableStock\":1000,\"daysOfStock\":3500.2}";
        var unchanged = f.decisions.reviewOne(raw("STOCK_OVERSTOCK", overstockBaseline, "SKU-B"), InsightFixture.DAY3);
        assertFalse(unchanged.deferred());
        assertEquals("NO_CHANGE", unchanged.effectStatus(), "可售天数仍为 3500.2 天且未退出积压区间，不能判定为改善");
        assertTrue(unchanged.conclusion().contains("判定：无变化"), unchanged.conclusion());
        JSONObject after = JSON.parseObject(unchanged.afterJson());
        amount("3500.2", after.get("daysOfStock"));
        amount("0", after.get("changeRate"));

        // 积压明显消化并退出积压区间（可售天数 34.7 天 <= 60 天）→ IMPROVED
        InsightFixture f2 = new InsightFixture();
        String mainBatch2 = f2.seedMain();
        f2.order(6, 1, "BIG", 20000, day3);
        f2.item(106, 1, "BIG", "SKU-B", 200, "100.00");
        f2.sync(true);
        String baseline2 = "{\"batchId\":\"" + mainBatch2 + "\",\"date\":\"2026-11-21\",\"shop\":\"\",\"windowDays\":7,"
                + "\"skuCode\":\"SKU-B\",\"availableStock\":1000,\"daysOfStock\":3500.2}";
        var improved = f2.decisions.reviewOne(raw("STOCK_OVERSTOCK", baseline2, "SKU-B"), InsightFixture.DAY3);
        assertEquals("IMPROVED", improved.effectStatus(), improved.conclusion());
        BigDecimal afterDays = JSON.parseObject(improved.afterJson()).getBigDecimal("daysOfStock");
        assertTrue(afterDays.compareTo(BigDecimal.valueOf(60)) <= 0, "应退出积压区间: " + afterDays);
    }

    @Test
    void lateAdoptionSalesReviewUsesPostAdoptionWindow() {
        InsightFixture f = new InsightFixture();
        String mainBatch = f.seedMain();
        long pre1 = InsightFixture.T0 + 2 * 86400 + 3600;   // 2026-11-22
        long pre2 = pre1 + 86400;                            // 2026-11-23
        long adoptDate = pre1 + 2 * 86400;                   // 2026-11-24
        long post1 = adoptDate + 3600, post2 = post1 + 86400, post3 = post2 + 86400;
        // 采纳前销售很弱：22、23 日各 10 元
        f.order(50, 1, "PRE1", 1000, pre1 + 3600);
        f.item(50, 1, "PRE1", "SKU-A", 1, "10.00");
        f.order(51, 1, "PRE2", 1000, pre2 + 3600);
        f.item(51, 1, "PRE2", "SKU-A", 1, "10.00");
        // 采纳后连续三天各 100 元
        f.order(52, 1, "POST1", 10000, post1);
        f.item(52, 1, "POST1", "SKU-A", 1, "100.00");
        f.order(53, 1, "POST2", 10000, post2);
        f.item(53, 1, "POST2", "SKU-A", 1, "100.00");
        f.order(54, 1, "POST3", 10000, post3);
        f.item(54, 1, "POST3", "SKU-A", 1, "100.00");
        String afterBatch = f.sync(true);
        assertNotNull(afterBatch);

        long decidedMillis = LocalDate.of(2026, 11, 24).atStartOfDay(DataCenterService.ZONE).plusHours(9).toInstant().toEpochMilli();
        String baseline = "{\"batchId\":\"" + mainBatch + "\",\"date\":\"2026-11-21\",\"shop\":\"\","
                + "\"metrics\":{\"netSales\":60.00,\"refundRate\":0.4000}}";
        Map<String, Object> raw = raw("NET_SALES_DROP", baseline, "");
        raw.put("decidedTime", decidedMillis);
        LocalDate complete = LocalDate.of(2026, 11, 27);
        long cutoff = complete.atStartOfDay(DataCenterService.ZONE).toInstant().toEpochMilli();
        f.jdbc.update("UPDATE dc_job SET started_at=? WHERE id=?", cutoff - 1, afterBatch);
        assertTrue(f.decisions.reviewOne(raw, complete).deferred(), "快照开始时间早于窗口结束");
        f.jdbc.update("UPDATE dc_job SET started_at=? WHERE id=?", cutoff, afterBatch);
        assertTrue(f.decisions.reviewOne(raw, complete.minusDays(1)).deferred(), "窗口最后一天尚未结束");
        var outcome = f.decisions.reviewOne(raw, complete);
        assertFalse(outcome.deferred());
        assertEquals("IMPROVED", outcome.effectStatus(), outcome.conclusion());
        JSONObject after = JSON.parseObject(outcome.afterJson());
        assertEquals("2026-11-24", after.getString("from"), "采纳较晚时应从采纳日开始回看");
        assertEquals("2026-11-26", after.getString("to"));
        assertEquals("2026-11-24", after.getString("adoptionDate"));
        amount("100.00", after.get("avgNetSales"));
        amount("0.6667", after.get("changeRate"));
        assertTrue(outcome.conclusion().contains("判定：改善"), outcome.conclusion());
    }

    @Test
    void requestedBatchNeverFallsBackToOtherHistoricalBatch() {
        briefs.generate(null, null, null);
        String batch1 = fx.service.publishedBatch(null);
        Map<String, Object> brief1 = briefs.get(InsightFixture.DAY2, null, batch1);
        assertNotNull(brief1);
        assertEquals(batch1, brief1.get("batchId"));

        long day3 = InsightFixture.T0 + 2 * 86400 + 3600;
        fx.order(5, 2, "E", 2000, day3);
        fx.item(105, 2, "E", "SKU-C", 1, "20.00");
        String batch2 = fx.sync(true);
        assertNotEquals(batch1, batch2);

        // 指定新批次但该批次尚未生成简报：返回 null，不能回退返回 batch1 的简报
        assertNull(briefs.get(InsightFixture.DAY2, null, batch2));
        assertNull(briefs.get(null, null, batch2));
        // 不存在的批次直接报错，不能静默回退其他批次
        assertThrows(IllegalArgumentException.class, () -> briefs.get(InsightFixture.DAY2, null, "no-such-batch"));
        assertThrows(IllegalArgumentException.class, () -> briefs.get(null, null, "no-such-batch"));
        // 指定 batch1 仍能严格命中历史简报
        assertEquals(batch1, briefs.get(null, null, batch1).get("batchId"));
    }

    @Test
    void forecastAppliesMinOrderBeforePackRounding() {
        createRuleTable(fx);
        // 旧规则：交期 10 天，最小起订 13，箱规 12
        fx.jdbc.update("INSERT INTO ef_reorder VALUES(1,0,0,13,12,10,0,1,0,1,0)");
        JSONObject result = JSON.parseObject(JSON.toJSONString(fx.forecast.forecast(null, null, null, InsightFixture.DAY2)));
        JSONObject skuA = rowBySku(result, "SKU-A");
        assertEquals("ef_reorder", skuA.getString("ruleSource"));
        assertEquals(13, skuA.getIntValue("minOrder"));
        assertEquals(12, skuA.getIntValue("packSize"));
        // 目标库存 ceil((3/7) × 20) = 9；缺口 9 − 1 = 8；
        // 先满足起订量 13，再按箱规 12 向上取整 → 24，而不是 max(ceil(8/12)×12=12, 13)=13
        assertEquals(24, skuA.getIntValue("suggestedQty"));
        assertEquals(0, skuA.getIntValue("suggestedQty") % 12);
    }

    @Test
    void globalFirstMigratesLegacyShopAndCreatesIndependentDecision() {
        LocalDate date = InsightFixture.DAY2;
        Map<String, Object> scoped = Map.of("sourceType", "STOCK_SHORTAGE", "targetKey", "SKU-A",
                "baseline", Map.of("shop", "1:1"), "title", "补货");
        fx.decisions.recordSuggestions(date, "1:1", List.of(scoped));
        long id = fx.jdbc.queryForObject("SELECT id FROM insight_decision", Long.class);
        fx.decisions.adopt(id, 1L, "保留", InsightFixture.DAY3);
        String legacy = DecisionService.legacySuggestionKey("STOCK_SHORTAGE", "SKU-A", date);
        fx.jdbc.update("UPDATE insight_decision SET suggestion_key=?", legacy);
        Map<String, Object> global = new LinkedHashMap<>(scoped);
        global.put("baseline", Map.of("shop", ""));
        assertEquals(1, fx.decisions.recordSuggestions(date, "", List.of(global)).get("created"));
        assertEquals("ADOPTED", fx.decisions.get(id).get("status"));
        assertEquals(DecisionService.suggestionKey("STOCK_SHORTAGE", "SKU-A", "1:1", date),
                fx.decisions.get(id).get("suggestionKey"));
        assertEquals("OPEN", fx.jdbc.queryForObject("SELECT status FROM insight_decision WHERE suggestion_key=?", String.class, legacy));
        assertEquals(0, fx.decisions.recordSuggestions(date, "1:1", List.of(scoped)).get("created"));
        assertEquals(0, fx.decisions.recordSuggestions(date, "", List.of(global)).get("created"));
        assertEquals(2, fx.jdbc.queryForObject("SELECT COUNT(*) FROM insight_decision", Integer.class));
    }

    @Test
    void duplicateScopedKeyDoesNotBlockGlobalOrFollowingSuggestions() {
        checkLegacyConflict(true);
    }

    @Test
    void duplicateScopedKeyReusesCanonicalDecisionAndKeepsHistory() {
        checkLegacyConflict(false);
    }

    private void checkLegacyConflict(boolean globalFirst) {
        LocalDate date = InsightFixture.DAY2;
        String legacy = DecisionService.legacySuggestionKey("STOCK_SHORTAGE", "SKU-A", date);
        String scoped = DecisionService.suggestionKey("STOCK_SHORTAGE", "SKU-A", "1:1", date);
        Map<String, Object> global = Map.of("sourceType", "STOCK_SHORTAGE", "targetKey", "SKU-A",
                "baseline", Map.of("shop", ""), "title", "补货");
        Map<String, Object> shop = new LinkedHashMap<>(global);
        shop.put("baseline", Map.of("shop", "1:1"));
        fx.decisions.recordSuggestions(date, "", List.of(global));
        fx.decisions.recordSuggestions(date, "1:1", List.of(shop));
        String lookup = "SELECT id FROM insight_decision WHERE suggestion_key=?";
        long oldId = fx.jdbc.queryForObject(lookup, Long.class, legacy);
        long newId = fx.jdbc.queryForObject(lookup, Long.class, scoped);
        fx.jdbc.update("UPDATE insight_decision SET baseline_json=? WHERE id=?", "{\"shop\":\"1:1\"}", oldId);
        fx.decisions.adopt(oldId, 1L, "历史采纳", InsightFixture.DAY3);
        fx.decisions.reject(newId, 1L, "新记录拒绝", InsightFixture.DAY3);
        Map<String, Object> next = new LinkedHashMap<>(globalFirst ? global : shop);
        next.put("targetKey", "SKU-B");
        String scope = globalFirst ? "" : "1:1";
        var batch = List.of(globalFirst ? global : shop, next);
        var result = fx.decisions.recordSuggestions(date, scope, batch);
        assertEquals(globalFirst ? 2 : 1, result.get("created"));
        assertEquals(globalFirst ? 0 : 1, result.get("skipped"));
        assertEquals(0, fx.decisions.recordSuggestions(date, scope, batch).get("created"));
        if (!globalFirst) assertEquals(1, fx.decisions.recordSuggestions(date, "", List.of(global)).get("created"));
        assertEquals("ADOPTED", fx.decisions.get(oldId).get("status"));
        assertEquals("REJECTED", fx.decisions.get(newId).get("status"));
        assertEquals(newId, fx.jdbc.queryForObject(lookup, Long.class, scoped));
        long globalId = fx.jdbc.queryForObject(lookup, Long.class, legacy);
        assertNotEquals(oldId, globalId);
        assertEquals("OPEN", fx.decisions.get(globalId).get("status"));
        assertEquals(4, fx.jdbc.queryForObject("SELECT COUNT(*) FROM insight_decision", Integer.class));
    }

    private JSONObject transitForecast() {
        return JSON.parseObject(JSON.toJSONString(fx.forecast.forecast(null, null, null, InsightFixture.DAY2)));
    }

    @Test
    void missingSourcesKeepKnownQuantitiesAndWarn() {
        assertEquals("UNAVAILABLE", transitForecast().getString("inTransitStatus"));
        fx.jdbc.execute("CREATE TABLE ef_document(id BIGINT PRIMARY KEY, kind VARCHAR(50), state VARCHAR(50), purchase_id BIGINT, "
                + "inventory_id BIGINT, quantity BIGINT, received_quantity BIGINT)");
        fx.jdbc.update("INSERT INTO ef_document VALUES(1,'PURCHASE','APPROVED',NULL,1,5,2)");
        JSONObject partial = transitForecast();
        assertFalse(partial.getBooleanValue("inTransitAvailable"));
        assertEquals("PARTIAL", partial.getString("inTransitStatus"));
        assertTrue(partial.getJSONArray("inTransitMissingSources").contains("erp_purchase_order_item"));
        assertEquals(3, rowBySku(partial, "SKU-A").getIntValue("inTransit"));
        assertTrue(partial.getString("notes").contains("erp_purchase_order_item"));
    }

    @Test
    void forecastDeductsInTransitPurchaseAndApprovedDocumentsOnly() {
        // 采购单明细在途 3−1=2（SKU-A，店铺1）；工作台未转采购单的 PURCHASE 单据在途 5−2=3 → 合计 5
        fx.jdbc.execute("CREATE TABLE erp_purchase_order_item(id BIGINT PRIMARY KEY, order_id BIGINT, spec_num VARCHAR(100), "
                + "quantity BIGINT, inQty BIGINT, is_delete INT, trans_type VARCHAR(20), status INT)");
        fx.jdbc.execute("CREATE TABLE ef_document(id BIGINT PRIMARY KEY, kind VARCHAR(50), state VARCHAR(50), purchase_id BIGINT, "
                + "inventory_id BIGINT, quantity BIGINT, received_quantity BIGINT)");
        fx.jdbc.update("INSERT INTO erp_purchase_order_item VALUES(1,1,'SKU-A',3,1,0,'0',0)");
        fx.jdbc.update("INSERT INTO ef_document VALUES(1,'PURCHASE','APPROVED',NULL,1,5,2)");
        int id = 3;
        for (String state : List.of("DRAFT", "PENDING", "PENDING_SECOND", "REJECTED", "CANCELLED")) {
            fx.jdbc.update("INSERT INTO ef_document VALUES(?,'PURCHASE',?,NULL,1,100,0)", id++, state);
        }
        // 已入库采购单(status=3)与已转采购单的 POSTED 单据不应重复计入在途
        fx.jdbc.update("INSERT INTO erp_purchase_order(id,merchant_id,shop_id,order_num,order_time,order_amount,status) "
                + "VALUES(99,1,1,'P99',1,'1','3')");
        fx.jdbc.update("INSERT INTO erp_purchase_order_item VALUES(2,99,'SKU-A',100,0,0,'0',0)");
        fx.jdbc.update("INSERT INTO ef_document VALUES(2,'PURCHASE','POSTED',99,1,100,0)");

        JSONObject result = JSON.parseObject(JSON.toJSONString(fx.forecast.forecast(null, null, null, InsightFixture.DAY2)));
        assertTrue(result.getBooleanValue("inTransitAvailable"));
        assertEquals("COMPLETE", result.getString("inTransitStatus"));
        JSONObject skuA = rowBySku(result, "SKU-A");
        assertEquals(5, skuA.getIntValue("inTransit"));
        // 默认参数：目标 ceil(3/7 × 17)=8；8 − 可用 1 − 在途 5 = 2
        assertEquals(2, skuA.getIntValue("suggestedQty"));
        JSONObject skuC = rowBySku(result, "SKU-C");
        assertEquals(0, skuC.getIntValue("inTransit"));
        fx.jdbc.execute("DROP TABLE ef_document");
        JSONObject partial = transitForecast();
        assertFalse(partial.getBooleanValue("inTransitAvailable"));
        assertEquals(2, rowBySku(partial, "SKU-A").getIntValue("inTransit"));
        assertTrue(partial.getString("notes").contains("ef_document"));
    }

    @Test
    void forecastUsesShopSpecificReorderRules() {
        long day2 = InsightFixture.T0 + 86400 + 3600;
        fx.stock(4, 1, "SKU-D", 1);
        fx.stock(5, 2, "SKU-D", 1);
        fx.order(50, 1, "D1", 7000, day2 + 200);
        fx.item(50, 1, "D1", "SKU-D", 7, "10.00");
        fx.order(51, 2, "D2", 7000, day2 + 260);
        fx.item(51, 2, "D2", "SKU-D", 7, "10.00");
        fx.sync(true);
        createRuleTable(fx);
        // 同一 SKU 在两个店铺使用不同规则：店铺1（库存4）起订3/箱规3/交期1；店铺2（库存5）起订7/箱规10/交期1
        fx.jdbc.update("INSERT INTO ef_reorder VALUES(4,0,0,3,3,1,0,1,0,1,0)");
        fx.jdbc.update("INSERT INTO ef_reorder VALUES(5,0,0,7,10,1,0,1,0,1,0)");

        JSONObject shop1 = JSON.parseObject(JSON.toJSONString(fx.forecast.forecast(null, "1:1", null, InsightFixture.DAY2)));
        JSONObject row1 = rowBySku(shop1, "SKU-D");
        assertEquals("ef_reorder", row1.getString("ruleSource"));
        assertEquals(3, row1.getIntValue("packSize"));
        assertEquals(3, row1.getIntValue("minOrder"));
        // 目标 ceil(1 × 11) = 11，缺口 10 → max(3,10)=10 → ceil(10/3)×3 = 12
        assertEquals(12, row1.getIntValue("suggestedQty"));

        JSONObject shop2 = JSON.parseObject(JSON.toJSONString(fx.forecast.forecast(null, "1:2", null, InsightFixture.DAY2)));
        JSONObject row2 = rowBySku(shop2, "SKU-D");
        assertEquals("ef_reorder", row2.getString("ruleSource"));
        assertEquals(10, row2.getIntValue("packSize"), "店铺2 不能串用店铺1 的箱规");
        assertEquals(7, row2.getIntValue("minOrder"));
        // 目标 ceil(1 × 11) = 11，缺口 10 → max(7,10)=10 → ceil(10/10)×10 = 10
        assertEquals(10, row2.getIntValue("suggestedQty"));

        // 全域口径下同 SKU 多店铺规则不一致：回退默认参数，不能拿第一条规则套用全域
        JSONObject all = JSON.parseObject(JSON.toJSONString(fx.forecast.forecast(null, null, null, InsightFixture.DAY2)));
        JSONObject rowAll = rowBySku(all, "SKU-D");
        assertEquals("default", rowAll.getString("ruleSource"));
        assertEquals(1, rowAll.getIntValue("packSize"));
        // 全域销量 14 → 日均 2，目标 ceil(2 × 17) = 34，可用库存 2 → 建议 32
        assertEquals(32, rowAll.getIntValue("suggestedQty"));
    }

    @Test
    void sseBroadcastFilterAndInsightAccessHelper() {
        SseService sse = new SseService();
        sse.createConnection("admin", 1L);
        sse.createConnection("analyst", 2L);
        sse.createConnection("legacy-no-user");
        try {
            assertEquals(2, sse.broadcastMessage("message", Map.of("title", "经营简报"), uid -> uid == 1L || uid == 2L));
            assertEquals(1, sse.broadcastMessage("message", Map.of("title", "经营简报"), uid -> uid == 1L));
            assertEquals(0, sse.broadcastMessage("message", Map.of("title", "经营简报"), uid -> false));
            assertEquals(3, sse.broadcastMessage("message", Map.of("title", "普通通知")));
        } finally {
            sse.removeConnection("admin");
            sse.removeConnection("analyst");
            sse.removeConnection("legacy-no-user");
        }

        assertTrue(InsightAccess.allows(true, Set.of(), "brief:read"));
        assertTrue(InsightAccess.allows(false, Set.of("insight:brief:read"), "brief:read"));
        assertTrue(InsightAccess.allows(false, Set.of("data:center:read"), "brief:read"));
        assertTrue(InsightAccess.allows(false, Set.of("data:center:manage"), "decision:manage"));
        assertTrue(InsightAccess.allows(false, Set.of("*:*:*"), "brief:read"));
        assertFalse(InsightAccess.allows(false, Set.of("erp:operations:read"), "brief:read"));
        assertFalse(InsightAccess.allows(false, Set.of("insight:brief:generate"), "brief:read"));
        assertFalse(InsightAccess.allows(false, null, "brief:read"));
    }
}