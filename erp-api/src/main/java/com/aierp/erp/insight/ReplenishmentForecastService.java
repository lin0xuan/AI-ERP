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
 * 交期/箱规/最小起订量优先读取 ef_reorder 规则（按 SKU 对应库存行，取启用中 inventory_id 最小的一条），否则用默认参数。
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
        Map<String, Rule> rules = loadRules();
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

            Rule rule = rules.get(sku);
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
            long inTransit = 0L;
            BigDecimal target = avgDaily.multiply(BigDecimal.valueOf((long) leadDays + reviewDays + safetyDays))
                    .setScale(0, RoundingMode.CEILING);
            long targetQty = target.longValueExact();
            long raw = targetQty - available - inTransit;
            long suggestedQty = 0L;
            if (raw > 0) {
                long packs = BigDecimal.valueOf(raw).divide(BigDecimal.valueOf(packSize), 0, RoundingMode.CEILING).longValueExact();
                suggestedQty = Math.max(minOrder, packs * packSize);
            }
            totalSuggested += suggestedQty;

            List<String> reasons = new ArrayList<>();
            reasons.add("近 " + window + " 天销量 " + soldQty + " 件，日均 " + avgDaily.setScale(2, RoundingMode.HALF_UP).toPlainString() + " 件");
            reasons.add("快照可用库存 " + available + " 件，预计可售 " + daysOfStock.toPlainString() + " 天（风险 " + riskLevel + "）");
            reasons.add("按交期 " + leadDays + " 天 + 覆盖 " + reviewDays + " 天 + 安全 " + safetyDays + " 天，目标库存 " + targetQty + " 件");
            if (suggestedQty > 0) {
                reasons.add("建议补货 " + suggestedQty + " 件（" + ruleSource + "，箱规 " + packSize + "，最小起订 " + minOrder + "）");
            } else {
                reasons.add("当前库存可覆盖目标周期，暂不建议补货");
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

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchId", batch);
        result.put("metricVersion", DataCenterService.VERSION);
        result.put("timezone", DataCenterService.ZONE.toString());
        result.put("from", from.toString());
        result.put("to", anchor.toString());
        result.put("windowDays", window);
        result.put("shop", shopCode);
        result.put("rows", rows);
        result.put("summary", summary);
        result.put("notes", List.of(
                "仅统计近窗口期内有销量的 SKU；日均销量 = 窗口期已支付订单商品明细数量 ÷ 窗口天数；可售天数 = 快照可用库存 ÷ 日均销量（保留 1 位小数）。",
                "风险分级：可售 <" + criticalDays + " 天为 HIGH（严重缺货），<" + shortageDays + " 天为 WARN，>" + overstockDays + " 天为 OVERSTOCK（积压），其余 OK。",
                "建议补货量 = ceil(日均销量 × (交期 + 覆盖周期 + 安全天数)) − 可用库存 − 在途，再按箱规向上取整且不小于最小起订量；只读建议，不会创建采购单或修改库存。",
                "在途采购扣减暂未接入，inTransit 固定为 0；交期/箱规/最小起订量优先取 ef_reorder 规则，否则使用默认参数。"));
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

    private Map<String, Rule> loadRules() {
        Map<String, Rule> rules = new HashMap<>();
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT i.sku_code AS sku_code, r.min_order AS min_order, r.pack_size AS pack_size, r.lead_days AS lead_days "
                            + "FROM ef_reorder r JOIN o_goods_inventory i ON i.id=r.inventory_id "
                            + "WHERE r.enabled=1 AND i.is_delete=0 AND i.sku_code IS NOT NULL AND i.sku_code<>'' "
                            + "ORDER BY r.inventory_id");
            for (Map<String, Object> row : rows) {
                String sku = text(row.get("sku_code"));
                if (sku.isBlank() || rules.containsKey(sku)) continue;
                int lead = (int) Math.max(0, Math.min(3650, num(row.get("lead_days"))));
                int minOrder = (int) Math.max(1, Math.min(100_000_000L, num(row.get("min_order"))));
                int pack = (int) Math.max(1, Math.min(100_000_000L, num(row.get("pack_size"))));
                rules.put(sku, new Rule(lead, minOrder, pack, "ef_reorder"));
            }
        } catch (DataAccessException ex) {
            LOG.debug("读取 ef_reorder 规则不可用，使用默认补货参数: {}", ex.getClass().getSimpleName());
        }
        return rules;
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