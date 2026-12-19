package com.aierp.erp.insight;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 简报叙事层：优先调用默认大模型把结构化简报讲清楚；无模型、超时、输出为空或出现无法回溯到输入的数字时，
 * 自动降级为确定性规则模板。模型只负责表达，不参与任何指标计算。
 */
@Service
public class BriefNarrativeService {
    public static final String MODE_AI = "ai";
    public static final String MODE_TEMPLATE = "rule-template";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FALLBACK = "FALLBACK";

    static final String SYSTEM_PROMPT = """
            你是 AI ERP 的经营简报助手。请只根据用户提供的“经营简报输入”写一份简洁的中文经营简报，分为四段，每段分别以【经营概览】【异常与归因】【行动建议】【风险与数据质量】开头。
            硬性要求：
            1. 只能引用输入中已经出现的数字，禁止计算、换算或编造任何新数字（包括百分比、金额、天数、序号）；不要使用“1.”“2.”等数字编号或 Markdown 列表。
            2. 金额、百分比、天数保持输入中的写法与单位（例如 12.50%、12345.60 元、3.5 天）。
            3. 只描述已发生的事实与规则结论，不预测未来，不承诺效果，不提及利润、成本、毛利、利润率等输入未提供的指标。
            4. 输入没有异常时明确写“未识别到异常”，不得虚构原因。
            5. 输出纯文本，不使用表格、加粗、代码块或标题符号，总长度控制在 300 到 600 字。
            """;

    private static final Pattern NUMBER = Pattern.compile("(\\d+(?:\\.\\d+)?)(%)?");
    private static final Pattern LIST_MARKER = Pattern.compile("(?m)^\\s*\\d+\\s*[.、)）]\\s*");

    private final NarrativeGenerator generator;
    private final InsightSettings settings;

    public BriefNarrativeService(NarrativeGenerator generator, InsightSettings settings) {
        this.generator = generator;
        this.settings = settings;
    }

    public record Narrative(String text, String adviceMode, String status, String model, long elapsedMs, String fallbackReason) {}

    public Narrative narrate(Map<String, Object> brief) {
        String digest = buildDigest(brief);
        long start = System.nanoTime();
        try {
            NarrativeGenerator.Generated generated = generator.generate(SYSTEM_PROMPT, digest,
                    Duration.ofSeconds(settings.narrativeTimeoutSeconds()));
            long elapsed = elapsedMs(start);
            if (generated == null || generated.text() == null || generated.text().isBlank()) {
                return fallback(brief, elapsed, "AI返回空内容", generated == null ? null : generated.model());
            }
            List<String> badNumbers = findUnverifiableNumbers(generated.text(), digest);
            if (!badNumbers.isEmpty()) {
                return fallback(brief, elapsed,
                        "AI输出包含不可回溯数字：" + String.join("、", badNumbers.subList(0, Math.min(3, badNumbers.size()))),
                        generated.model());
            }
            return new Narrative(generated.text().trim(), MODE_AI, STATUS_SUCCESS, generated.model(), elapsed, null);
        } catch (Exception ex) {
            long elapsed = elapsedMs(start);
            return fallback(brief, elapsed, classify(ex), null);
        }
    }

    private Narrative fallback(Map<String, Object> brief, long elapsed, String reason, String model) {
        return new Narrative(template(brief), MODE_TEMPLATE, STATUS_FALLBACK, model, elapsed, reason);
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private static String classify(Exception ex) {
        if (ex instanceof TimeoutException) return "AI调用超时";
        String message = ex.getMessage();
        if (ex instanceof IllegalStateException && message != null && message.contains("未配置默认AI模型")) {
            return "未配置默认AI模型";
        }
        String simple = ex.getClass().getSimpleName();
        return "AI调用失败：" + simple + (message == null || message.isBlank() ? "" : "（" + message + "）");
    }

    // ---------------- 输入摘要（也是数字白名单来源） ----------------

    public static String buildDigest(Map<String, Object> brief) {
        Map<String, Object> metrics = map(brief.get("metrics"));
        StringBuilder out = new StringBuilder();
        out.append("经营简报输入（仅可引用以下数字与结论）：\n");
        out.append("日期：").append(str(brief.get("date"))).append("（Asia/Shanghai），口径：").append(str(brief.get("metricVersion")))
                .append("，快照批次：").append(str(brief.get("batchId"))).append("\n");
        String shop = str(brief.get("shop"));
        out.append("店铺范围：").append(shop.isBlank() ? "全部店铺" : shop).append("\n");
        out.append("核心指标：支付金额 ").append(plain(metrics.get("paidAmount"))).append(" 元；成功退款 ").append(plain(metrics.get("refundAmount")))
                .append(" 元；净销售额 ").append(plain(metrics.get("netSales"))).append(" 元；支付订单数 ").append(plain(metrics.get("paidOrders")))
                .append(" 单；客单价 ").append(metrics.get("avgOrderValue") == null ? "无" : plain(metrics.get("avgOrderValue")) + " 元/单")
                .append("；退款率 ").append(pct(metrics.get("refundRate"))).append("。\n");

        Map<String, Object> dod = map(brief.get("dayOverDay"));
        Map<String, Object> comparison = map(dod.get("comparison"));
        if (!comparison.isEmpty()) {
            out.append("日环比（基期 ").append(str(dod.get("previousDate"))).append("）：");
            List<String> parts = new ArrayList<>();
            for (Object item : list(comparison.get("changes"))) {
                Map<String, Object> change = asMap(item);
                String metric = str(change.get("metric"));
                String label = str(change.get("label"));
                if (!Set.of("paidAmount", "refundAmount", "netSales", "paidOrders", "refundRate", "avgOrderValue").contains(metric)) continue;
                if ("refundRate".equals(metric)) {
                    parts.add(label + " " + pct(change.get("previous")) + " → " + pct(change.get("current")));
                } else {
                    parts.add(label + " " + plain(change.get("previous")) + " → " + plain(change.get("current"))
                            + "（" + rateText(change.get("changeRate")) + "）");
                }
            }
            out.append(String.join("；", parts)).append("。\n");
        }

        Map<String, Object> vs7 = map(brief.get("vsPrev7Days"));
        if (!vs7.isEmpty()) {
            out.append("近7日对比：当日净销售额 ").append(plain(metrics.get("netSales"))).append(" 元；前 7 日（")
                    .append(str(vs7.get("previous7From"))).append(" 至 ").append(str(vs7.get("previous7To")))
                    .append("）净销售额合计 ").append(plain(vs7.get("previous7NetSales"))).append(" 元，日均 ")
                    .append(plain(vs7.get("previous7AvgNetSales"))).append(" 元；当日较前 7 日日均变化 ")
                    .append(rateText(vs7.get("netSalesChangeRate"))).append("。\n");
        }

        List<Object> topShops = list(brief.get("topShops"));
        if (!topShops.isEmpty()) {
            out.append("店铺净销售额前 5：");
            List<String> parts = new ArrayList<>();
            int index = 1;
            for (Object item : topShops) {
                Map<String, Object> row = asMap(item);
                parts.add(index + ") " + str(row.get("shopName")) + " 净销售额 " + plain(row.get("netSales")) + " 元（支付 "
                        + plain(row.get("paidAmount")) + " 元、成功退款 " + plain(row.get("refundAmount")) + " 元、退款率 "
                        + pct(row.get("refundRate")) + "）");
                index++;
            }
            out.append(String.join("；", parts)).append("。\n");
        }
        List<Object> movers = list(brief.get("shopMovers"));
        if (!movers.isEmpty()) {
            out.append("店铺净销售额变化：");
            List<String> parts = new ArrayList<>();
            for (Object item : movers) {
                Map<String, Object> row = asMap(item);
                BigDecimal delta = dec(row.get("delta"));
                parts.add(str(row.get("shopName")) + " 当期 " + plain(row.get("current")) + " 元、基期 " + plain(row.get("previous"))
                        + " 元，变化 " + (delta.signum() >= 0 ? "+" : "") + delta.toPlainString() + " 元");
            }
            out.append(String.join("；", parts)).append("。\n");
        }

        List<Object> anomalies = list(brief.get("anomalies"));
        out.append("规则引擎识别的异常（共 ").append(anomalies.size()).append(" 条）：");
        if (anomalies.isEmpty()) {
            out.append("未识别到异常。\n");
        } else {
            List<String> parts = new ArrayList<>();
            for (Object item : anomalies) {
                Map<String, Object> anomaly = asMap(item);
                parts.add("[" + str(anomaly.get("severity")) + "] " + str(anomaly.get("title")) + "：" + str(anomaly.get("message")));
            }
            out.append(String.join("；", parts)).append("。\n");
        }

        List<Object> attributions = list(brief.get("attributions"));
        if (!attributions.isEmpty()) {
            out.append("异常归因（规则引擎，Δ净销售额 = Δ支付金额 − Δ成功退款）：\n");
            for (Object item : attributions) {
                Map<String, Object> attribution = asMap(item);
                out.append("- ").append(str(attribution.get("type"))).append("：").append(str(attribution.get("conclusion"))).append("\n");
                List<String> drivers = topDriversText(attribution.get("drivers"));
                if (!drivers.isEmpty()) out.append("  主要驱动：").append(String.join("；", drivers)).append("。\n");
            }
        }

        Map<String, Object> stock = map(brief.get("stockRisks"));
        List<Object> shortage = list(stock.get("shortage"));
        List<Object> overstock = list(stock.get("overstock"));
        out.append("库存风险（近 7 天窗口）：\n");
        if (shortage.isEmpty() && overstock.isEmpty()) {
            out.append("- 未识别到缺货或积压风险。\n");
        } else {
            for (Object item : shortage) {
                Map<String, Object> row = asMap(item);
                out.append("- 缺货：SKU ").append(str(row.get("skuCode"))).append("，可用库存 ").append(plain(row.get("availableStock")))
                        .append(" 件，日均销量 ").append(plain(row.get("avgDailySales"))).append(" 件，预计可售 ")
                        .append(plain(row.get("daysOfStock"))).append(" 天（风险 ").append(stockRisk(row)).append("）");
                if (row.get("suggestedQty") != null) out.append("，建议补货 ").append(plain(row.get("suggestedQty"))).append(" 件");
                out.append("。\n");
            }
            for (Object item : overstock) {
                Map<String, Object> row = asMap(item);
                out.append("- 积压：SKU ").append(str(row.get("skuCode"))).append("，可用库存 ").append(plain(row.get("availableStock")))
                        .append(" 件，预计可售 ").append(plain(row.get("daysOfStock"))).append(" 天（风险 ").append(stockRisk(row))
                        .append("），建议暂停补货并评估促销或调拨。\n");
            }
        }

        List<Object> suggestions = list(brief.get("suggestions"));
        out.append("规则建议：");
        if (suggestions.isEmpty()) {
            out.append("暂无需要采纳的行动项。\n");
        } else {
            List<String> parts = new ArrayList<>();
            for (Object item : suggestions) parts.add(str(asMap(item).get("suggestedAction")));
            out.append(String.join("；", parts)).append("。\n");
        }

        Map<String, Object> dq = map(brief.get("dataQuality"));
        out.append("数据质量：已发布快照批次 ").append(str(brief.get("batchId"))).append("，隔离行 ").append(plain(dq.get("excludedRows")))
                .append(" 条，快照质量问题 ").append(dq.get("issueCount") == null ? "无" : plain(dq.get("issueCount"))).append(" 个。\n");
        out.append("口径限制：不包含利润、成本或毛利；库存为快照值；补货建议为只读建议，不会创建采购单。\n");
        return out.toString();
    }

    private static List<String> topDriversText(Object driversObj) {
        List<String> parts = new ArrayList<>();
        for (Object item : list(driversObj)) {
            Map<String, Object> driver = asMap(item);
            BigDecimal delta = dec(driver.get("delta"));
            if (delta.signum() == 0) continue;
            String dim = "shop".equals(str(driver.get("dimension"))) ? "店铺" : "SKU";
            StringBuilder part = new StringBuilder();
            part.append(dim).append(" ").append(str(driver.get("name"))).append(" 净销售额 ")
                    .append(plain(driver.get("current"))).append(" 元（基期 ").append(plain(driver.get("previous"))).append(" 元，")
                    .append(delta.signum() > 0 ? "增加 " : "减少 ").append(delta.abs().toPlainString()).append(" 元");
            if (driver.get("contributionPct") != null) part.append("，贡献度 ").append(rateText(driver.get("contributionPct")));
            part.append("）");
            parts.add(part.toString());
            if (parts.size() >= 3) break;
        }
        return parts;
    }

    private static String stockRisk(Map<String, Object> row) {
        Object risk = row.get("riskLevel");
        if (risk != null) return str(risk);
        Object severity = row.get("severity");
        if (severity != null && !"INFO".equals(str(severity))) return str(severity);
        return "OVERSTOCK".equals(str(severity)) ? "OVERSTOCK" : "WARN";
    }

    // ---------------- 确定性模板 ----------------

    public static String template(Map<String, Object> brief) {
        Map<String, Object> metrics = map(brief.get("metrics"));
        List<Object> anomalies = list(brief.get("anomalies"));
        List<Object> attributions = list(brief.get("attributions"));
        Map<String, String> attributionByType = new LinkedHashMap<>();
        for (Object item : attributions) {
            Map<String, Object> attribution = asMap(item);
            attributionByType.put(str(attribution.get("type")), str(attribution.get("conclusion")));
        }
        Map<String, Object> dod = map(brief.get("dayOverDay"));
        Map<String, Object> comparison = map(dod.get("comparison"));
        Map<String, Object> vs7 = map(brief.get("vsPrev7Days"));
        Map<String, Object> stock = map(brief.get("stockRisks"));
        Map<String, Object> dq = map(brief.get("dataQuality"));
        String shop = str(brief.get("shop"));

        StringBuilder out = new StringBuilder();
        out.append("【经营概览】\n");
        out.append(str(brief.get("date"))).append("（").append(shop.isBlank() ? "全部店铺" : "店铺 " + shop).append("）净销售额 ")
                .append(plain(metrics.get("netSales"))).append(" 元，其中支付金额 ").append(plain(metrics.get("paidAmount")))
                .append(" 元、成功退款 ").append(plain(metrics.get("refundAmount"))).append(" 元；支付订单 ")
                .append(plain(metrics.get("paidOrders"))).append(" 单，客单价 ")
                .append(metrics.get("avgOrderValue") == null ? "无" : plain(metrics.get("avgOrderValue")) + " 元/单")
                .append("，退款率 ").append(pct(metrics.get("refundRate"))).append("。");
        Map<String, Object> netChange = changeOf(comparison, "netSales");
        Map<String, Object> paidChange = changeOf(comparison, "paidAmount");
        if (!netChange.isEmpty()) {
            out.append("较前一日（").append(str(dod.get("previousDate"))).append("，净销售额 ").append(plain(netChange.get("previous")))
                    .append(" 元），当日净销售额较前一日变化 ").append(rateText(netChange.get("changeRate")))
                    .append("，支付金额较前一日变化 ").append(rateText(paidChange.get("changeRate"))).append("。");
        }
        if (!vs7.isEmpty()) {
            out.append("前 7 日日均净销售额 ").append(plain(vs7.get("previous7AvgNetSales"))).append(" 元，当日较其 ")
                    .append(rateText(vs7.get("netSalesChangeRate"))).append("。");
        }
        out.append("\n\n");

        out.append("【异常与归因】\n");
        if (anomalies.isEmpty()) {
            out.append("规则引擎当日未识别到异常，暂无需要归因的变化。\n\n");
        } else {
            for (Object item : anomalies) {
                Map<String, Object> anomaly = asMap(item);
                out.append("• ").append(str(anomaly.get("title"))).append("（").append(str(anomaly.get("severity"))).append("）：")
                        .append(str(anomaly.get("message"))).append("。");
                String conclusion = attributionByType.get(str(anomaly.get("type")));
                if (conclusion != null && !conclusion.isBlank()) out.append("归因：").append(conclusion);
                out.append("\n");
            }
            out.append("\n");
        }

        out.append("【行动建议】\n");
        List<String> advice = new ArrayList<>();
        for (Object item : anomalies) {
            Map<String, Object> anomaly = asMap(item);
            String type = str(anomaly.get("type"));
            if ("NET_SALES_DROP".equals(type)) {
                advice.add("净销售额环比明显下降：结合上方归因核对支付金额减少与退款增加的来源，优先处理贡献度最高的店铺或 SKU。");
            } else if ("REFUND_RATE_HIGH".equals(type) || "NET_SALES_NEGATIVE".equals(type)) {
                advice.add("核查高退款率或净销售额为负涉及的成功退款订单与对应 SKU，确认是否存在集中退款、重复退款或商品质量问题。");
            }
        }
        for (Object item : list(stock.get("shortage"))) {
            Map<String, Object> row = asMap(item);
            advice.add("SKU " + str(row.get("skuCode")) + " 可用库存 " + plain(row.get("availableStock")) + " 件、预计可售 "
                    + plain(row.get("daysOfStock")) + " 天（风险 " + stockRisk(row) + "），"
                    + (row.get("suggestedQty") == null ? "建议尽快补货并核对在途采购。"
                    : "建议补货 " + plain(row.get("suggestedQty")) + " 件，并核对在途采购。"));
        }
        for (Object item : list(stock.get("overstock"))) {
            Map<String, Object> row = asMap(item);
            advice.add("SKU " + str(row.get("skuCode")) + " 可用库存 " + plain(row.get("availableStock")) + " 件、预计可售 "
                    + plain(row.get("daysOfStock")) + " 天（积压），建议暂停补货并评估促销或调拨消化。");
        }
        if (advice.isEmpty()) {
            out.append("暂无紧急行动项，保持日常监控。\n\n");
        } else {
            for (String line : advice) out.append("• ").append(line).append("\n");
            out.append("\n");
        }

        out.append("【风险与数据质量】\n");
        out.append("快照批次 ").append(str(brief.get("batchId"))).append("（口径 ").append(str(brief.get("metricVersion")))
                .append("），隔离行 ").append(plain(dq.get("excludedRows"))).append(" 条，快照质量问题 ")
                .append(dq.get("issueCount") == null ? "无" : plain(dq.get("issueCount"))).append(" 个；库存风险取近 7 天窗口。");
        out.append("本简报中的数字均来自已发布快照的确定性计算与规则结论，不包含利润、成本或毛利，也不构成经营承诺。");
        return out.toString();
    }

    private static Map<String, Object> changeOf(Map<String, Object> comparison, String metric) {
        for (Object item : list(comparison.get("changes"))) {
            Map<String, Object> change = asMap(item);
            if (metric.equals(str(change.get("metric")))) return change;
        }
        return Map.of();
    }

    // ---------------- 数字白名单校验 ----------------

    /** 从输入摘要中提取允许出现的数字集合（百分比同时允许其小数形式，如 12.50% 允许 0.125）。 */
    static Set<String> allowedNumbers(String source) {
        Set<String> allowed = new HashSet<>();
        Matcher matcher = NUMBER.matcher(source.replace(",", ""));
        while (matcher.find()) {
            BigDecimal value = new BigDecimal(matcher.group(1));
            allowed.add(normalize(value));
            if ("%".equals(matcher.group(2))) {
                allowed.add(normalize(value.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP)));
            }
        }
        return allowed;
    }

    /** 返回 AI 输出中无法回溯到输入摘要的数字；为空表示校验通过。 */
    public static List<String> findUnverifiableNumbers(String text, String source) {
        Set<String> allowed = allowedNumbers(source);
        String cleaned = text.replace(",", "");
        cleaned = LIST_MARKER.matcher(cleaned).replaceAll("");
        Matcher matcher = Pattern.compile("\\d+(?:\\.\\d+)?").matcher(cleaned);
        Set<String> bad = new LinkedHashSet<>();
        while (matcher.find()) {
            String token = matcher.group();
            if (!allowed.contains(normalize(new BigDecimal(token)))) bad.add(token);
        }
        return new ArrayList<>(bad);
    }

    private static String normalize(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        if (stripped.scale() < 0) stripped = stripped.setScale(0);
        return stripped.toPlainString();
    }

    // ---------------- 格式化与取值 ----------------

    private static String plain(Object value) {
        if (value == null) return "无";
        if (value instanceof BigDecimal d) return d.toPlainString();
        return String.valueOf(value);
    }

    private static String pct(Object value) {
        if (value == null) return "无";
        BigDecimal ratio = dec(value);
        return ratio.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP).toPlainString() + "%";
    }

    private static String rateText(Object value) {
        if (value == null) return "无法计算（基期为 0）";
        BigDecimal ratio = dec(value);
        BigDecimal percent = ratio.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP);
        return (percent.signum() > 0 ? "+" : "") + percent.toPlainString() + "%";
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static BigDecimal dec(Object value) {
        if (value == null) return BigDecimal.ZERO;
        if (value instanceof BigDecimal d) return d;
        if (value instanceof Number n) return new BigDecimal(n.toString());
        return new BigDecimal(value.toString().trim());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static List<Object> list(Object value) {
        return value instanceof List<?> l ? new ArrayList<>(l) : List.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }
}