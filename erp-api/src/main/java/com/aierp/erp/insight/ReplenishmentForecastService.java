package com.aierp.erp.insight;

import com.aierp.erp.datacenter.DataCenterService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于已发布快照的库存预警与补货建议（只读，不写库存、不建采购单）。
 * 日均销量取最近 N 天已支付订单的商品明细数量；可用库存取快照 inventory 事实。
 * 交期/箱规/最小起订量优先读取 ef_reorder 规则（按 SKU + 店铺匹配库存行），否则用默认参数；
 * 在途采购取未完成采购单明细 + 工作台尚未转采购单的 PURCHASE 单据剩余数量，取不到时置 0 并在 notes 标注。
 */
@Service
public class ReplenishmentForecastService {
    private static final Logger LOG = LoggerFactory.getLogger(ReplenishmentForecastService.class);

    private final JdbcTemplate jdbc;
    private final DataCenterService service;
    private final InsightSettings settings;
    private final Clock clock;

    public ReplenishmentForecastService(JdbcTemplate jdbc, DataCenterService service, InsightSettings settings, Clock clock) {
        this.jdbc = jdbc;
        this.service = service;
        this.settings = settings;
        this.clock = clock;
    }

    public record Rule(int leadDays, int minOrder, int packSize, String source) {}

    private record RuleBook(Map<String, Rule> scoped, Map<String, List<Rule>> bySku, boolean available) {}

    private record InTransit(Map<String, Long> bySku, List<String> missing) {
        boolean available() { return missing.isEmpty(); }
        String status() { return available() ? "COMPLETE" : missing.size() == 2 ? "UNAVAILABLE" : "PARTIAL"; }
        String warning() {
            return available() ? "" : "（缺少 " + String.join("、", missing) + "，仅扣减已知在途量，请人工核对）";
        }
    }

    public Map<String, Object> forecast(Integer windowDays, String shop, String requestedBatch, LocalDate endDate) {
        int window = windowDays == null || windowDays <= 0 ? settings.replenishWindowDays() : Math.min(windowDays, 90);
        String shopCode = shop == null ? "" : shop.trim();
        String batch = service.publishedBatch(requestedBatch);
        LocalDate anchor = endDate != null ? endDate : latestDataDate(batch);
        if (anchor == null) anchor = LocalDate.now(clock.withZone(DataCenterService.ZONE)).minusDays(1);
        LocalDate from = anchor.minusDays(window - 1L);
        long start = from.atStartOfDay(DataCenterService.ZONE).toEpochSecond();
        long end = anchor.plusDays(1).atStartOfDay(DataCenterService.ZONE).toEpochSecond();

        Map<String, Long> sold = soldBySku(batch, shopCode, start, end);
        Map<String, Long> stock = stockBySku(batch, shopCode);
        RuleBook ruleBook = loadRules();
        InTransit inTransitData = loadInTransit(shopCode);
        int reviewDays = settings.replenishReviewDays();
        int safetyDays = settings.replenishSafetyDays();
        int shortageDays = settings.stockShortageDays();
        int criticalDays = settings.stockCriticalDays();
        int overstockDays = settings.stockOverstockDays();

        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("high", 0);
        counts.put("warn", 0);
        counts.put("overstock", 0);
        counts.put("ok", 0);
        long totalSuggested = 0;
        long totalSold = 0;
        for (Map.Entry<String, Long> entry : sold.entrySet()) {
            String sku = entry.getKey();
            long soldQty = entry.getValue();
            if (soldQty <= 0) continue;
            totalSold += soldQty;
            long available = Math.max(0L, stock.getOrDefault(sku, 0L));
            BigDecimal avgDaily = BigDecimal.valueOf(soldQty).divide(BigDecimal.valueOf(window), 4, RoundingMode.HALF_UP);
            BigDecimal daysOfStock = available == 0 ? BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP)
                    : BigDecimal.valueOf(available).divide(avgDaily, 1, RoundingMode.HALF_UP);
            String riskLevel;
            if (daysOfStock.compareTo(BigDecimal.valueOf(criticalDays)) < 0) riskLevel = "HIGH";
            else if (daysOfStock.compareTo(BigDecimal.valueOf(shortageDays)) < 0) riskLevel = "WARN";
            else if (daysOfStock.compareTo(BigDecimal.valueOf(overstockDays)) > 0 && available > 0) riskLevel = "OVERSTOCK";
            else riskLevel = "OK";
            counts.merge(riskLevel.toLowerCase(), 1, Integer::sum);

            Rule rule = ruleFor(ruleBook, shopCode, sku);
            String ruleSource = "default";
            int leadDays = settings.replenishLeadDays();
            int packSize = 1;
            int minOrder = 1;
            if (rule != null) {
                ruleSource = rule.source();
                leadDays = rule.leadDays();
                packSize = Math.max(1, rule.packSize());
                minOrder = Math.max(1, rule.minOrder());
            }
            long inTransit = inTransitData.bySku().getOrDefault(sku, 0L);
            BigDecimal target = avgDaily.multiply(BigDecimal.valueOf((long) leadDays + reviewDays + safetyDays))
                    .setScale(0, RoundingMode.CEILING);
            long targetQty = target.longValueExact();
            long raw = targetQty - available - inTransit;
            long suggestedQty = 0L;
            if (raw > 0) {
                // 正确顺序：先满足最小起订量，再按箱规向上取整，保证最终数量既满足起订量又能整箱采购。
                long needed = Math.max((long) minOrder, raw);
                long packs = BigDecimal.valueOf(needed).divide(BigDecimal.valueOf(packSize), 0, RoundingMode.CEILING).longValueExact();
                suggestedQty = Math.multiplyExact(packs, (long) packSize);
            }
            totalSuggested += suggestedQty;

            List<String> reasons = new ArrayList<>();
            reasons.add("近 " + window + " 天销量 " + soldQty + " 件，日均 " + avgDaily.setScale(2, RoundingMode.HALF_UP).toPlainString() + " 件");
            reasons.add("快照可用库存 " + available + " 件，预计可售 " + daysOfStock.toPlainString() + " 天（风险 " + riskLevel + "）");
            reasons.add("按交期 " + leadDays + " 天 + 覆盖 " + reviewDays + " 天 + 安全 " + safetyDays + " 天，目标库存 " + targetQty + " 件");
            reasons.add("在途采购 " + inTransit + " 件" + inTransitData.warning());
            if (suggestedQty > 0) {
                reasons.add("建议补货 " + suggestedQty + " 件（" + ruleSource + "，箱规 " + packSize + "，最小起订 " + minOrder + "）");
            } else {
                reasons.add("当前库存与在途可覆盖目标周期，暂不建议补货");
            }

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("skuCode", sku);
            row.put("availableStock", available);
            row.put("soldQty", soldQty);
            row.put("avgDailySales", avgDaily.setScale(2, RoundingMode.HALF_UP));
            row.put("daysOfStock", daysOfStock);
            row.put("riskLevel", riskLevel);
            row.put("suggestedQty", suggestedQty);
            row.put("leadDays", leadDays);
            row.put("reviewDays", reviewDays);
            row.put("safetyDays", safetyDays);
            row.put("packSize", packSize);
            row.put("minOrder", minOrder);
            row.put("inTransit", inTransit);
            row.put("ruleSource", ruleSource);
            row.put("reasons", reasons);
            rows.add(row);
        }
        rows.sort(Comparator
                .comparingInt((Map<String, Object> r) -> riskRank(String.valueOf(r.get("riskLevel"))))
                .thenComparing(r -> (BigDecimal) r.get("daysOfStock"))
                .thenComparing(r -> String.valueOf(r.get("skuCode"))));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("skus", rows.size());
        summary.putAll(counts);
        summary.put("suggestedSkus", rows.stream().filter(r -> ((Number) r.get("suggestedQty")).longValue() > 0).count());
        summary.put("totalSuggestedQty", totalSuggested);
        summary.put("unitsSold", totalSold);

        List<String> notes = new ArrayList<>();
        notes.add("仅统计近窗口期内有销量的 SKU；日均销量 = 窗口期已支付订单商品明细数量 ÷ 窗口天数；可售天数 = 快照可用库存 ÷ 日均销量（保留 1 位小数）。");
        notes.add("风险分级：可售 <" + criticalDays + " 天为 HIGH（严重缺货），<" + shortageDays + " 天为 WARN，>" + overstockDays + " 天为 OVERSTOCK（积压），其余 OK。");
        notes.add("建议补货量 = ceil(日均销量 × (交期 + 覆盖周期 + 安全天数)) − 可用库存 − 在途；缺口为正时先满足最小起订量，再按箱规向上取整（ceil(max(最小起订量, 缺口) / 箱规) × 箱规）；只读建议，不会创建采购单或修改库存。");
        notes.add("在途采购 inTransit 按未完成采购单明细与已审批且未转采购单的工作台采购单据的剩余量汇总。" + inTransitData.warning());
        notes.add("交期/箱规/最小起订量优先取 ef_reorder 规则（按 SKU + 店铺匹配库存行；全域口径下同 SKU 多店铺规则不一致时回退默认参数），否则使用默认参数。");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchId", batch);
        result.put("metricVersion", DataCenterService.VERSION);
        result.put("timezone", DataCenterService.ZONE.toString());
        result.put("from", from.toString());
        result.put("to", anchor.toString());
        result.put("windowDays", window);
        result.put("shop", shopCode);
        result.put("inTransitStatus", inTransitData.status());
        result.put("inTransitMissingSources", inTransitData.missing());
        result.put("inTransitAvailable", inTransitData.available());
        result.put("rows", rows);
        result.put("summary", summary);
        result.put("notes", notes);
        return result;
    }

    public LocalDate latestDataDate(String batch) {
        Long max = jdbc.queryForObject(
                "SELECT COALESCE(MAX(event_time),0) FROM dc_fact WHERE batch_id=? AND kind='order' AND eligible=1",
                Long.class, batch);
        if (max == null || max <= 0) return null;
        return Instant.ofEpochSecond(max).atZone(DataCenterService.ZONE).toLocalDate();
    }

    private Map<String, Long> soldBySku(String batch, String shopCode, long start, long end) {
        List<Object> args = new ArrayList<>(List.of(batch, start, end));
        if (!shopCode.isBlank()) args.add(shopCode);
        String sql = "SELECT i.sku_code AS sku_code, COALESCE(SUM(i.quantity),0) AS sold "
                + "FROM dc_fact o JOIN dc_fact i ON i.batch_id=o.batch_id AND i.kind='item' AND i.eligible=1 AND "
                + service.exactKeyEquals("i.parent_key", "o.source_key") + " "
                + "WHERE o.batch_id=? AND o.kind='order' AND o.eligible=1 AND o.event_time>=? AND o.event_time<?"
                + (shopCode.isBlank() ? "" : " AND o.shop_code=?")
                + " AND i.sku_code IS NOT NULL AND i.sku_code<>'' GROUP BY i.sku_code";
        Map<String, Long> sold = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(sql, args.toArray())) {
            long qty = num(row.get("sold"));
            if (qty > 0) sold.put(text(row.get("sku_code")), qty);
        }
        return sold;
    }

    private Map<String, Long> stockBySku(String batch, String shopCode) {
        List<Object> args = new ArrayList<>(List.of(batch));
        if (!shopCode.isBlank()) args.add(shopCode);
        String sql = "SELECT sku_code, COALESCE(SUM(quantity),0) AS qty FROM dc_fact WHERE batch_id=? AND kind='inventory' AND eligible=1"
                + (shopCode.isBlank() ? "" : " AND shop_code=?")
                + " AND sku_code IS NOT NULL AND sku_code<>'' GROUP BY sku_code";
        Map<String, Long> stock = new HashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(sql, args.toArray())) {
            stock.put(text(row.get("sku_code")), num(row.get("qty")));
        }
        return stock;
    }

    /**
     * 按 (店铺 scope, SKU) 加载补货规则。scope 为数据中台的 shop_code（merchant_id:shop_id），
     * 避免同 SKU 在不同店铺之间串用交期/箱规/起订量。
     */
    private RuleBook loadRules() {
        Map<String, Rule> scoped = new HashMap<>();
        Map<String, List<Rule>> bySku = new HashMap<>();
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT i.merchant_id AS merchant_id, i.shop_id AS shop_id, i.sku_code AS sku_code, "
                            + "r.min_order AS min_order, r.pack_size AS pack_size, r.lead_days AS lead_days "
                            + "FROM ef_reorder r JOIN o_goods_inventory i ON i.id=r.inventory_id "
                            + "WHERE r.enabled=1 AND i.is_delete=0 AND i.sku_code IS NOT NULL AND i.sku_code<>'' "
                            + "ORDER BY r.inventory_id");
            for (Map<String, Object> row : rows) {
                String sku = text(row.get("sku_code")).trim();
                if (sku.isBlank()) continue;
                int lead = (int) Math.max(0, Math.min(3650, num(row.get("lead_days"))));
                int minOrder = (int) Math.max(1, Math.min(100_000_000L, num(row.get("min_order"))));
                int pack = (int) Math.max(1, Math.min(100_000_000L, num(row.get("pack_size"))));
                Rule rule = new Rule(lead, minOrder, pack, "ef_reorder");
                String scope = text(row.get("merchant_id")) + ":" + text(row.get("shop_id"));
                scoped.putIfAbsent(scope + "|" + sku, rule);
                bySku.computeIfAbsent(sku, k -> new ArrayList<>()).add(rule);
            }
            return new RuleBook(scoped, bySku, true);
        } catch (DataAccessException ex) {
            LOG.debug("读取 ef_reorder 规则不可用，使用默认补货参数: {}", ex.getClass().getSimpleName());
            return new RuleBook(scoped, bySku, false);
        }
    }

    private Rule ruleFor(RuleBook book, String shopCode, String sku) {
        if (book == null || !book.available()) return null;
        if (!shopCode.isBlank()) return book.scoped().get(shopCode + "|" + sku);
        // 全域口径下同一 SKU 可能来自多个店铺；仅当各店铺规则参数一致时才采用，否则回退默认参数，避免跨店铺串用。
        List<Rule> rules = book.bySku().get(sku);
        if (rules == null || rules.isEmpty()) return null;
        Rule first = rules.get(0);
        for (Rule other : rules) {
            if (other.leadDays() != first.leadDays() || other.minOrder() != first.minOrder() || other.packSize() != first.packSize()) {
                return null;
            }
        }
        return first;
    }

    /**
     * 汇总在途采购数量：旧采购单明细（未完成且非取消）+ 工作台尚未生成采购单的 PURCHASE 单据。
     * 工作台单据一旦 post 会创建 erp_purchase_order 并回填 purchase_id，因此这里只统计 purchase_id IS NULL 的，
     * 避免与采购单明细重复计算。部分来源不可用时保留已知数量，并列出缺失来源。
     */
    private InTransit loadInTransit(String shopCode) {
        Map<String, Long> bySku = new HashMap<>();
        boolean legacyOk = false;
        boolean docOk = false;
        String[] scope = parseShopScope(shopCode);

        List<Object> legacyArgs = new ArrayList<>();
        String legacyScopeSql = "";
        if (!shopCode.isBlank()) {
            if (scope == null) {
                legacyScopeSql = " AND 1=0";
            } else {
                legacyScopeSql = " AND o.merchant_id=? AND o.shop_id=?";
                legacyArgs.add(scope[0]);
                legacyArgs.add(scope[1]);
            }
        }
        try {
            String sql = "SELECT i.spec_num AS sku_code, "
                    + "SUM(CASE WHEN COALESCE(i.quantity,0)>COALESCE(i.inQty,0) THEN COALESCE(i.quantity,0)-COALESCE(i.inQty,0) ELSE 0 END) AS qty "
                    + "FROM erp_purchase_order_item i JOIN erp_purchase_order o ON o.id=i.order_id "
                    + "WHERE COALESCE(i.is_delete,0)=0 AND COALESCE(i.status,0)<>2 AND COALESCE(i.trans_type,'')<>'150502' "
                    + "AND COALESCE(o.status,0) NOT IN (3,99) "
                    + "AND COALESCE(i.spec_num,'')<>''" + legacyScopeSql + " GROUP BY i.spec_num";
            for (Map<String, Object> row : jdbc.queryForList(sql, legacyArgs.toArray())) {
                mergeQty(bySku, text(row.get("sku_code")).trim(), num(row.get("qty")));
            }
            legacyOk = true;
        } catch (DataAccessException ex) {
            LOG.debug("读取未完成采购单明细在途数量不可用: {}", ex.getClass().getSimpleName());
        }

        List<Object> docArgs = new ArrayList<>();
        String docScopeSql = "";
        if (!shopCode.isBlank()) {
            if (scope == null) {
                docScopeSql = " AND 1=0";
            } else {
                docScopeSql = " AND i.merchant_id=? AND i.shop_id=?";
                docArgs.add(scope[0]);
                docArgs.add(scope[1]);
            }
        }
        try {
            String sql = "SELECT i.sku_code AS sku_code, "
                    + "SUM(CASE WHEN COALESCE(d.quantity,0)>COALESCE(d.received_quantity,0) THEN COALESCE(d.quantity,0)-COALESCE(d.received_quantity,0) ELSE 0 END) AS qty "
                    + "FROM ef_document d JOIN o_goods_inventory i ON i.id=d.inventory_id "
                    + "WHERE d.kind='PURCHASE' AND d.purchase_id IS NULL "
                    + "AND d.state='APPROVED' "
                    + "AND COALESCE(i.is_delete,0)=0 AND i.sku_code IS NOT NULL AND i.sku_code<>''" + docScopeSql
                    + " GROUP BY i.sku_code";
            for (Map<String, Object> row : jdbc.queryForList(sql, docArgs.toArray())) {
                mergeQty(bySku, text(row.get("sku_code")).trim(), num(row.get("qty")));
            }
            docOk = true;
        } catch (DataAccessException ex) {
            LOG.debug("读取工作台在途采购单据不可用: {}", ex.getClass().getSimpleName());
        }
        List<String> missing = new ArrayList<>();
        if (!legacyOk) missing.add("erp_purchase_order_item");
        if (!docOk) missing.add("ef_document");
        return new InTransit(bySku, missing);
    }

    private static String[] parseShopScope(String shopCode) {
        int idx = shopCode.indexOf(':');
        if (idx <= 0 || idx >= shopCode.length() - 1) return null;
        return new String[]{shopCode.substring(0, idx), shopCode.substring(idx + 1)};
    }

    private static void mergeQty(Map<String, Long> target, String sku, long qty) {
        if (sku == null || sku.isBlank() || qty <= 0) return;
        target.merge(sku, qty, Long::sum);
    }

    private static int riskRank(String riskLevel) {
        return switch (riskLevel) {
            case "HIGH" -> 0;
            case "WARN" -> 1;
            case "OK" -> 2;
            case "OVERSTOCK" -> 3;
            default -> 4;
        };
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
}