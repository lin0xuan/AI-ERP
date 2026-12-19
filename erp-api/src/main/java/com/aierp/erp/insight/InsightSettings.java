package com.aierp.erp.insight;

import java.math.BigDecimal;
import java.util.function.Function;

/**
 * 主动经营分析的业务阈值，优先读取 sys_config，缺失或格式非法时使用默认值。
 * 调度开关与 cron 属于部署配置，放在 application 配置/环境变量中，不落数据库。
 */
public class InsightSettings {
    public static final String KEY_BRIEF_ENABLED = "insight.brief.enabled";
    public static final String KEY_ALERT_ENABLED = "insight.alert.enabled";
    public static final String KEY_SALES_DROP_PCT = "insight.alert.sales.drop.pct";
    public static final String KEY_REFUND_RATE = "insight.alert.refund.rate";
    public static final String KEY_REFUND_CRITICAL = "insight.alert.refund.critical";
    public static final String KEY_STOCK_SHORTAGE_DAYS = "insight.alert.stock.shortage.days";
    public static final String KEY_STOCK_CRITICAL_DAYS = "insight.alert.stock.critical.days";
    public static final String KEY_STOCK_OVERSTOCK_DAYS = "insight.alert.stock.overstock.days";
    public static final String KEY_REPLENISH_WINDOW = "insight.replenish.window.days";
    public static final String KEY_REPLENISH_LEAD = "insight.replenish.lead.days";
    public static final String KEY_REPLENISH_REVIEW = "insight.replenish.review.days";
    public static final String KEY_REPLENISH_SAFETY = "insight.replenish.safety.days";
    public static final String KEY_DECISION_REVIEW_DAYS = "insight.decision.review.days";
    public static final String KEY_DECISION_EXPIRE_DAYS = "insight.decision.expire.days";
    public static final String KEY_NARRATIVE_TIMEOUT_SECONDS = "insight.narrative.timeout.seconds";

    private final Function<String, String> lookup;

    public InsightSettings(Function<String, String> lookup) {
        this.lookup = lookup == null ? key -> null : lookup;
    }

    /** 测试或未接入 sys_config 时使用默认阈值。 */
    public static InsightSettings defaults() {
        return new InsightSettings(key -> null);
    }

    public boolean bool(String key, boolean fallback) {
        String value = read(key);
        if (value == null) return fallback;
        if ("true".equalsIgnoreCase(value) || "1".equals(value)) return true;
        if ("false".equalsIgnoreCase(value) || "0".equals(value)) return false;
        return fallback;
    }

    public int integer(String key, int fallback) {
        String value = read(key);
        if (value == null) return fallback;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    public BigDecimal decimal(String key, BigDecimal fallback) {
        String value = read(key);
        if (value == null) return fallback;
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private String read(String key) {
        String value;
        try {
            value = lookup.apply(key);
        } catch (RuntimeException ex) {
            return null;
        }
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public boolean briefEnabled() { return bool(KEY_BRIEF_ENABLED, true); }
    public boolean alertEnabled() { return bool(KEY_ALERT_ENABLED, true); }

    /** 净销售额环比降幅达到该百分比时触发主动预警（默认 30，与洞察规则 NET_SALES_DROP 的 <70% 边界一致）。 */
    public int salesDropPct() {
        int value = integer(KEY_SALES_DROP_PCT, 30);
        return value <= 0 || value >= 100 ? 30 : value;
    }

    /** 退款率达到该比例（小数，默认 0.20）视为高退款率。 */
    public BigDecimal refundRateWarn() {
        BigDecimal value = decimal(KEY_REFUND_RATE, new BigDecimal("0.20"));
        return value.signum() < 0 || value.compareTo(BigDecimal.ONE) > 0 ? new BigDecimal("0.20") : value;
    }

    /** 退款率达到该比例（小数，默认 0.35）视为严重高退款率并触发高优先级预警。 */
    public BigDecimal refundRateCritical() {
        BigDecimal value = decimal(KEY_REFUND_CRITICAL, new BigDecimal("0.35"));
        return value.signum() < 0 || value.compareTo(BigDecimal.ONE) > 0 ? new BigDecimal("0.35") : value;
    }

    public int stockShortageDays() { return positive(KEY_STOCK_SHORTAGE_DAYS, 7); }
    public int stockCriticalDays() { return positive(KEY_STOCK_CRITICAL_DAYS, 3); }
    public int stockOverstockDays() { return positive(KEY_STOCK_OVERSTOCK_DAYS, 60); }
    public int replenishWindowDays() { int v = positive(KEY_REPLENISH_WINDOW, 7); return Math.min(v, 90); }
    public int replenishLeadDays() { return nonNegative(KEY_REPLENISH_LEAD, 7); }
    public int replenishReviewDays() { return nonNegative(KEY_REPLENISH_REVIEW, 7); }
    public int replenishSafetyDays() { return nonNegative(KEY_REPLENISH_SAFETY, 3); }
    public int decisionReviewDays() { return positive(KEY_DECISION_REVIEW_DAYS, 7); }
    public int decisionExpireDays() { return positive(KEY_DECISION_EXPIRE_DAYS, 14); }
    public int narrativeTimeoutSeconds() { int v = positive(KEY_NARRATIVE_TIMEOUT_SECONDS, 20); return Math.min(v, 120); }

    private int positive(String key, int fallback) {
        int value = integer(key, fallback);
        return value <= 0 ? fallback : value;
    }

    private int nonNegative(String key, int fallback) {
        int value = integer(key, fallback);
        return value < 0 ? fallback : value;
    }
}