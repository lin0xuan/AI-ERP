package com.aierp.erp.insight;

import com.aierp.erp.datacenter.DataCenterService;
import com.alibaba.fastjson2.JSON;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 经营简报编排：计算结构化简报 → 规则归因 → 生成行动建议 → AI 叙事（失败降级模板）→ 幂等落库
 * → 生成决策建议（幂等）→ 发布站内/SSE/Webhook 通知（持久化去重）。
 */
@Service
public class InsightBriefService {
    private static final Logger LOG = LoggerFactory.getLogger(InsightBriefService.class);
    private static final Set<String> ANOMALY_SOURCES = Set.of("NET_SALES_DROP", "REFUND_RATE_HIGH", "NET_SALES_NEGATIVE");

    private final BusinessBriefService briefService;
    private final AttributionService attributionService;
    private final BriefNarrativeService narrativeService;
    private final InsightStore store;
    private final InsightAlertService alertService;
    private final DecisionService decisionService;
    private final DataCenterService dataCenterService;
    private final Clock clock;

    public InsightBriefService(BusinessBriefService briefService, AttributionService attributionService,
                               BriefNarrativeService narrativeService, InsightStore store,
                               InsightAlertService alertService, DecisionService decisionService,
                               DataCenterService dataCenterService, Clock clock) {
        this.briefService = briefService;
        this.attributionService = attributionService;
        this.narrativeService = narrativeService;
        this.store = store;
        this.alertService = alertService;
        this.decisionService = decisionService;
        this.dataCenterService = dataCenterService;
        this.clock = clock;
    }

    /**
     * 生成（或返回已存在的）某日经营简报。无快照或该日无有效数据时返回 status=EMPTY，不落库、不推送。
     */
    public Map<String, Object> generate(LocalDate date, String shop, String requestedBatch) {
        LocalDate target = date == null ? briefService.today().minusDays(1) : date;
        String shopCode = shop == null ? "" : shop.trim();
        Map<String, Object> brief = briefService.brief(target, shopCode, requestedBatch);
        String batch = str(brief.get("batchId"));
        if (!Boolean.TRUE.equals(brief.get("hasData"))) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("status", "EMPTY");
            empty.put("briefDate", target.toString());
            empty.put("batchId", batch);
            empty.put("shopCode", shopCode);
            empty.put("message", brief.get("message"));
            return empty;
        }

        Map<String, Object> existing = store.findBrief(target.toString(), shopCode, batch);
        if (existing != null) return existingView(existing);

        // 1. 规则归因：对当日识别到的每类异常各算一次
        List<Map<String, Object>> attributions = new ArrayList<>();
        Set<String> attributed = new HashSet<>();
        for (Object item : list(brief.get("anomalies"))) {
            Map<String, Object> anomaly = asMap(item);
            String type = str(anomaly.get("type"));
            if (!ANOMALY_SOURCES.contains(type) || !attributed.add(type)) continue;
            try {
                attributions.add(attributionService.attribute(target, target, type, shopCode, batch));
            } catch (RuntimeException ex) {
                LOG.warn("经营简报归因失败 date={} type={}：{}", target, type, ex.getMessage());
            }
        }
        brief.put("attributions", attributions);

        // 2. 行动建议（同时用于叙事输入与决策追踪）
        List<Map<String, Object>> suggestions = buildSuggestions(brief, target, batch, shopCode);
        brief.put("suggestions", suggestions);

        // 3. 叙事（AI 或模板降级）
        BriefNarrativeService.Narrative narrative = narrativeService.narrate(brief);

        // 4. 幂等落库
        long now = clock.millis();
        boolean inserted = store.insertBrief(target.toString(), shopCode, batch, narrative.status(), JSON.toJSONString(brief),
                narrative.text(), narrative.adviceMode(), narrative.model(), narrative.elapsedMs(), narrative.fallbackReason(), now);
        Map<String, Object> stored = store.findBrief(target.toString(), shopCode, batch);
        if (!inserted) {
            Map<String, Object> raced = stored == null ? store.findBrief(target.toString(), shopCode, batch) : stored;
            if (raced != null) return existingView(raced);
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put("status", "FAILED");
            failed.put("briefDate", target.toString());
            failed.put("batchId", batch);
            failed.put("message", "简报写入失败");
            return failed;
        }
        if (stored == null) stored = store.findBrief(target.toString(), shopCode, batch);
        if (stored == null) {
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put("status", "FAILED");
            failed.put("briefDate", target.toString());
            failed.put("batchId", batch);
            failed.put("message", "简报写入后读取失败");
            return failed;
        }

        // 5. 决策建议入库（幂等）与通知发布（失败不影响简报本身）
        Map<String, Object> decisionResult;
        try {
            decisionResult = decisionService.recordSuggestions(target, shopCode, suggestions);
        } catch (RuntimeException ex) {
            LOG.warn("经营简报生成决策建议失败 date={}：{}", target, ex.getMessage());
            decisionResult = new LinkedHashMap<>();
            decisionResult.put("created", 0);
            decisionResult.put("skipped", 0);
        }
        int alertsPublished = 0;
        try {
            alertsPublished = alertService.publishForBrief(brief);
        } catch (RuntimeException ex) {
            LOG.warn("经营简报发布通知失败 date={}：{}", target, ex.getMessage());
        }

        Map<String, Object> view = InsightStore.briefView(stored);
        decisionService.attachSuggestions(view);
        view.put("generated", true);
        view.put("decisionResult", decisionResult);
        view.put("alertsPublished", alertsPublished);
        return view;
    }

    public Map<String, Object> get(LocalDate date, String shop, String requestedBatch) {
        String shopCode = shop == null ? "" : shop.trim();
        boolean batchSpecified = requestedBatch != null && !requestedBatch.isBlank();
        if (date == null) {
            Map<String, Object> latest;
            if (batchSpecified) {
                // 指定批次必须严格命中该批次；批次不存在/未发布直接报错，不回退其他历史批次
                String resolved = dataCenterService.publishedBatch(requestedBatch.trim());
                latest = store.latestBriefByBatch(shopCode, resolved);
            } else {
                latest = store.latestBrief(shopCode);
            }
            if (latest == null) return null;
            Map<String, Object> view = InsightStore.briefView(latest);
            decisionService.attachSuggestions(view);
            return view;
        }
        Map<String, Object> row;
        if (batchSpecified) {
            // 指定批次：严格校验并只查该批次，查不到返回 null，不回退其他历史批次
            String resolved = dataCenterService.publishedBatch(requestedBatch.trim());
            row = store.findBrief(date.toString(), shopCode, resolved);
        } else {
            row = null;
            try {
                String resolved = dataCenterService.publishedBatch(null);
                row = store.findBrief(date.toString(), shopCode, resolved);
            } catch (RuntimeException ignored) {
                // 未指定批次且尚无已发布快照时，回退到该日期已有历史简报
            }
            if (row == null) row = store.findBriefAnyBatch(date.toString(), shopCode);
        }
        if (row == null) return null;
        Map<String, Object> view = InsightStore.briefView(row);
        decisionService.attachSuggestions(view);
        return view;
    }

    public List<Map<String, Object>> list(int limit) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> row : store.listBriefs(limit)) items.add(InsightStore.briefListItem(row));
        return items;
    }

    private Map<String, Object> existingView(Map<String, Object> row) {
        Map<String, Object> view = InsightStore.briefView(row);
        decisionService.attachSuggestions(view);
        view.put("generated", false);
        return view;
    }

    // ---------------- 行动建议 ----------------

    List<Map<String, Object>> buildSuggestions(Map<String, Object> brief, LocalDate date, String batch, String shopCode) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Object> metrics = map(brief.get("metrics"));
        String dateText = date.toString();

        Map<String, String> attributionByType = new LinkedHashMap<>();
        for (Object item : list(brief.get("attributions"))) {
            Map<String, Object> attribution = asMap(item);
            attributionByType.put(str(attribution.get("type")), str(attribution.get("conclusion")));
        }

        for (Object item : list(brief.get("anomalies"))) {
            Map<String, Object> anomaly = asMap(item);
            String type = str(anomaly.get("type"));
            if (!ANOMALY_SOURCES.contains(type)) continue;
            Map<String, Object> baseline = new LinkedHashMap<>();
            baseline.put("batchId", batch);
            baseline.put("date", dateText);
            baseline.put("shop", shopCode);
            Map<String, Object> bm = new LinkedHashMap<>();
            bm.put("paidAmount", metrics.get("paidAmount"));
            bm.put("refundAmount", metrics.get("refundAmount"));
            bm.put("netSales", metrics.get("netSales"));
            bm.put("refundRate", metrics.get("refundRate"));
            bm.put("paidOrders", metrics.get("paidOrders"));
            baseline.put("metrics", bm);
            baseline.put("severity", anomaly.get("severity"));
            baseline.put("changeRate", anomaly.get("changeRate"));
            String action;
            switch (type) {
                case "NET_SALES_DROP" -> action = "对照归因结果中的店铺与 SKU 驱动，优先排查贡献度最高的下滑来源，并核对退款变化。";
                case "REFUND_RATE_HIGH" -> action = "核查当日成功退款订单与对应 SKU，确认是否存在集中退款、重复退款或商品质量问题。";
                default -> action = "核查当日成功退款是否超过支付金额，定位异常退款订单并确认是否需要暂停相关 SKU 销售。";
            }
            String detail = str(anomaly.get("message"));
            String conclusion = attributionByType.get(type);
            if (conclusion != null && !conclusion.isBlank()) detail += " 归因：" + conclusion;
            Map<String, Object> suggestion = new LinkedHashMap<>();
            suggestion.put("sourceType", type);
            suggestion.put("title", str(anomaly.get("title")) + "（" + dateText + "）");
            suggestion.put("detail", detail);
            suggestion.put("targetType", "GLOBAL");
            suggestion.put("targetKey", "");
            suggestion.put("suggestedAction", action);
            suggestion.put("baseline", baseline);
            out.add(suggestion);
        }

        Map<String, Object> stock = map(brief.get("stockRisks"));
        for (Object item : list(stock.get("shortage"))) {
            out.add(stockSuggestion(asMap(item), "STOCK_SHORTAGE", date, batch, shopCode));
        }
        for (Object item : list(stock.get("overstock"))) {
            out.add(stockSuggestion(asMap(item), "STOCK_OVERSTOCK", date, batch, shopCode));
        }
        return out;
    }

    private Map<String, Object> stockSuggestion(Map<String, Object> row, String sourceType, LocalDate date, String batch, String shopCode) {
        String sku = str(row.get("skuCode"));
        boolean shortage = "STOCK_SHORTAGE".equals(sourceType);
        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("batchId", batch);
        baseline.put("date", date.toString());
        baseline.put("shop", shopCode);
        baseline.put("windowDays", 7);
        baseline.put("skuCode", sku);
        baseline.put("availableStock", row.get("availableStock"));
        baseline.put("soldQty", row.get("soldQty"));
        baseline.put("avgDailySales", row.get("avgDailySales"));
        baseline.put("daysOfStock", row.get("daysOfStock"));
        baseline.put("severity", row.get("severity"));
        if (row.get("riskLevel") != null) baseline.put("riskLevel", row.get("riskLevel"));
        if (row.get("suggestedQty") != null) baseline.put("suggestedQty", row.get("suggestedQty"));

        StringBuilder detail = new StringBuilder();
        detail.append("SKU ").append(sku).append(" 快照可用库存 ").append(plain(row.get("availableStock")))
                .append(" 件，近 7 天日均销量 ").append(plain(row.get("avgDailySales"))).append(" 件，预计可售 ")
                .append(plain(row.get("daysOfStock"))).append(" 天（").append(shortage ? "缺货风险 " : "积压风险 ")
                .append(row.get("severity") == null ? "—" : row.get("severity")).append("）。");
        if (row.get("suggestedQty") != null) {
            detail.append("按补货公式建议补货 ").append(plain(row.get("suggestedQty"))).append(" 件");
            if (row.get("ruleSource") != null) detail.append("（规则来源 ").append(row.get("ruleSource")).append("）");
            detail.append("。");
        }
        Map<String, Object> suggestion = new LinkedHashMap<>();
        suggestion.put("sourceType", sourceType);
        suggestion.put("title", (shortage ? "补货建议：" : "积压处置：") + "SKU " + sku + "（可售 " + plain(row.get("daysOfStock")) + " 天）");
        suggestion.put("detail", detail.toString());
        suggestion.put("targetType", "SKU");
        suggestion.put("targetKey", sku);
        suggestion.put("suggestedAction", shortage
                ? "按建议数量安排补货，并核对在途采购与交期。"
                : "暂停补货并评估促销或调拨消化积压库存。");
        suggestion.put("baseline", baseline);
        return suggestion;
    }

    // ---------------- 取值辅助 ----------------

    private static String plain(Object value) {
        if (value == null) return "无";
        if (value instanceof BigDecimal d) return d.toPlainString();
        return String.valueOf(value);
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static List<Object> list(Object value) {
        return value instanceof List<?> l ? new ArrayList<>(l) : List.of();
    }
}