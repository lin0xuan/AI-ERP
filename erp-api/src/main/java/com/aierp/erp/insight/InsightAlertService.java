package com.aierp.erp.insight;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 主动预警决策：根据简报中的规则异常与库存风险，决定是否发布通知，并通过持久化去重键保证
 * 同一事件（类型 + 日期 + 对象 + 店铺）无论重复生成、并发触发还是应用重启都只推送一次。
 */
@Service
public class InsightAlertService {
    private final InsightStore store;
    private final AlertPublisher publisher;
    private final InsightSettings settings;
    private final Clock clock;

    public InsightAlertService(InsightStore store, AlertPublisher publisher, InsightSettings settings, Clock clock) {
        this.store = store;
        this.publisher = publisher;
        this.settings = settings;
        this.clock = clock;
    }

    /** 发布与某份简报相关的通知，返回本次实际新发布的通知条数。 */
    public int publishForBrief(Map<String, Object> brief) {
        if (!settings.alertEnabled()) return 0;
        String date = str(brief.get("date"));
        String shop = str(brief.get("shop"));
        String batch = str(brief.get("batchId"));
        String link = "/insight/brief?date=" + date + (shop.isBlank() ? "" : "&shop=" + URLEncoder.encode(shop, StandardCharsets.UTF_8));
        long now = clock.millis();
        int published = 0;

        Map<String, Object> metrics = map(brief.get("metrics"));
        String briefKey = "brief:" + date + ":" + batch + ":" + shop;
        if (store.claimAlert(briefKey, now)) {
            String title = "经营简报已生成：" + date + (shop.isBlank() ? "" : "（" + shop + "）");
            String content = "净销售额 " + plain(metrics.get("netSales")) + " 元，支付金额 " + plain(metrics.get("paidAmount"))
                    + " 元，退款率 " + pct(metrics.get("refundRate")) + "；规则引擎识别异常 " + brief.get("anomalyTotal")
                    + " 条。点击查看完整简报。";
            publisher.publish("business_brief", "low", title, content, link, false);
            published++;
        }

        Map<String, String> attributionByType = new LinkedHashMap<>();
        for (Object item : list(brief.get("attributions"))) {
            Map<String, Object> attribution = asMap(item);
            attributionByType.put(str(attribution.get("type")), str(attribution.get("conclusion")));
        }

        for (Object item : list(brief.get("anomalies"))) {
            Map<String, Object> anomaly = asMap(item);
            String type = str(anomaly.get("type"));
            if (!alertWorthy(type, anomaly)) continue;
            String dedupeKey = "anomaly:" + type + ":" + date + ":" + shop;
            if (!store.claimAlert(dedupeKey, now)) continue;
            String title = "销售异常：" + anomaly.get("title") + "（" + date + "）";
            String content = str(anomaly.get("message")) + "。";
            String conclusion = attributionByType.get(type);
            if (conclusion != null && !conclusion.isBlank()) content += "归因：" + conclusion;
            content += " 点击查看完整简报与建议。";
            publisher.publish("sales_anomaly", "high", title, content, link, true);
            published++;
        }

        Map<String, Object> stock = map(brief.get("stockRisks"));
        for (Object item : list(stock.get("shortage"))) {
            Map<String, Object> row = asMap(item);
            String riskLevel = str(row.get("riskLevel"));
            if (!"HIGH".equals(riskLevel)) continue;
            String sku = str(row.get("skuCode"));
            String dedupeKey = "stock:" + sku + ":" + date + ":" + shop;
            if (!store.claimAlert(dedupeKey, now)) continue;
            String title = "库存预警：SKU " + sku + " 预计可售 " + plain(row.get("daysOfStock")) + " 天";
            StringBuilder content = new StringBuilder();
            content.append("可用库存 ").append(plain(row.get("availableStock"))).append(" 件，日均销量 ")
                    .append(plain(row.get("avgDailySales"))).append(" 件，预计可售 ").append(plain(row.get("daysOfStock")))
                    .append(" 天（风险 HIGH）");
            if (row.get("suggestedQty") != null) content.append("，建议补货 ").append(plain(row.get("suggestedQty"))).append(" 件");
            content.append("。点击查看库存风险与补货建议。");
            publisher.publish("stock_forecast_alert", "high", title, content.toString(), link, true);
            published++;
        }
        return published;
    }

    private boolean alertWorthy(String type, Map<String, Object> anomaly) {
        String severity = str(anomaly.get("severity"));
        return switch (type) {
            case "NET_SALES_NEGATIVE" -> true;
            case "REFUND_RATE_HIGH" -> {
                BigDecimal rate = anomaly.get("value") == null ? null : dec(anomaly.get("value"));
                yield "HIGH".equals(severity) || (rate != null && rate.compareTo(settings.refundRateCritical()) >= 0);
            }
            case "NET_SALES_DROP" -> {
                BigDecimal changeRate = anomaly.get("changeRate") == null ? null : dec(anomaly.get("changeRate"));
                if (changeRate == null) yield false;
                BigDecimal dropPct = changeRate.abs().multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP);
                yield dropPct.compareTo(BigDecimal.valueOf(settings.salesDropPct())) >= 0;
            }
            default -> false;
        };
    }

    private static String plain(Object value) {
        if (value == null) return "无";
        if (value instanceof BigDecimal d) return d.toPlainString();
        return String.valueOf(value);
    }

    private static String pct(Object value) {
        if (value == null) return "无";
        BigDecimal ratio = value instanceof BigDecimal d ? d : new BigDecimal(value.toString());
        return ratio.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP).toPlainString() + "%";
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static BigDecimal dec(Object value) {
        if (value instanceof BigDecimal d) return d;
        return new BigDecimal(value.toString());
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