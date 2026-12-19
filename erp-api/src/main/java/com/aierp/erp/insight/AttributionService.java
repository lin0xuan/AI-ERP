package com.aierp.erp.insight;

import com.aierp.erp.datacenter.DataCenterService;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 异常归因引擎（确定性，不调用模型）。
 * 把净销售额的总变化严格拆解为「支付金额变化 − 成功退款变化」，并从店铺、SKU、退款三个视角给出驱动。
 *
 * 口径说明：
 * - 店铺维度：按快照订单/退款事实的 shop_code 精确汇总；
 * - SKU 维度：dc_fact 的 item 行没有金额（只有 sale_price 与 quantity），按订单内 sale_price×quantity 权重
 *   把订单实付与退款分摊到 SKU，使用最大余数法保证分摊后合计严格闭合；仅用于归因排序，不进入官方指标；
 * - 没有明细的订单/退款归入 __UNMAPPED__ 桶；
 * - 退款率变化拆为量效应（Δ退款 ÷ 基期支付）与分母效应（本期退款 × (1/本期支付 − 1/基期支付)）。
 */
@Service
public class AttributionService {
    public static final Set<String> TYPES = Set.of("NET_SALES_DROP", "REFUND_RATE_HIGH", "NET_SALES_NEGATIVE", "NET_SALES_CHANGE");
    public static final String UNMAPPED_SKU = "__UNMAPPED__";

    private final JdbcTemplate jdbc;
    private final DataCenterService service;

    public AttributionService(JdbcTemplate jdbc, DataCenterService service) {
        this.jdbc = jdbc;
        this.service = service;
    }

    public Map<String, Object> attribute(LocalDate from, LocalDate to, String type, String shop, String requestedBatch) {
        DataCenterService.validateRange(from, to);
        String kind = type == null || type.isBlank() ? "NET_SALES_CHANGE" : type.trim().toUpperCase(Locale.ROOT);
        if (!TYPES.contains(kind)) {
            throw new IllegalArgumentException("归因类型仅支持 NET_SALES_DROP / REFUND_RATE_HIGH / NET_SALES_NEGATIVE / NET_SALES_CHANGE");
        }
        String shopCode = shop == null ? "" : shop.trim();
        String batch = service.publishedBatch(requestedBatch);
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        LocalDate previousFrom = from.minusDays(days);
        LocalDate previousTo = from.minusDays(1);

        PeriodAgg current = aggregate(batch, from, to, shopCode);
        PeriodAgg previous = aggregate(batch, previousFrom, previousTo, shopCode);

        long currentNet = current.paidMinor - current.refundMinor;
        long previousNet = previous.paidMinor - previous.refundMinor;
        long netDelta = currentNet - previousNet;
        long paidDelta = current.paidMinor - previous.paidMinor;
        long refundDelta = current.refundMinor - previous.refundMinor;
        // 恒等式：Δ净销售 = Δ支付金额 − Δ成功退款（整分运算，严格闭合）
        if (netDelta != paidDelta - refundDelta) throw new IllegalStateException("归因分解不闭合");

        Map<String, String> names = shopNames();
        List<Map<String, Object>> byShop = buildShops(current, previous, names, netDelta);
        List<Map<String, Object>> bySku = buildSkus(current, previous, netDelta);
        Map<String, Object> refundStructure = buildRefundStructure(current, previous, names, refundDelta);
        List<Map<String, Object>> drivers = buildDrivers(byShop, bySku);
        boolean noSignificantDriver = netDelta == 0 && paidDelta == 0 && refundDelta == 0;

        BigDecimal currentRate = rate(current.refundMinor, current.paidMinor);
        BigDecimal previousRate = rate(previous.refundMinor, previous.paidMinor);
        BigDecimal rateDelta = currentRate != null && previousRate != null ? currentRate.subtract(previousRate) : null;
        String conclusion = conclude(kind, from, to, previousFrom, previousTo, current, previous, netDelta, paidDelta,
                refundDelta, currentRate, previousRate, rateDelta, refundStructure, byShop, bySku, noSignificantDriver);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchId", batch);
        result.put("metricVersion", DataCenterService.VERSION);
        result.put("timezone", DataCenterService.ZONE.toString());
        result.put("currency", "CNY");
        result.put("type", kind);
        result.put("from", from.toString());
        result.put("to", to.toString());
        result.put("previousFrom", previousFrom.toString());
        result.put("previousTo", previousTo.toString());
        result.put("shop", shopCode);
        result.put("allocation", "weighted");
        result.put("current", summary(current));
        result.put("previous", summary(previous));
        Map<String, Object> delta = new LinkedHashMap<>();
        delta.put("netSales", yuan(netDelta));
        delta.put("paidAmount", yuan(paidDelta));
        delta.put("refundAmount", yuan(refundDelta));
        delta.put("netSalesChangeRate", share(netDelta, previousNet));
        delta.put("paidAmountChangeRate", share(paidDelta, previous.paidMinor));
        delta.put("refundAmountChangeRate", share(refundDelta, previous.refundMinor));
        delta.put("refundRate", rateDelta);
        result.put("delta", delta);
        result.put("noSignificantDriver", noSignificantDriver);
        result.put("conclusion", conclusion);
        result.put("drivers", drivers);
        result.put("byShop", byShop);
        result.put("bySku", bySku);
        result.put("refundStructure", refundStructure);
        result.put("caveats", List.of(
                "店铺与 SKU 是同一净销售额变动的两种拆解视角，不可相加；Δ净销售额 = Δ支付金额 − Δ成功退款，整分运算严格闭合。",
                "SKU 金额按原订单明细 sale_price×quantity 权重分摊订单实付，退款按原订单明细权重分摊（最大余数法保证闭合）；仅用于归因排序，不进入官方指标。",
                "退款率变化拆分为量效应（Δ退款 ÷ 基期支付金额）与分母效应（本期退款 × (1/本期支付 − 1/基期支付)），单位均为比例（乘以 100 为百分点）。",
                "没有商品明细的订单/退款归入“未匹配商品明细”桶；归因不包含利润、成本或毛利。"));
        return result;
    }

    // ---------------- 聚合 ----------------

    private PeriodAgg aggregate(String batch, LocalDate from, LocalDate to, String shopCode) {
        long start = from.atStartOfDay(DataCenterService.ZONE).toEpochSecond();
        long end = to.plusDays(1).atStartOfDay(DataCenterService.ZONE).toEpochSecond();
        String shopFilter = shopCode.isBlank() ? "" : " AND o.shop_code=?";
        PeriodAgg agg = new PeriodAgg();

        List<Object> args = new ArrayList<>(List.of(batch, start, end));
        if (!shopCode.isBlank()) args.add(shopCode);
        String orderSql = "SELECT o.source_key AS source_key, o.shop_code AS shop_code, o.amount_minor AS amount_minor "
                + "FROM dc_fact o WHERE o.batch_id=? AND o.kind='order' AND o.eligible=1 AND o.event_time>=? AND o.event_time<?" + shopFilter;
        Map<String, OrderInfo> orders = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(orderSql, args.toArray())) {
            String key = text(row.get("source_key"));
            String shop = text(row.get("shop_code"));
            long amount = num(row.get("amount_minor"));
            OrderInfo order = new OrderInfo(shop, amount);
            orders.put(key, order);
            ShopPart part = agg.shops.computeIfAbsent(shop, k -> new ShopPart());
            part.paid += amount;
            part.orders++;
            agg.paidMinor += amount;
            agg.orders++;
        }

        String refundSql = "SELECT o.source_key AS order_key, o.shop_code AS shop_code, r.amount_minor AS amount_minor "
                + "FROM dc_fact o JOIN dc_fact r ON r.batch_id=o.batch_id AND r.kind='refund' AND r.eligible=1 AND "
                + service.exactKeyEquals("r.parent_key", "o.source_key") + " "
                + "WHERE o.batch_id=? AND o.kind='order' AND o.eligible=1 AND o.event_time>=? AND o.event_time<?" + shopFilter;
        for (Map<String, Object> row : jdbc.queryForList(refundSql, args.toArray())) {
            String orderKey = text(row.get("order_key"));
            OrderInfo order = orders.get(orderKey);
            if (order == null) continue;
            String shop = text(row.get("shop_code"));
            long amount = num(row.get("amount_minor"));
            order.refund += amount;
            ShopPart part = agg.shops.computeIfAbsent(shop, k -> new ShopPart());
            part.refund += amount;
            part.refundCount++;
            agg.refundMinor += amount;
            agg.refundCount++;
        }

        String itemSql = "SELECT o.source_key AS order_key, i.sku_code AS sku_code, i.quantity AS quantity, i.payload AS payload "
                + "FROM dc_fact o JOIN dc_fact i ON i.batch_id=o.batch_id AND i.kind='item' AND i.eligible=1 AND "
                + service.exactKeyEquals("i.parent_key", "o.source_key") + " "
                + "WHERE o.batch_id=? AND o.kind='order' AND o.eligible=1 AND o.event_time>=? AND o.event_time<?" + shopFilter;
        for (Map<String, Object> row : jdbc.queryForList(itemSql, args.toArray())) {
            OrderInfo order = orders.get(text(row.get("order_key")));
            if (order == null) continue;
            String sku = text(row.get("sku_code")).trim();
            if (sku.isEmpty()) sku = UNMAPPED_SKU;
            long quantity = num(row.get("quantity"));
            BigDecimal weight = weight(text(row.get("payload")), quantity);
            order.items.add(new ItemLine(sku, weight));
            agg.soldQty.merge(sku, quantity, Long::sum);
        }

        for (OrderInfo order : orders.values()) {
            if (order.items.isEmpty()) {
                addSku(agg, UNMAPPED_SKU, order.paid, order.refund);
                continue;
            }
            List<BigDecimal> weights = new ArrayList<>(order.items.size());
            for (ItemLine item : order.items) weights.add(item.weight);
            long[] paid = allocate(order.paid, weights);
            long[] refund = allocate(order.refund, weights);
            for (int i = 0; i < order.items.size(); i++) {
                addSku(agg, order.items.get(i).sku, paid[i], refund[i]);
            }
        }
        return agg;
    }

    private static void addSku(PeriodAgg agg, String sku, long paid, long refund) {
        SkuPart part = agg.skus.computeIfAbsent(sku, k -> new SkuPart());
        part.paid += paid;
        part.refund += refund;
    }

    static BigDecimal weight(String payload, long quantity) {
        try {
            JSONObject json = JSON.parseObject(payload);
            if (json != null && json.get("sale_price") != null) {
                BigDecimal price = new BigDecimal(json.get("sale_price").toString().trim());
                BigDecimal weight = price.multiply(BigDecimal.valueOf(Math.max(1L, quantity)));
                if (weight.signum() > 0) return weight;
            }
        } catch (RuntimeException ignored) {
            // 明细 payload 缺失或价格字段非法时回退到按数量加权
        }
        return BigDecimal.valueOf(Math.max(1L, quantity));
    }

    /** 最大余数法按权重把整数金额（分）分摊到各行，保证分摊结果之和严格等于 total。 */
    static long[] allocate(long total, List<BigDecimal> weights) {
        int n = weights.size();
        long[] result = new long[n];
        if (n == 0 || total == 0) return result;
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal weight : weights) sum = sum.add(weight == null ? BigDecimal.ZERO : weight);
        if (sum.signum() <= 0) sum = BigDecimal.valueOf(n);
        BigDecimal[] fractions = new BigDecimal[n];
        long assigned = 0;
        for (int i = 0; i < n; i++) {
            BigDecimal weight = weights.get(i);
            if (weight == null || weight.signum() <= 0) weight = BigDecimal.ONE;
            BigDecimal exact = BigDecimal.valueOf(total).multiply(weight).divide(sum, 12, RoundingMode.DOWN);
            long floor = exact.setScale(0, RoundingMode.FLOOR).longValueExact();
            result[i] = floor;
            fractions[i] = exact.subtract(BigDecimal.valueOf(floor));
            assigned += floor;
        }
        long remainder = total - assigned;
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> {
            int cmp = fractions[b].compareTo(fractions[a]);
            return cmp != 0 ? cmp : Integer.compare(a, b);
        });
        for (int k = 0; k < remainder && k < n; k++) result[order[k]]++;
        return result;
    }

    // ---------------- 结果组装 ----------------

    private Map<String, Object> summary(PeriodAgg agg) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("paidOrders", agg.orders);
        out.put("paidAmount", yuan(agg.paidMinor));
        out.put("refundAmount", yuan(agg.refundMinor));
        out.put("refundCount", agg.refundCount);
        out.put("netSales", yuan(agg.paidMinor - agg.refundMinor));
        out.put("refundRate", rate(agg.refundMinor, agg.paidMinor));
        out.put("avgOrderValue", agg.orders == 0 ? null
                : BigDecimal.valueOf(agg.paidMinor, 2).divide(BigDecimal.valueOf(agg.orders), 2, RoundingMode.HALF_UP));
        return out;
    }

    private List<Map<String, Object>> buildShops(PeriodAgg current, PeriodAgg previous, Map<String, String> names, long netDelta) {
        Set<String> keys = new LinkedHashSet<>(current.shops.keySet());
        keys.addAll(previous.shops.keySet());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String key : keys) {
            ShopPart cur = current.shops.getOrDefault(key, new ShopPart());
            ShopPart prev = previous.shops.getOrDefault(key, new ShopPart());
            long curNet = cur.paid - cur.refund, prevNet = prev.paid - prev.refund, delta = curNet - prevNet;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("dimension", "shop");
            item.put("key", key);
            item.put("name", names.getOrDefault(key, key));
            item.put("current", yuan(curNet));
            item.put("previous", yuan(prevNet));
            item.put("delta", yuan(delta));
            item.put("contributionPct", share(delta, netDelta));
            item.put("direction", direction(delta, netDelta));
            item.put("paidAmount", yuan(cur.paid));
            item.put("refundAmount", yuan(cur.refund));
            item.put("previousPaidAmount", yuan(prev.paid));
            item.put("previousRefundAmount", yuan(prev.refund));
            rows.add(item);
        }
        rows.sort(deltaComparator());
        return limit(rows, 20);
    }

    private List<Map<String, Object>> buildSkus(PeriodAgg current, PeriodAgg previous, long netDelta) {
        Set<String> keys = new LinkedHashSet<>(current.skus.keySet());
        keys.addAll(previous.skus.keySet());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String key : keys) {
            SkuPart cur = current.skus.getOrDefault(key, new SkuPart());
            SkuPart prev = previous.skus.getOrDefault(key, new SkuPart());
            long curNet = cur.paid - cur.refund, prevNet = prev.paid - prev.refund, delta = curNet - prevNet;
            long curQty = current.soldQty.getOrDefault(key, 0L), prevQty = previous.soldQty.getOrDefault(key, 0L);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("dimension", "sku");
            item.put("key", UNMAPPED_SKU.equals(key) ? "" : key);
            item.put("name", UNMAPPED_SKU.equals(key) ? "未匹配商品明细" : key);
            item.put("current", yuan(curNet));
            item.put("previous", yuan(prevNet));
            item.put("delta", yuan(delta));
            item.put("contributionPct", share(delta, netDelta));
            item.put("direction", direction(delta, netDelta));
            item.put("paidAmount", yuan(cur.paid));
            item.put("refundAmount", yuan(cur.refund));
            item.put("soldQty", curQty);
            item.put("previousSoldQty", prevQty);
            item.put("qtyDelta", curQty - prevQty);
            rows.add(item);
        }
        rows.sort(deltaComparator());
        return limit(rows, 10);
    }

    private List<Map<String, Object>> buildDrivers(List<Map<String, Object>> byShop, List<Map<String, Object>> bySku) {
        List<Map<String, Object>> all = new ArrayList<>();
        for (Map<String, Object> row : limit(byShop, 5)) all.add(row);
        for (Map<String, Object> row : limit(bySku, 5)) all.add(row);
        all.sort(deltaComparator());
        return limit(all, 10);
    }

    private Map<String, Object> buildRefundStructure(PeriodAgg current, PeriodAgg previous, Map<String, String> names, long refundDelta) {
        BigDecimal currentRate = rate(current.refundMinor, current.paidMinor);
        BigDecimal previousRate = rate(previous.refundMinor, previous.paidMinor);
        BigDecimal rateDelta = currentRate != null && previousRate != null ? currentRate.subtract(previousRate) : null;
        BigDecimal volumeEffect = null, denominatorEffect = null;
        if (previous.paidMinor > 0) {
            volumeEffect = BigDecimal.valueOf(refundDelta).divide(BigDecimal.valueOf(previous.paidMinor), 6, RoundingMode.HALF_UP);
            if (current.paidMinor > 0 && current.refundMinor != 0) {
                BigDecimal invCurrent = BigDecimal.ONE.divide(BigDecimal.valueOf(current.paidMinor), 12, RoundingMode.HALF_UP);
                BigDecimal invPrevious = BigDecimal.ONE.divide(BigDecimal.valueOf(previous.paidMinor), 12, RoundingMode.HALF_UP);
                denominatorEffect = BigDecimal.valueOf(current.refundMinor).multiply(invCurrent.subtract(invPrevious)).setScale(6, RoundingMode.HALF_UP);
            }
        }
        Set<String> keys = new LinkedHashSet<>(current.shops.keySet());
        keys.addAll(previous.shops.keySet());
        List<Map<String, Object>> topShops = new ArrayList<>();
        for (String key : keys) {
            ShopPart cur = current.shops.getOrDefault(key, new ShopPart());
            ShopPart prev = previous.shops.getOrDefault(key, new ShopPart());
            long delta = cur.refund - prev.refund;
            if (cur.refund == 0 && prev.refund == 0) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("shopCode", key);
            item.put("shopName", names.getOrDefault(key, key));
            item.put("refundAmount", yuan(cur.refund));
            item.put("previousRefundAmount", yuan(prev.refund));
            item.put("refundDelta", yuan(delta));
            item.put("refundCount", cur.refundCount);
            item.put("previousRefundCount", prev.refundCount);
            item.put("contributionToRefundDeltaPct", share(delta, refundDelta));
            topShops.add(item);
        }
        topShops.sort((a, b) -> {
            int cmp = ((BigDecimal) b.get("refundDelta")).abs().compareTo(((BigDecimal) a.get("refundDelta")).abs());
            if (cmp != 0) return cmp;
            return String.valueOf(a.get("shopCode")).compareTo(String.valueOf(b.get("shopCode")));
        });

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("currentRefundAmount", yuan(current.refundMinor));
        out.put("previousRefundAmount", yuan(previous.refundMinor));
        out.put("refundDelta", yuan(refundDelta));
        out.put("currentRefundCount", current.refundCount);
        out.put("previousRefundCount", previous.refundCount);
        out.put("refundCountDelta", current.refundCount - previous.refundCount);
        out.put("currentAvgRefundAmount", avgRefund(current));
        out.put("previousAvgRefundAmount", avgRefund(previous));
        out.put("currentRefundRate", currentRate);
        out.put("previousRefundRate", previousRate);
        out.put("refundRateDelta", rateDelta);
        out.put("volumeEffect", volumeEffect);
        out.put("denominatorEffect", denominatorEffect);
        out.put("topRefundShops", limit(topShops, 10));
        return out;
    }

    private static BigDecimal avgRefund(PeriodAgg agg) {
        if (agg.refundCount == 0) return null;
        return BigDecimal.valueOf(agg.refundMinor, 2).divide(BigDecimal.valueOf(agg.refundCount), 2, RoundingMode.HALF_UP);
    }

    private String conclude(String kind, LocalDate from, LocalDate to, LocalDate prevFrom, LocalDate prevTo,
                            PeriodAgg current, PeriodAgg previous, long netDelta, long paidDelta, long refundDelta,
                            BigDecimal currentRate, BigDecimal previousRate, BigDecimal rateDelta,
                            Map<String, Object> refundStructure, List<Map<String, Object>> byShop,
                            List<Map<String, Object>> bySku, boolean noSignificantDriver) {
        if (current.orders == 0 && previous.orders == 0 && current.refundMinor == 0 && previous.refundMinor == 0) {
            return "基期与本期均无有效支付数据，未发现可归因的显著变化。";
        }
        if (noSignificantDriver) {
            return "本期净销售额与基期持平，未发现可归因的显著驱动。";
        }
        StringBuilder text = new StringBuilder();
        String period = from.equals(to) ? from.toString() : from + " 至 " + to;
        long currentNet = current.paidMinor - current.refundMinor;
        long previousNet = previous.paidMinor - previous.refundMinor;
        text.append("以 ").append(prevFrom).append(" 至 ").append(prevTo).append(" 为基期，").append(period)
                .append(" 净销售额 ").append(yuanText(currentNet)).append(" 元，基期 ").append(yuanText(previousNet)).append(" 元");
        if (netDelta == 0) {
            text.append("，总体持平");
        } else {
            text.append("，").append(netDelta > 0 ? "增加 " : "减少 ").append(yuanText(Math.abs(netDelta))).append(" 元");
            BigDecimal changeRate = previousNet == 0 ? null : share(netDelta, previousNet);
            if (changeRate != null) text.append("（").append(signedPercent(changeRate)).append("）");
        }
        text.append("；其中支付金额").append(paidDelta >= 0 ? "增加 " : "减少 ").append(yuanText(Math.abs(paidDelta)))
                .append(" 元，成功退款").append(refundDelta >= 0 ? "增加 " : "减少 ").append(yuanText(Math.abs(refundDelta))).append(" 元。");

        if ("REFUND_RATE_HIGH".equals(kind) || "NET_SALES_NEGATIVE".equals(kind)) {
            text.append("退款率");
            if (previousRate == null) {
                text.append("：基期无支付金额，本期").append(currentRate == null ? "无支付金额。" : "为 " + percent(currentRate) + "。");
            } else {
                text.append("由 ").append(percent(previousRate)).append(" 变为 ")
                        .append(currentRate == null ? "无法计算（本期无支付金额）" : percent(currentRate));
                if (rateDelta != null) text.append("（").append(signedPoints(rateDelta)).append(" 个百分点）");
                text.append("；量效应 ")
                        .append(refundStructure.get("volumeEffect") == null ? "—" : signedPoints((BigDecimal) refundStructure.get("volumeEffect")))
                        .append(" 个百分点，分母效应 ")
                        .append(refundStructure.get("denominatorEffect") == null ? "—" : signedPoints((BigDecimal) refundStructure.get("denominatorEffect")))
                        .append(" 个百分点。");
            }
        }
        String shopText = topText(byShop, "店铺");
        if (!shopText.isEmpty()) text.append(shopText);
        String skuText = topText(bySku, "SKU");
        if (!skuText.isEmpty()) text.append(skuText);
        return text.toString();
    }

    private static String topText(List<Map<String, Object>> rows, String label) {
        List<String> parts = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            BigDecimal delta = (BigDecimal) row.get("delta");
            if (delta == null || delta.signum() == 0) continue;
            StringBuilder part = new StringBuilder();
            part.append(row.get("name")).append(" 净销售额 ").append(((BigDecimal) row.get("current")).toPlainString())
                    .append(" 元（基期 ").append(((BigDecimal) row.get("previous")).toPlainString()).append(" 元，")
                    .append(delta.signum() > 0 ? "增加 " : "减少 ").append(delta.abs().toPlainString()).append(" 元");
            BigDecimal contribution = (BigDecimal) row.get("contributionPct");
            if (contribution != null) part.append("，贡献度 ").append(signedPercent(contribution));
            part.append("）");
            parts.add(part.toString());
            if (parts.size() >= 2) break;
        }
        if (parts.isEmpty()) return "";
        return "主要" + label + "变化：" + String.join("；", parts) + "。";
    }

    private static Comparator<Map<String, Object>> deltaComparator() {
        return (a, b) -> {
            BigDecimal da = (BigDecimal) a.get("delta"), db = (BigDecimal) b.get("delta");
            int cmp = db.abs().compareTo(da.abs());
            if (cmp != 0) return cmp;
            cmp = String.valueOf(a.get("dimension")).compareTo(String.valueOf(b.get("dimension")));
            if (cmp != 0) return cmp;
            return String.valueOf(a.get("key")).compareTo(String.valueOf(b.get("key")));
        };
    }

    private static List<Map<String, Object>> limit(List<Map<String, Object>> rows, int max) {
        return rows.size() <= max ? rows : new ArrayList<>(rows.subList(0, max));
    }

    private Map<String, String> shopNames() {
        Map<String, String> names = new HashMap<>();
        for (Map<String, Object> row : jdbc.queryForList("SELECT canonical_code, display_name FROM dc_mapping WHERE entity_type='shop'")) {
            String code = text(row.get("canonical_code")), name = text(row.get("display_name"));
            if (!code.isBlank() && !name.isBlank()) names.put(code, name);
        }
        return names;
    }

    // ---------------- 数值与格式化 ----------------

    private static String direction(long delta, long totalDelta) {
        if (delta == 0) return "flat";
        if (totalDelta == 0) return "shift";
        return (delta > 0) == (totalDelta > 0) ? "same" : "offset";
    }

    private static BigDecimal yuan(long minor) {
        return BigDecimal.valueOf(minor, 2);
    }

    private static String yuanText(long minor) {
        return BigDecimal.valueOf(minor, 2).toPlainString();
    }

    static BigDecimal rate(long numeratorMinor, long denominatorMinor) {
        if (denominatorMinor == 0) return null;
        return BigDecimal.valueOf(numeratorMinor).divide(BigDecimal.valueOf(denominatorMinor), 4, RoundingMode.HALF_UP);
    }

    static BigDecimal share(long delta, long total) {
        if (total == 0) return null;
        return BigDecimal.valueOf(delta).divide(BigDecimal.valueOf(total), 4, RoundingMode.HALF_UP);
    }

    private static String percent(BigDecimal ratio) {
        if (ratio == null) return "—";
        return ratio.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP).toPlainString() + "%";
    }

    private static String signedPercent(BigDecimal ratio) {
        if (ratio == null) return "—";
        BigDecimal value = ratio.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP);
        return (value.signum() > 0 ? "+" : "") + value.toPlainString() + "%";
    }

    private static String signedPoints(BigDecimal ratio) {
        BigDecimal value = ratio.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP);
        return (value.signum() > 0 ? "+" : "") + value.toPlainString();
    }

    private static long num(Object value) {
        if (value == null) return 0L;
        if (value instanceof Boolean b) return b ? 1L : 0L;
        if (value instanceof Number n) return n.longValue();
        return new BigDecimal(value.toString().trim()).longValue();
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }

    // ---------------- 内部结构 ----------------

    private static final class PeriodAgg {
        long paidMinor;
        long refundMinor;
        long orders;
        long refundCount;
        final Map<String, ShopPart> shops = new LinkedHashMap<>();
        final Map<String, SkuPart> skus = new LinkedHashMap<>();
        final Map<String, Long> soldQty = new LinkedHashMap<>();
    }

    private static final class ShopPart {
        long paid;
        long refund;
        long orders;
        long refundCount;
    }

    private static final class SkuPart {
        long paid;
        long refund;
    }

    private static final class OrderInfo {
        final String shop;
        final long paid;
        long refund;
        final List<ItemLine> items = new ArrayList<>();

        OrderInfo(String shop, long paid) {
            this.shop = shop;
            this.paid = paid;
        }
    }

    private record ItemLine(String sku, BigDecimal weight) {}
}