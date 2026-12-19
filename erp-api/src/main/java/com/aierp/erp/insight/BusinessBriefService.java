package com.aierp.erp.insight;

import com.aierp.erp.datacenter.DataCenterAnalyticsService;
import com.aierp.erp.datacenter.DataCenterService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 经营简报计算服务（只读、确定性）：基于最新已发布快照产出某自然日的结构化简报。
 * 只复用数据中台已有口径（payment-cohort-v1）与规则洞察，不直接访问交易表。
 */
@Service
public class BusinessBriefService {
    private final DataCenterService service;
    private final DataCenterAnalyticsService analytics;
    private final ReplenishmentForecastService forecast;
    private final Clock clock;

    public BusinessBriefService(DataCenterService service, DataCenterAnalyticsService analytics,
                                ReplenishmentForecastService forecast, Clock clock) {
        this.service = service;
        this.analytics = analytics;
        this.forecast = forecast;
        this.clock = clock;
    }

    public LocalDate today() {
        return LocalDate.now(clock.withZone(DataCenterService.ZONE));
    }

    public Map<String, Object> brief(LocalDate date, String shop, String requestedBatch) {
        LocalDate today = today();
        LocalDate target = date == null ? today.minusDays(1) : date;
        if (target.isAfter(today)) throw new IllegalArgumentException("不能生成未来日期的经营简报");
        String shopCode = shop == null ? "" : shop.trim();
        String batch = service.publishedBatch(requestedBatch);
        Map<String, Object> metrics = service.metrics(target, target, shopCode, batch);

        long paidOrders = num(metrics.get("paidOrders"));
        BigDecimal paidAmount = dec(metrics.get("paidAmount"));
        BigDecimal refundAmount = dec(metrics.get("refundAmount"));
        BigDecimal netSales = dec(metrics.get("netSales"));
        boolean hasData = paidOrders > 0 || refundAmount.signum() > 0;
        BigDecimal refundRate = paidAmount.signum() == 0 ? null : refundAmount.divide(paidAmount, 4, RoundingMode.HALF_UP);
        BigDecimal avgOrderValue = paidOrders == 0 ? null : paidAmount.divide(BigDecimal.valueOf(paidOrders), 2, RoundingMode.HALF_UP);

        Map<String, Object> core = new LinkedHashMap<>();
        core.put("paidOrders", paidOrders);
        core.put("paidAmount", paidAmount);
        core.put("refundAmount", refundAmount);
        core.put("netSales", netSales);
        core.put("purchaseAmount", dec(metrics.get("purchaseAmount")));
        core.put("refundRate", refundRate);
        core.put("avgOrderValue", avgOrderValue);
        core.put("availableStock", metrics.get("availableStock"));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("date", target.toString());
        result.put("batchId", batch);
        result.put("metricVersion", DataCenterService.VERSION);
        result.put("timezone", DataCenterService.ZONE.toString());
        result.put("currency", "CNY");
        result.put("shop", shopCode);
        result.put("generatedAt", clock.millis());
        result.put("hasData", hasData);
        result.put("metrics", core);

        Map<String, Object> dataQuality = new LinkedHashMap<>();
        dataQuality.put("snapshotBatchId", batch);
        Object snapshotObj = metrics.get("snapshot");
        if (snapshotObj instanceof Map<?, ?> snapshot) {
            dataQuality.put("snapshotStartedAt", snapshot.get("started_at"));
            dataQuality.put("snapshotFinishedAt", snapshot.get("finished_at"));
            dataQuality.put("issueCount", snapshot.get("issue_count"));
            dataQuality.put("mappingVersion", snapshot.get("mapping_version"));
        }
        dataQuality.put("excludedRows", metrics.get("excludedRows"));
        result.put("dataQuality", dataQuality);

        List<String> notes = new ArrayList<>(List.of(
                "金额单位为元（CNY），按支付日期归属，口径 payment-cohort-v1；退款率=成功退款/支付金额，均为小数（0.25 表示 25%）。",
                "异常与归因由规则引擎基于已发布快照确定性计算，不包含利润、成本或毛利，也不构成财务承诺。",
                "库存风险取近 7 天窗口：可售天数 = 快照可用库存 × 窗口天数 ÷ 窗口销量；建议补货量为只读建议。"));
        result.put("notes", notes);

        if (!hasData) {
            result.put("message", "该日期在快照中没有有效支付数据（无已支付订单与成功退款）");
            result.put("dayOverDay", null);
            result.put("vsPrev7Days", null);
            result.put("topShops", List.of());
            result.put("shopMovers", List.of());
            result.put("anomalies", List.of());
            result.put("anomalyTotal", 0);
            Map<String, Object> emptyStock = new LinkedHashMap<>();
            emptyStock.put("periodDays", 0);
            emptyStock.put("unitsSold", 0);
            emptyStock.put("shortage", List.of());
            emptyStock.put("overstock", List.of());
            result.put("stockRisks", emptyStock);
            return result;
        }

        // 1. 日环比 / 周期对比（复用 trend 的 summary 与 comparison）
        Map<String, Object> trend = analytics.trend(target, target, "day", shopCode, batch);
        Map<String, Object> dayOverDay = new LinkedHashMap<>();
        dayOverDay.put("previousDate", target.minusDays(1).toString());
        dayOverDay.put("summary", trend.get("summary"));
        dayOverDay.put("comparison", trend.get("comparison"));
        result.put("dayOverDay", dayOverDay);

        // 2. 与前 7 日均值对比
        Map<String, Object> current7 = service.metrics(target.minusDays(6), target, shopCode, batch);
        Map<String, Object> previous7 = service.metrics(target.minusDays(7), target.minusDays(1), shopCode, batch);
        BigDecimal current7Net = dec(current7.get("netSales"));
        BigDecimal previous7Net = dec(previous7.get("netSales"));
        BigDecimal current7Avg = current7Net.divide(BigDecimal.valueOf(7), 2, RoundingMode.HALF_UP);
        BigDecimal previous7Avg = previous7Net.divide(BigDecimal.valueOf(7), 2, RoundingMode.HALF_UP);
        BigDecimal avgDelta = current7Avg.subtract(previous7Avg);
        Map<String, Object> vsPrev7 = new LinkedHashMap<>();
        vsPrev7.put("current7From", target.minusDays(6).toString());
        vsPrev7.put("current7To", target.toString());
        vsPrev7.put("previous7From", target.minusDays(7).toString());
        vsPrev7.put("previous7To", target.minusDays(1).toString());
        vsPrev7.put("current7NetSales", current7Net);
        vsPrev7.put("current7AvgNetSales", current7Avg);
        vsPrev7.put("previous7NetSales", previous7Net);
        vsPrev7.put("previous7AvgNetSales", previous7Avg);
        vsPrev7.put("netSalesDelta", avgDelta);
        vsPrev7.put("netSalesChangeRate", previous7Avg.signum() == 0 ? null
                : avgDelta.divide(previous7Avg, 4, RoundingMode.HALF_UP));
        result.put("vsPrev7Days", vsPrev7);

        // 3. 店铺 Top 5 与变化最大店铺（复用 breakdown）
        List<Map<String, Object>> currentShops = maps(analytics.breakdown(target, target, "shop", "netSales", 50, shopCode, batch).get("rows"));
        List<Map<String, Object>> previousShops = maps(analytics.breakdown(target.minusDays(1), target.minusDays(1), "shop", "netSales", 50, shopCode, batch).get("rows"));
        List<Map<String, Object>> topShops = new ArrayList<>();
        for (int i = 0; i < currentShops.size() && i < 5; i++) topShops.add(currentShops.get(i));
        result.put("topShops", topShops);

        Map<String, BigDecimal> curByShop = new LinkedHashMap<>();
        Map<String, String> shopNames = new LinkedHashMap<>();
        for (Map<String, Object> row : currentShops) {
            String code = String.valueOf(row.get("shopCode"));
            curByShop.put(code, dec(row.get("netSales")));
            shopNames.put(code, String.valueOf(row.get("shopName")));
        }
        Map<String, BigDecimal> prevByShop = new LinkedHashMap<>();
        for (Map<String, Object> row : previousShops) {
            String code = String.valueOf(row.get("shopCode"));
            prevByShop.put(code, dec(row.get("netSales")));
            shopNames.putIfAbsent(code, String.valueOf(row.get("shopName")));
        }
        Set<String> allShops = new LinkedHashSet<>(curByShop.keySet());
        allShops.addAll(prevByShop.keySet());
        List<Map<String, Object>> movers = new ArrayList<>();
        for (String code : allShops) {
            BigDecimal cur = curByShop.getOrDefault(code, BigDecimal.ZERO);
            BigDecimal prev = prevByShop.getOrDefault(code, BigDecimal.ZERO);
            BigDecimal delta = cur.subtract(prev);
            if (delta.signum() == 0) continue;
            Map<String, Object> mover = new LinkedHashMap<>();
            mover.put("shopCode", code);
            mover.put("shopName", shopNames.getOrDefault(code, code));
            mover.put("current", cur);
            mover.put("previous", prev);
            mover.put("delta", delta);
            movers.add(mover);
        }
        movers.sort((a, b) -> {
            int cmp = ((BigDecimal) b.get("delta")).abs().compareTo(((BigDecimal) a.get("delta")).abs());
            return cmp != 0 ? cmp : String.valueOf(a.get("shopCode")).compareTo(String.valueOf(b.get("shopCode")));
        });
        result.put("shopMovers", movers.size() <= 3 ? movers : new ArrayList<>(movers.subList(0, 3)));

        // 4. 异常（前一日 + 当日，保证当日也能识别环比下降）与库存风险（近 7 天窗口）
        Map<String, Object> dayInsight = analytics.insights(target.minusDays(1), target, shopCode, batch);
        List<Map<String, Object>> anomalies = new ArrayList<>();
        for (Map<String, Object> anomaly : maps(dayInsight.get("anomalies"))) {
            if (target.toString().equals(String.valueOf(anomaly.get("date")))) anomalies.add(anomaly);
        }
        result.put("anomalies", anomalies);
        result.put("anomalyTotal", anomalies.size());

        Map<String, Object> windowInsight = analytics.insights(target.minusDays(6), target, shopCode, batch);
        Map<String, Object> stockRisks = new LinkedHashMap<>();
        Object stockObj = windowInsight.get("stockRisks");
        if (stockObj instanceof Map<?, ?> source) {
            stockRisks.putAll((Map<String, Object>) source);
        }
        // 用补货预测结果充实库存风险条目的建议补货量（同一 7 天窗口、同一已发布快照）
        Map<String, Object> forecastResult = forecast.forecast(null, shopCode, batch, target);
        Map<String, Map<String, Object>> forecastBySku = new LinkedHashMap<>();
        for (Map<String, Object> row : maps(forecastResult.get("rows"))) {
            forecastBySku.put(String.valueOf(row.get("skuCode")), row);
        }
        enrichStockRows(maps(stockRisks.get("shortage")), forecastBySku);
        enrichStockRows(maps(stockRisks.get("overstock")), forecastBySku);
        result.put("stockRisks", stockRisks);
        result.put("replenishmentWindow", Map.of("from", target.minusDays(6).toString(), "to", target.toString(), "windowDays", 7));
        return result;
    }

    private static void enrichStockRows(List<Map<String, Object>> rows, Map<String, Map<String, Object>> forecastBySku) {
        for (Map<String, Object> row : rows) {
            Map<String, Object> match = forecastBySku.get(String.valueOf(row.get("skuCode")));
            if (match == null) continue;
            row.put("suggestedQty", match.get("suggestedQty"));
            row.put("riskLevel", match.get("riskLevel"));
            row.put("packSize", match.get("packSize"));
            row.put("minOrder", match.get("minOrder"));
            row.put("leadDays", match.get("leadDays"));
            row.put("ruleSource", match.get("ruleSource"));
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        if (value instanceof List<?> list) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object item : list) if (item instanceof Map<?, ?> map) out.add((Map<String, Object>) map);
            return out;
        }
        return new ArrayList<>();
    }

    private static BigDecimal dec(Object value) {
        if (value == null) return BigDecimal.ZERO;
        if (value instanceof BigDecimal d) return d;
        if (value instanceof Number n) return new BigDecimal(n.toString());
        return new BigDecimal(value.toString().trim());
    }

    private static long num(Object value) {
        if (value == null) return 0L;
        if (value instanceof Number n) return n.longValue();
        return new BigDecimal(value.toString().trim()).longValue();
    }
}