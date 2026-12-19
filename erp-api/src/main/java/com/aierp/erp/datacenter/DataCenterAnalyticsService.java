package com.aierp.erp.datacenter;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

/**
 * 数据中台分析层：趋势、周期对比、店铺拆解、确定性异常识别与库存风险建议。
 * 所有金额口径与 {@link DataCenterService#metrics} 保持一致（支付批次口径、Asia/Shanghai 自然日）。
 */
@Service
public class DataCenterAnalyticsService {
    private static final BigDecimal HIGH_REFUND_RATE = new BigDecimal("0.20");
    private static final BigDecimal CRITICAL_REFUND_RATE = new BigDecimal("0.35");
    private static final BigDecimal SALES_DROP_BOUNDARY = new BigDecimal("0.70");
    private static final BigDecimal SHORTAGE_DAYS = new BigDecimal("7");
    private static final BigDecimal CRITICAL_SHORTAGE_DAYS = new BigDecimal("3");
    private static final BigDecimal OVERSTOCK_DAYS = new BigDecimal("60");

    private final JdbcTemplate jdbc;
    private final DataCenterService service;

    public DataCenterAnalyticsService(JdbcTemplate jdbc, DataCenterService service) {
        this.jdbc = jdbc;
        this.service = service;
    }

    public Map<String, Object> trend(LocalDate from, LocalDate to, String granularity, String shop, String requested) {
        DataCenterService.validateRange(from, to);
        String unit = granularity == null || granularity.isBlank() ? "day" : granularity.trim().toLowerCase(Locale.ROOT);
        if (!Set.of("day", "week", "month").contains(unit)) {
            throw new IllegalArgumentException("粒度仅支持 day / week / month");
        }
        String batch = service.publishedBatch(requested);
        Map<String, Object> current = service.metrics(from, to, shop, batch);
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        LocalDate previousFrom = from.minusDays(days);
        LocalDate previousTo = from.minusDays(1);
        Map<String, Object> previous = service.metrics(previousFrom, previousTo, shop, batch);

        Map<String, Object> currentSummary = summary(current);
        Map<String, Object> previousSummary = summary(previous);
        List<Map<String, Object>> series = buildSeries(from, to, unit, shop, batch);

        Map<String, Object> comparison = new LinkedHashMap<>();
        comparison.put("previousFrom", previousFrom.toString());
        comparison.put("previousTo", previousTo.toString());
        comparison.put("current", currentSummary);
        comparison.put("previous", previousSummary);
        comparison.put("changes", changes(currentSummary, previousSummary));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchId", batch);
        result.put("metricVersion", DataCenterService.VERSION);
        result.put("timezone", DataCenterService.ZONE.toString());
        result.put("from", from.toString());
        result.put("to", to.toString());
        result.put("shop", shop == null ? "" : shop);
        result.put("currency", "CNY");
        result.put("granularity", unit);
        result.put("summary", currentSummary);
        result.put("comparison", comparison);
        result.put("series", series);
        result.put("snapshot", current.get("snapshot"));
        result.put("excludedRows", current.get("excludedRows"));
        result.put("notes", List.of(
                "金额单位为元（CNY），按支付日期归属；refundRate=成功退款/支付金额，changeRate=(本期-上期)/上期，均为小数（0.25 表示 25%）。",
                "对比基期为上一个等长自然日区间；库存为快照值，不参与时间趋势。",
                "趋势桶按 Asia/Shanghai 自然日划分：week 以周一为起点，month 以自然月为桶；区间首尾桶只覆盖查询范围内日期。"));
        return result;
    }

    public Map<String, Object> breakdown(LocalDate from, LocalDate to, String dimension, String sortBy, int limit, String shop, String requested) {
        DataCenterService.validateRange(from, to);
        String dim = dimension == null || dimension.isBlank() ? "shop" : dimension.trim().toLowerCase(Locale.ROOT);
        if (!"shop".equals(dim)) {
            throw new IllegalArgumentException("拆解维度仅支持 shop（统一店铺编码）");
        }
        String sort = sortBy == null || sortBy.isBlank() ? "netSales" : sortBy.trim();
        if (!Set.of("netSales", "paidAmount", "refundAmount", "paidOrders", "refundRate", "avgOrderValue").contains(sort)) {
            throw new IllegalArgumentException("排序指标仅支持 netSales / paidAmount / refundAmount / paidOrders / refundRate / avgOrderValue");
        }
        int limitValue = limit <= 0 ? 10 : Math.min(limit, 50);
        String batch = service.publishedBatch(requested);
        Map<String, Object> check = service.metrics(from, to, shop, batch);

        long start = from.atStartOfDay(DataCenterService.ZONE).toEpochSecond();
        long end = to.plusDays(1).atStartOfDay(DataCenterService.ZONE).toEpochSecond();
        String filter = " AND o.event_time>=? AND o.event_time<?";
        List<Object> args = new ArrayList<>(List.of(batch, start, end));
        if (shop != null && !shop.isBlank()) {
            filter += " AND o.shop_code=?";
            args.add(shop);
        }

        Map<String, ShopAgg> byShop = new LinkedHashMap<>();
        String paidSql = "SELECT o.shop_code AS shop_code, COUNT(*) AS orders, COALESCE(SUM(o.amount_minor),0) AS paid "
                + "FROM dc_fact o WHERE o.batch_id=? AND o.kind='order' AND o.eligible=1" + filter + " GROUP BY o.shop_code";
        for (Map<String, Object> row : jdbc.queryForList(paidSql, args.toArray())) {
            String code = text(row.get("shop_code"));
            if (code.isBlank()) continue;
            ShopAgg agg = byShop.computeIfAbsent(code, ShopAgg::new);
            agg.orders = number(row.get("orders"));
            agg.paid = decimal(row.get("paid"));
        }
        String refundSql = "SELECT o.shop_code AS shop_code, COALESCE(SUM(r.amount_minor),0) AS refund "
                + "FROM dc_fact o JOIN dc_fact r ON r.batch_id=o.batch_id AND r.kind='refund' AND r.eligible=1 AND " + service.exactKeyEquals("r.parent_key", "o.source_key") + " "
                + "WHERE o.batch_id=? AND o.kind='order' AND o.eligible=1" + filter + " GROUP BY o.shop_code";
        for (Map<String, Object> row : jdbc.queryForList(refundSql, args.toArray())) {
            String code = text(row.get("shop_code"));
            if (code.isBlank()) continue;
            ShopAgg agg = byShop.computeIfAbsent(code, ShopAgg::new);
            agg.refund = decimal(row.get("refund"));
        }

        Map<String, String> names = shopNames();
        List<ShopAgg> sorted = new ArrayList<>(byShop.values());
        sorted.sort((a, b) -> {
            BigDecimal av = a.sortValue(sort), bv = b.sortValue(sort);
            int cmp;
            if (av == null && bv == null) cmp = 0;
            else if (av == null) cmp = 1;
            else if (bv == null) cmp = -1;
            else cmp = bv.compareTo(av);
            return cmp != 0 ? cmp : a.code.compareTo(b.code);
        });
        List<Map<String, Object>> rows = new ArrayList<>();
        int rank = 1;
        for (ShopAgg agg : sorted) {
            if (rows.size() >= limitValue) break;
            BigDecimal paid = agg.paid.movePointLeft(2);
            BigDecimal refund = agg.refund.movePointLeft(2);
            BigDecimal net = agg.paid.subtract(agg.refund).movePointLeft(2);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rank", rank++);
            row.put("shopCode", agg.code);
            row.put("shopName", names.getOrDefault(agg.code, agg.code));
            row.put("paidOrders", agg.orders);
            row.put("paidAmount", paid);
            row.put("refundAmount", refund);
            row.put("netSales", net);
            row.put("refundRate", rate(refund, paid));
            row.put("avgOrderValue", agg.orders == 0 ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                    : paid.divide(BigDecimal.valueOf(agg.orders), 2, RoundingMode.HALF_UP));
            rows.add(row);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchId", batch);
        result.put("metricVersion", DataCenterService.VERSION);
        result.put("timezone", DataCenterService.ZONE.toString());
        result.put("from", from.toString());
        result.put("to", to.toString());
        result.put("shop", shop == null ? "" : shop);
        result.put("currency", "CNY");
        result.put("dimension", dim);
        result.put("sortBy", sort);
        result.put("limit", limitValue);
        result.put("rows", rows);
        result.put("snapshot", check.get("snapshot"));
        result.put("excludedRows", check.get("excludedRows"));
        result.put("notes", List.of("店铺按统一店铺编码（dc_mapping 映射）拆解；退款归属原订单支付日期；只统计有支付订单或退款的店铺。"));
        return result;
    }

    public Map<String, Object> insights(LocalDate from, LocalDate to, String shop, String requested) {
        DataCenterService.validateRange(from, to);
        String batch = service.publishedBatch(requested);
        Map<String, Object> trend = trend(from, to, "day", shop, batch);
        Map<String, Object> breakdown = breakdown(from, to, "shop", "netSales", 5, shop, batch);
        List<Map<String, Object>> series = maps(trend.get("series"));

        List<Map<String, Object>> anomalies = new ArrayList<>();
        BigDecimal previousNet = null;
        int anomalyTotal = 0;
        for (Map<String, Object> point : series) {
            String date = String.valueOf(point.get("bucket"));
            BigDecimal paid = decimal(point.get("paidAmount"));
            BigDecimal refund = decimal(point.get("refundAmount"));
            BigDecimal net = decimal(point.get("netSales"));
            BigDecimal rate = point.get("refundRate") == null ? null : decimal(point.get("refundRate"));
            if (net.signum() < 0) {
                Map<String, Object> item = anomaly(date, "NET_SALES_NEGATIVE", "HIGH", "净销售额为负", "netSales", net, null, null);
                item.put("message", "当日成功退款超过支付金额，净销售额为 " + net + " 元");
                anomalies.add(item);
                anomalyTotal++;
            }
            if (paid.signum() > 0 && rate != null && rate.compareTo(HIGH_REFUND_RATE) >= 0) {
                String severity = rate.compareTo(CRITICAL_REFUND_RATE) >= 0 ? "HIGH" : "WARN";
                Map<String, Object> item = anomaly(date, "REFUND_RATE_HIGH", severity, "退款率偏高", "refundRate", rate, null, rate);
                item.put("message", "当日退款率 " + percent(rate) + "，支付金额 " + paid + " 元，成功退款 " + refund + " 元");
                anomalies.add(item);
                anomalyTotal++;
            }
            if (previousNet != null && previousNet.signum() > 0 && net.compareTo(previousNet.multiply(SALES_DROP_BOUNDARY)) < 0) {
                BigDecimal change = net.subtract(previousNet).divide(previousNet, 4, RoundingMode.HALF_UP);
                Map<String, Object> item = anomaly(date, "NET_SALES_DROP", "WARN", "净销售额环比明显下降", "netSales", net, previousNet, change);
                item.put("message", "净销售额较前一日下降 " + percent(change.abs()) + "（前一日 " + previousNet + " 元，当日 " + net + " 元）");
                anomalies.add(item);
                anomalyTotal++;
            }
            previousNet = net;
        }

        Map<String, Object> stock = stockRisks(batch, from, to, shop);
        List<String> recommendations = new ArrayList<>();
        Set<String> anomalyTypes = new HashSet<>();
        for (Map<String, Object> item : anomalies) anomalyTypes.add(String.valueOf(item.get("type")));
        if (anomalyTypes.contains("NET_SALES_NEGATIVE") || anomalyTypes.contains("REFUND_RATE_HIGH")) {
            recommendations.add("核查退款率偏高或净销售额为负日期的成功退款订单与对应 SKU，确认是否存在集中退款、重复退款或商品质量问题。");
        }
        if (anomalyTypes.contains("NET_SALES_DROP")) {
            recommendations.add("对比下降日的店铺拆解与退款变化，定位是支付金额减少还是退款冲减导致。");
        }
        for (Map<String, Object> item : maps(stock.get("shortage"))) {
            if (recommendations.size() >= 6) break;
            recommendations.add("SKU " + item.get("skuCode") + " 可用库存 " + item.get("availableStock") + " 件，近 "
                    + stock.get("periodDays") + " 天日均销量 " + item.get("avgDailySales") + " 件，预计可售 "
                    + item.get("daysOfStock") + " 天，建议优先补货并核对在途采购。");
        }
        for (Map<String, Object> item : maps(stock.get("overstock"))) {
            if (recommendations.size() >= 7) break;
            recommendations.add("SKU " + item.get("skuCode") + " 可用库存 " + item.get("availableStock") + " 件，预计可售 "
                    + item.get("daysOfStock") + " 天，建议暂停补货并评估促销或调拨消化。");
        }
        if (recommendations.isEmpty()) {
            recommendations.add("本期未命中预设异常规则，建议持续观察日趋势与退款率变化。");
        }
        Object excluded = trend.get("excludedRows");
        if (excluded instanceof Number n && n.longValue() > 0) {
            recommendations.add("本期快照有 " + n.longValue() + " 条质量问题记录被排除，解读指标前请先核对数据质量明细。");
        }
        // 异常按日期倒序最多返回 20 条，完整数量见 anomalyTotal
        List<Map<String, Object>> recentAnomalies = new ArrayList<>(anomalies);
        Collections.reverse(recentAnomalies);
        if (recentAnomalies.size() > 20) recentAnomalies = recentAnomalies.subList(0, 20);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchId", batch);
        result.put("metricVersion", DataCenterService.VERSION);
        result.put("timezone", DataCenterService.ZONE.toString());
        result.put("from", from.toString());
        result.put("to", to.toString());
        result.put("shop", shop == null ? "" : shop);
        result.put("currency", "CNY");
        result.put("adviceMode", "rule-based");
        result.put("summary", trend.get("summary"));
        result.put("comparison", trend.get("comparison"));
        result.put("series", series);
        result.put("topShops", breakdown.get("rows"));
        result.put("anomalies", recentAnomalies);
        result.put("anomalyTotal", anomalyTotal);
        result.put("stockRisks", stock);
        result.put("recommendations", recommendations);
        result.put("snapshot", trend.get("snapshot"));
        result.put("excludedRows", excluded);
        result.put("notes", List.of("异常与建议由规则引擎基于快照数据确定性计算，不构成财务承诺；不包含利润、毛利或成本归因。"));
        return result;
    }

    private List<Map<String, Object>> buildSeries(LocalDate from, LocalDate to, String unit, String shop, String batch) {
        long start = from.atStartOfDay(DataCenterService.ZONE).toEpochSecond();
        long end = to.plusDays(1).atStartOfDay(DataCenterService.ZONE).toEpochSecond();
        String filter = " AND o.event_time>=? AND o.event_time<?";
        List<Object> args = new ArrayList<>(List.of(batch, start, end));
        if (shop != null && !shop.isBlank()) {
            filter += " AND o.shop_code=?";
            args.add(shop);
        }

        Map<LocalDate, DayAgg> daily = new LinkedHashMap<>();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) daily.put(day, new DayAgg());
        String dayExpr = "FLOOR((o.event_time + 28800)/86400)";
        String paidSql = "SELECT " + dayExpr + " AS d, COUNT(*) AS orders, COALESCE(SUM(o.amount_minor),0) AS paid "
                + "FROM dc_fact o WHERE o.batch_id=? AND o.kind='order' AND o.eligible=1" + filter + " GROUP BY " + dayExpr;
        for (Map<String, Object> row : jdbc.queryForList(paidSql, args.toArray())) {
            DayAgg agg = daily.get(LocalDate.ofEpochDay(number(row.get("d"))));
            if (agg == null) continue;
            agg.orders = number(row.get("orders"));
            agg.paid = decimal(row.get("paid")).longValue();
        }
        String refundSql = "SELECT " + dayExpr + " AS d, COALESCE(SUM(r.amount_minor),0) AS refund "
                + "FROM dc_fact o JOIN dc_fact r ON r.batch_id=o.batch_id AND r.kind='refund' AND r.eligible=1 AND " + service.exactKeyEquals("r.parent_key", "o.source_key") + " "
                + "WHERE o.batch_id=? AND o.kind='order' AND o.eligible=1" + filter + " GROUP BY " + dayExpr;
        for (Map<String, Object> row : jdbc.queryForList(refundSql, args.toArray())) {
            DayAgg agg = daily.get(LocalDate.ofEpochDay(number(row.get("d"))));
            if (agg == null) continue;
            agg.refund = decimal(row.get("refund")).longValue();
        }
        String purchaseSql = "SELECT " + dayExpr + " AS d, COALESCE(SUM(o.amount_minor),0) AS purchase "
                + "FROM dc_fact o WHERE o.batch_id=? AND o.kind='purchase' AND o.eligible=1" + filter + " GROUP BY " + dayExpr;
        for (Map<String, Object> row : jdbc.queryForList(purchaseSql, args.toArray())) {
            DayAgg agg = daily.get(LocalDate.ofEpochDay(number(row.get("d"))));
            if (agg == null) continue;
            agg.purchase = decimal(row.get("purchase")).longValue();
        }

        Map<LocalDate, BucketAgg> buckets = new TreeMap<>();
        for (Map.Entry<LocalDate, DayAgg> entry : daily.entrySet()) {
            LocalDate date = entry.getKey();
            LocalDate key = bucketStart(date, unit);
            BucketAgg bucket = buckets.computeIfAbsent(key, k -> new BucketAgg());
            bucket.include(date, entry.getValue());
        }
        List<Map<String, Object>> series = new ArrayList<>();
        for (Map.Entry<LocalDate, BucketAgg> entry : buckets.entrySet()) {
            BucketAgg agg = entry.getValue();
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("bucket", unit.equals("month") ? entry.getKey().toString().substring(0, 7) : entry.getKey().toString());
            point.put("from", agg.from.toString());
            point.put("to", agg.to.toString());
            point.put("paidOrders", agg.orders);
            BigDecimal paid = BigDecimal.valueOf(agg.paid).movePointLeft(2);
            BigDecimal refund = BigDecimal.valueOf(agg.refund).movePointLeft(2);
            point.put("paidAmount", paid);
            point.put("refundAmount", refund);
            point.put("netSales", paid.subtract(refund));
            point.put("purchaseAmount", BigDecimal.valueOf(agg.purchase).movePointLeft(2));
            point.put("refundRate", rate(refund, paid));
            series.add(point);
        }
        return series;
    }

    private Map<String, Object> stockRisks(String batch, LocalDate from, LocalDate to, String shop) {
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        long start = from.atStartOfDay(DataCenterService.ZONE).toEpochSecond();
        long end = to.plusDays(1).atStartOfDay(DataCenterService.ZONE).toEpochSecond();

        List<Object> soldArgs = new ArrayList<>(List.of(batch, start, end));
        String soldFilter = " AND o.event_time>=? AND o.event_time<?";
        if (shop != null && !shop.isBlank()) {
            soldFilter += " AND o.shop_code=?";
            soldArgs.add(shop);
        }
        String soldSql = "SELECT i.sku_code AS sku_code, COALESCE(SUM(i.quantity),0) AS sold "
                + "FROM dc_fact o JOIN dc_fact i ON i.batch_id=o.batch_id AND i.kind='item' AND i.eligible=1 AND " + service.exactKeyEquals("i.parent_key", "o.source_key") + " "
                + "WHERE o.batch_id=? AND o.kind='order' AND o.eligible=1 AND o.event_time>=? AND o.event_time<?"
                + (shop != null && !shop.isBlank() ? " AND o.shop_code=?" : "")
                + " AND i.sku_code IS NOT NULL AND i.sku_code<>'' GROUP BY i.sku_code";
        Map<String, Long> sold = new LinkedHashMap<>();
        long totalSold = 0;
        for (Map<String, Object> row : jdbc.queryForList(soldSql, soldArgs.toArray())) {
            String sku = text(row.get("sku_code"));
            long qty = number(row.get("sold"));
            if (qty <= 0) continue;
            sold.put(sku, qty);
            totalSold += qty;
        }

        List<Object> stockArgs = new ArrayList<>(List.of(batch));
        String stockSql = "SELECT sku_code, COALESCE(SUM(quantity),0) AS qty FROM dc_fact WHERE batch_id=? AND kind='inventory' AND eligible=1"
                + (shop != null && !shop.isBlank() ? " AND shop_code=?" : "")
                + " AND sku_code IS NOT NULL AND sku_code<>'' GROUP BY sku_code";
        if (shop != null && !shop.isBlank()) stockArgs.add(shop);
        Map<String, Long> available = new HashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(stockSql, stockArgs.toArray())) {
            available.put(text(row.get("sku_code")), number(row.get("qty")));
        }

        List<Map<String, Object>> shortage = new ArrayList<>();
        List<Map<String, Object>> overstock = new ArrayList<>();
        for (Map.Entry<String, Long> entry : sold.entrySet()) {
            String sku = entry.getKey();
            long soldQty = entry.getValue();
            long stock = Math.max(0, available.getOrDefault(sku, 0L));
            BigDecimal avgDaily = BigDecimal.valueOf(soldQty).divide(BigDecimal.valueOf(days), 2, RoundingMode.HALF_UP);
            BigDecimal daysOfStock = stock == 0 ? BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP)
                    : BigDecimal.valueOf(stock).multiply(BigDecimal.valueOf(days)).divide(BigDecimal.valueOf(soldQty), 1, RoundingMode.HALF_UP);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("skuCode", sku);
            item.put("availableStock", stock);
            item.put("soldQty", soldQty);
            item.put("avgDailySales", avgDaily);
            item.put("daysOfStock", daysOfStock);
            if (daysOfStock.compareTo(SHORTAGE_DAYS) < 0) {
                item.put("severity", daysOfStock.compareTo(CRITICAL_SHORTAGE_DAYS) < 0 ? "HIGH" : "WARN");
                shortage.add(item);
            } else if (daysOfStock.compareTo(OVERSTOCK_DAYS) > 0 && stock > 0) {
                item.put("severity", "INFO");
                overstock.add(item);
            }
        }
        shortage.sort((a, b) -> {
            int cmp = decimal(a.get("daysOfStock")).compareTo(decimal(b.get("daysOfStock")));
            return cmp != 0 ? cmp : Long.compare(number(b.get("soldQty")), number(a.get("soldQty")));
        });
        overstock.sort((a, b) -> decimal(b.get("daysOfStock")).compareTo(decimal(a.get("daysOfStock"))));
        int shortageCount = shortage.size();
        if (shortage.size() > 5) shortage = new ArrayList<>(shortage.subList(0, 5));
        if (overstock.size() > 5) overstock = new ArrayList<>(overstock.subList(0, 5));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("periodDays", days);
        result.put("unitsSold", totalSold);
        result.put("shortageCount", shortageCount);
        result.put("shortage", shortage);
        result.put("overstock", overstock);
        result.put("notes", List.of("预计可售天数 = 快照可用库存 × 查询天数 / 区间销量；仅统计查询区间内有销量的 SKU，阈值：缺货<7天（<3天为HIGH），积压>60天。"));
        return result;
    }

    private Map<String, Object> summary(Map<String, Object> metrics) {
        BigDecimal paid = decimal(metrics.get("paidAmount"));
        BigDecimal refund = decimal(metrics.get("refundAmount"));
        long orders = number(metrics.get("paidOrders"));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("paidOrders", orders);
        summary.put("paidAmount", paid);
        summary.put("refundAmount", refund);
        summary.put("netSales", decimal(metrics.get("netSales")));
        summary.put("purchaseAmount", decimal(metrics.get("purchaseAmount")));
        summary.put("refundRate", rate(refund, paid));
        summary.put("avgOrderValue", orders == 0 ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : paid.divide(BigDecimal.valueOf(orders), 2, RoundingMode.HALF_UP));
        return summary;
    }

    private List<Map<String, Object>> changes(Map<String, Object> current, Map<String, Object> previous) {
        List<String[]> specs = List.of(
                new String[]{"paidAmount", "支付金额", "元"},
                new String[]{"refundAmount", "成功退款", "元"},
                new String[]{"netSales", "净销售额", "元"},
                new String[]{"paidOrders", "支付订单数", "单"},
                new String[]{"purchaseAmount", "采购订单金额", "元"},
                new String[]{"refundRate", "退款率", "小数"},
                new String[]{"avgOrderValue", "客单价", "元/单"});
        List<Map<String, Object>> changes = new ArrayList<>();
        for (String[] spec : specs) {
            String key = spec[0];
            BigDecimal c = numericOrNull(current.get(key));
            BigDecimal p = numericOrNull(previous.get(key));
            BigDecimal delta = c != null && p != null ? c.subtract(p) : null;
            BigDecimal changeRate = delta == null || p.signum() == 0 ? null : delta.divide(p, 4, RoundingMode.HALF_UP);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("metric", key);
            item.put("label", spec[1]);
            item.put("unit", spec[2]);
            item.put("current", c);
            item.put("previous", p);
            item.put("delta", delta);
            item.put("changeRate", changeRate);
            changes.add(item);
        }
        return changes;
    }

    private Map<String, Object> anomaly(String date, String type, String severity, String title,
                                        String metric, BigDecimal value, BigDecimal baseline, BigDecimal changeRate) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("date", date);
        item.put("type", type);
        item.put("severity", severity);
        item.put("title", title);
        item.put("metric", metric);
        item.put("value", value);
        if (baseline != null) item.put("baseline", baseline);
        if (changeRate != null) item.put("changeRate", changeRate);
        return item;
    }

    private Map<String, String> shopNames() {
        Map<String, String> names = new HashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT canonical_code, display_name FROM dc_mapping WHERE entity_type='shop'")) {
            String code = text(row.get("canonical_code"));
            String name = text(row.get("display_name"));
            if (!code.isBlank() && !name.isBlank()) names.put(code, name);
        }
        return names;
    }

    private static LocalDate bucketStart(LocalDate date, String unit) {
        return switch (unit) {
            case "week" -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            case "month" -> date.withDayOfMonth(1);
            default -> date;
        };
    }

    private static BigDecimal decimal(Object value) {
        if (value == null) return BigDecimal.ZERO;
        if (value instanceof BigDecimal bd) return bd;
        if (value instanceof Number n) return new BigDecimal(n.toString());
        return new BigDecimal(value.toString());
    }

    private static BigDecimal numericOrNull(Object value) {
        return value == null ? null : decimal(value);
    }

    private static long number(Object value) {
        if (value == null) return 0L;
        if (value instanceof Number n) return n.longValue();
        return new BigDecimal(value.toString()).longValue();
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }

    private static BigDecimal rate(BigDecimal numerator, BigDecimal denominator) {
        if (denominator == null || denominator.signum() == 0) return null;
        return numerator.divide(denominator, 4, RoundingMode.HALF_UP);
    }

    private static String percent(BigDecimal ratio) {
        return ratio.multiply(BigDecimal.valueOf(100)).setScale(1, RoundingMode.HALF_UP) + "%";
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        return value instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }

    private static final class DayAgg {
        long orders;
        long paid;
        long refund;
        long purchase;
    }

    private static final class BucketAgg {
        LocalDate from;
        LocalDate to;
        long orders;
        long paid;
        long refund;
        long purchase;

        void include(LocalDate date, DayAgg day) {
            if (from == null || date.isBefore(from)) from = date;
            if (to == null || date.isAfter(to)) to = date;
            orders += day.orders;
            paid += day.paid;
            refund += day.refund;
            purchase += day.purchase;
        }
    }

    private static final class ShopAgg {
        final String code;
        long orders;
        BigDecimal paid = BigDecimal.ZERO;
        BigDecimal refund = BigDecimal.ZERO;

        ShopAgg(String code) {
            this.code = code;
        }

        BigDecimal sortValue(String sortBy) {
            BigDecimal paidYuan = paid.movePointLeft(2);
            BigDecimal refundYuan = refund.movePointLeft(2);
            return switch (sortBy) {
                case "paidAmount" -> paidYuan;
                case "refundAmount" -> refundYuan;
                case "paidOrders" -> BigDecimal.valueOf(orders);
                case "refundRate" -> rate(refundYuan, paidYuan);
                case "avgOrderValue" -> orders == 0 ? BigDecimal.ZERO : paidYuan.divide(BigDecimal.valueOf(orders), 4, RoundingMode.HALF_UP);
                default -> paidYuan.subtract(refundYuan);
            };
        }
    }
}