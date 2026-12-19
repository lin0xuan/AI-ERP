package com.aierp.erp.insight;

import com.aierp.erp.datacenter.DataCenterService;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 决策（建议）追踪：建议入库幂等、状态机（OPEN → ADOPTED / REJECTED / EXPIRED）、
 * 采纳后冻结基线并在到期时用最新已发布快照做效果回看。
 *
 * 注意：采纳/拒绝只改变建议记录本身，不会创建采购单或修改任何业务数据。
 */
@Service
public class DecisionService {
    public static final Set<String> STOCK_SOURCES = Set.of("STOCK_SHORTAGE", "STOCK_OVERSTOCK", "REPLENISH");
    public static final Set<String> REFUND_SOURCES = Set.of("REFUND_RATE_HIGH", "NET_SALES_NEGATIVE");
    static final BigDecimal EFFECT_THRESHOLD = new BigDecimal("0.10");
    static final int AFTER_WINDOW_DAYS = 3;

    private final JdbcTemplate jdbc;
    private final DataCenterService dataCenterService;
    private final ReplenishmentForecastService forecastService;
    private final InsightSettings settings;
    private final Clock clock;

    private final RowMapper<Map<String, Object>> mapper = (rs, rowNum) -> {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", rs.getLong("id"));
        row.put("suggestionKey", rs.getString("suggestion_key"));
        row.put("sourceType", rs.getString("source_type"));
        row.put("title", rs.getString("title"));
        row.put("detail", rs.getString("detail"));
        row.put("targetType", rs.getString("target_type"));
        row.put("targetKey", rs.getString("target_key"));
        row.put("suggestedAction", rs.getString("suggested_action"));
        row.put("baselineJson", rs.getString("baseline_json"));
        row.put("afterJson", rs.getString("after_json"));
        row.put("effectStatus", rs.getString("effect_status"));
        row.put("effectConclusion", rs.getString("effect_conclusion"));
        row.put("status", rs.getString("status"));
        row.put("createdDate", rs.getString("created_date"));
        row.put("createdTime", rs.getLong("created_time"));
        row.put("decidedBy", rs.getObject("decided_by"));
        row.put("decidedTime", rs.getObject("decided_time"));
        row.put("note", rs.getString("note"));
        row.put("reviewDate", rs.getString("review_date"));
        row.put("reviewedTime", rs.getObject("reviewed_time"));
        row.put("updatedTime", rs.getLong("updated_time"));
        return row;
    };

    public DecisionService(JdbcTemplate jdbc, InsightStore store, DataCenterService dataCenterService,
                           ReplenishmentForecastService forecastService, InsightSettings settings, Clock clock) {
        this.jdbc = jdbc;
        this.dataCenterService = dataCenterService;
        this.forecastService = forecastService;
        this.settings = settings;
        this.clock = clock;
        if (store == null) throw new IllegalStateException("InsightStore 不能为空");
    }

    // ---------------- 建议入库 ----------------

    /**
     * 同一 (sourceType, targetKey, shopCode, date) 生成固定建议键，保证重复生成幂等且不同店铺互不串用。
     * 全域口径 shopCode 为空时沿用旧公式（sourceType|targetKey|date），与历史全域决策记录保持兼容；
     * 店铺口径在键中加入 shopCode（sourceType|targetKey|shopCode|date）。
     */
    public static String suggestionKey(String sourceType, String targetKey, String shopCode, LocalDate date) {
        String shop = shopCode == null ? "" : shopCode.trim();
        String raw = sourceType + "|" + (targetKey == null ? "" : targetKey)
                + (shop.isEmpty() ? "" : "|" + shop) + "|" + date;
        return sha16(raw);
    }

    /** 旧版（未区分店铺）建议键，仅用于兼容升级前已入库的决策记录。 */
    static String legacySuggestionKey(String sourceType, String targetKey, LocalDate date) {
        return sha16(sourceType + "|" + (targetKey == null ? "" : targetKey) + "|" + date);
    }

    private static String sha16(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 16);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * 把一组建议幂等写入决策表。每条建议包含 sourceType / title / detail / targetType / targetKey / suggestedAction / baseline。
     * 返回 {created, skipped}。店铺口径独立建记录；升级前按旧键保存的店铺记录会原地改键而不是重复创建。
     */
    public Map<String, Object> recordSuggestions(LocalDate date, String shopCode, List<Map<String, Object>> suggestions) {
        int created = 0, skipped = 0;
        long now = clock.millis();
        String scope = shopCode == null ? "" : shopCode.trim();
        for (Map<String, Object> suggestion : suggestions) {
            String sourceType = str(suggestion.get("sourceType"));
            String targetKey = str(suggestion.get("targetKey"));
            String rowShop = scope;
            if (rowShop.isEmpty() && suggestion.get("baseline") instanceof Map<?, ?> baseline) {
                Object value = baseline.get("shop");
                rowShop = value == null ? "" : String.valueOf(value).trim();
            }
            String key = suggestionKey(sourceType, targetKey, rowShop, date);
            // 旧数据兼容：升级前按旧键保存的店铺建议优先原地改键复用，避免同一店铺建议出现新旧两条记录。
            if (adoptLegacyScopedRow(rowShop, sourceType, targetKey, date, now)) {
                created++;
                continue;
            }
            try {
                jdbc.update("INSERT INTO insight_decision(suggestion_key,source_type,title,detail,target_type,target_key,suggested_action,"
                                + "baseline_json,effect_status,status,created_date,created_time,review_date,updated_time) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        key, sourceType, InsightStore.truncate(str(suggestion.get("title")), 200),
                        str(suggestion.get("detail")), str(suggestion.get("targetType")), targetKey,
                        InsightStore.truncate(str(suggestion.get("suggestedAction")), 400),
                        JSON.toJSONString(suggestion.get("baseline")), "PENDING", "OPEN", date.toString(), now, null, now);
                created++;
            } catch (DuplicateKeyException ex) {
                skipped++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("created", created);
        result.put("skipped", skipped);
        return result;
    }

    /**
     * 兼容旧数据：旧版店铺建议使用未含店铺的旧键。全域先生成时也要为历史店铺记录改键，释放全域键。
     * 返回 true 仅表示当前店铺已复用旧记录，全域仍需继续插入。
     */
    private boolean adoptLegacyScopedRow(String shop, String sourceType, String targetKey, LocalDate date, long now) {
        String legacyKey = legacySuggestionKey(sourceType, targetKey, date);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id,baseline_json FROM insight_decision WHERE suggestion_key=?", legacyKey);
        for (Map<String, Object> row : rows) {
            String owner = baselineShop(row.get("baseline_json"));
            if (owner.isEmpty() || (!shop.isEmpty() && !owner.equals(shop))) continue;
            String newKey = suggestionKey(sourceType, targetKey, owner, date);
            long id = ((Number) row.get("id")).longValue();
            String move = "UPDATE insight_decision SET suggestion_key=?, updated_time=? WHERE suggestion_key=? AND id=?";
            try {
                return jdbc.update(move, newKey, now, legacyKey, id) == 1 && owner.equals(shop);
            } catch (DuplicateKeyException conflict) {
                // 新键已有独立决策，保留该记录作为店铺回填目标。旧记录改用唯一历史键，
                // 保留原 ID、状态和回看信息，同时释放全域键。并发迁移时只更新仍持有旧键的行。
                jdbc.update(move, "legacy:" + id, now, legacyKey, id);
                return false;
            }
        }
        return false;
    }

    private static String baselineShop(Object baselineJson) {
        if (baselineJson == null) return "";
        try {
            JSONObject obj = JSON.parseObject(String.valueOf(baselineJson));
            String shop = obj == null ? null : obj.getString("shop");
            return shop == null ? "" : shop.trim();
        } catch (RuntimeException ex) {
            return "";
        }
    }

    // ---------------- 查询与状态流转 ----------------

    public Map<String, Object> list(String status, String sourceType, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(size, 100));
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            where.append(" AND status=?");
            args.add(status.trim().toUpperCase(java.util.Locale.ROOT));
        }
        if (sourceType != null && !sourceType.isBlank()) {
            where.append(" AND source_type=?");
            args.add(sourceType.trim().toUpperCase(java.util.Locale.ROOT));
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM insight_decision" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(safeSize);
        pageArgs.add((long) (safePage - 1) * safeSize);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> raw : jdbc.query("SELECT * FROM insight_decision" + where + " ORDER BY created_time DESC, id DESC LIMIT ? OFFSET ?",
                mapper, pageArgs.toArray())) {
            rows.add(view(raw));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total == null ? 0L : total);
        result.put("page", safePage);
        result.put("size", safeSize);
        result.put("rows", rows);
        return result;
    }

    public Map<String, Object> get(long id) {
        Map<String, Object> raw = rawById(id);
        return raw == null ? null : view(raw);
    }

    /**
     * 给简报视图里的每条 suggestion 回填对应决策记录（decisionId / decisionStatus / effectStatus），
     * 便于前端直接展示采纳/拒绝按钮与当前处理状态。简报 data.suggestions 由服务端解析 JSON 得到，可原地写入。
     */
    @SuppressWarnings("unchecked")
    public void attachSuggestions(Map<String, Object> view) {
        if (view == null || !(view.get("data") instanceof Map<?, ?> data)) return;
        if (!(data.get("suggestions") instanceof List<?> list) || list.isEmpty()) return;
        Object dateObj = view.get("briefDate");
        if (dateObj == null) dateObj = data.get("date");
        if (dateObj == null) return;
        LocalDate date;
        try {
            date = LocalDate.parse(String.valueOf(dateObj));
        } catch (RuntimeException ex) {
            return;
        }
        String shop = str(view.get("shopCode")).trim();
        if (shop.isEmpty()) shop = str(data.get("shop")).trim();
        List<Map<String, Object>> suggestions = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?>)) continue;
            Map<String, Object> suggestion = (Map<String, Object>) item;
            suggestions.add(suggestion);
            String sourceType = str(suggestion.get("sourceType"));
            String targetKey = str(suggestion.get("targetKey"));
            String key = suggestionKey(sourceType, targetKey, shop, date);
            String legacyKey = legacySuggestionKey(sourceType, targetKey, date);
            keys.add(key);
            if (!legacyKey.equals(key)) keys.add(legacyKey);
        }
        if (keys.isEmpty()) return;
        String placeholders = String.join(",", java.util.Collections.nCopies(keys.size(), "?"));
        Map<String, Map<String, Object>> byKey = new java.util.HashMap<>();
        for (Map<String, Object> row : jdbc.query("SELECT * FROM insight_decision WHERE suggestion_key IN (" + placeholders + ")", mapper, keys.toArray())) {
            if (!shop.equals(baselineShop(row.get("baselineJson")))) continue;
            Map<String, Object> briefRow = new java.util.HashMap<>();
            briefRow.put("id", row.get("id"));
            briefRow.put("status", row.get("status"));
            briefRow.put("effectStatus", row.get("effectStatus"));
            briefRow.put("reviewDate", row.get("reviewDate"));
            byKey.put(str(row.get("suggestionKey")), briefRow);
        }
        for (Map<String, Object> suggestion : suggestions) {
            String sourceType = str(suggestion.get("sourceType"));
            String targetKey = str(suggestion.get("targetKey"));
            String key = suggestionKey(sourceType, targetKey, shop, date);
            String legacyKey = legacySuggestionKey(sourceType, targetKey, date);
            Map<String, Object> decision = byKey.get(key);
            if (decision == null && !legacyKey.equals(key)) decision = byKey.get(legacyKey);
            if (decision == null) continue;
            suggestion.put("decisionId", decision.get("id"));
            suggestion.put("decisionStatus", decision.get("status"));
            suggestion.put("effectStatus", decision.get("effectStatus"));
            suggestion.put("reviewDate", decision.get("reviewDate"));
        }
    }

    public Map<String, Object> adopt(long id, Long actor, String note, LocalDate today) {
        Map<String, Object> raw = require(id);
        if (!"OPEN".equals(raw.get("status"))) {
            throw new IllegalStateException("仅待处理的建议可以采纳，当前状态：" + raw.get("status"));
        }
        long now = clock.millis();
        String reviewDate = today.plusDays(settings.decisionReviewDays()).toString();
        jdbc.update("UPDATE insight_decision SET status='ADOPTED', decided_by=?, decided_time=?, note=?, review_date=?, updated_time=? WHERE id=? AND status='OPEN'",
                actor, now, InsightStore.truncate(note, 500), reviewDate, now, id);
        return get(id);
    }

    public Map<String, Object> reject(long id, Long actor, String note, LocalDate today) {
        Map<String, Object> raw = require(id);
        if (!"OPEN".equals(raw.get("status"))) {
            throw new IllegalStateException("仅待处理的建议可以拒绝，当前状态：" + raw.get("status"));
        }
        long now = clock.millis();
        jdbc.update("UPDATE insight_decision SET status='REJECTED', decided_by=?, decided_time=?, note=?, updated_time=? WHERE id=? AND status='OPEN'",
                actor, now, InsightStore.truncate(note, 500), now, id);
        return get(id);
    }

    /** 超过 expire.days 天仍未处理的建议自动置为 EXPIRED。 */
    public int expireOpen(LocalDate today) {
        String cutoff = today.minusDays(settings.decisionExpireDays()).toString();
        return jdbc.update("UPDATE insight_decision SET status='EXPIRED', updated_time=? WHERE status='OPEN' AND created_date < ?",
                clock.millis(), cutoff);
    }

    private Map<String, Object> rawById(long id) {
        List<Map<String, Object>> rows = jdbc.query("SELECT * FROM insight_decision WHERE id=?", mapper, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> require(long id) {
        Map<String, Object> raw = rawById(id);
        if (raw == null) throw new IllegalArgumentException("决策建议不存在：" + id);
        return raw;
    }

    // ---------------- 效果回看 ----------------

    public Map<String, Object> reviewDue(LocalDate today, boolean force) {
        List<Map<String, Object>> due;
        if (force) {
            due = jdbc.query("SELECT * FROM insight_decision WHERE status='ADOPTED' AND effect_status='PENDING' ORDER BY id", mapper);
        } else {
            due = jdbc.query("SELECT * FROM insight_decision WHERE status='ADOPTED' AND effect_status='PENDING' AND review_date<=? ORDER BY id",
                    mapper, today.toString());
        }
        int reviewed = 0, deferred = 0, improved = 0, noChange = 0, worsened = 0, insufficient = 0;
        long now = clock.millis();
        for (Map<String, Object> raw : due) {
            ReviewOutcome outcome = reviewOne(raw, today);
            if (outcome.deferred()) {
                jdbc.update("UPDATE insight_decision SET review_date=?, updated_time=? WHERE id=? AND effect_status='PENDING'",
                        today.plusDays(1).toString(), now, raw.get("id"));
                deferred++;
                continue;
            }
            jdbc.update("UPDATE insight_decision SET effect_status=?, after_json=?, effect_conclusion=?, reviewed_time=?, updated_time=? WHERE id=? AND effect_status='PENDING'",
                    outcome.effectStatus(), outcome.afterJson(), InsightStore.truncate(outcome.conclusion(), 500), now, now, raw.get("id"));
            reviewed++;
            switch (outcome.effectStatus()) {
                case "IMPROVED" -> improved++;
                case "NO_CHANGE" -> noChange++;
                case "WORSENED" -> worsened++;
                default -> insufficient++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("attempted", due.size());
        result.put("reviewed", reviewed);
        result.put("deferred", deferred);
        result.put("improved", improved);
        result.put("noChange", noChange);
        result.put("worsened", worsened);
        result.put("insufficient", insufficient);
        return result;
    }

    record ReviewOutcome(boolean deferred, String effectStatus, String afterJson, String conclusion) {}

    ReviewOutcome reviewOne(Map<String, Object> raw, LocalDate today) {
        JSONObject baseline;
        try {
            baseline = JSON.parseObject(str(raw.get("baselineJson")));
        } catch (RuntimeException ex) {
            baseline = null;
        }
        if (baseline == null) {
            return new ReviewOutcome(false, "INSUFFICIENT_DATA", "{}", "建议缺少基线数据，无法回看效果。");
        }
        String baselineBatch = baseline.getString("batchId");
        String latestBatch = dataCenterService.publishedBatch(null);
        if (latestBatch == null || latestBatch.equals(baselineBatch)) {
            // 没有更新的快照批次：保持 PENDING，顺延一天再回看
            return new ReviewOutcome(true, "PENDING", null, null);
        }
        String sourceType = str(raw.get("sourceType"));
        if (STOCK_SOURCES.contains(sourceType)) {
            return reviewStock(raw, baseline, latestBatch);
        }
        return reviewSales(raw, baseline, latestBatch, today);
    }

    private ReviewOutcome reviewStock(Map<String, Object> raw, JSONObject baseline, String latestBatch) {
        String sku = baseline.getString("skuCode");
        if (sku == null || sku.isBlank()) sku = str(raw.get("targetKey"));
        String shop = baseline.getString("shop") == null ? "" : baseline.getString("shop");
        int windowDays = baseline.getIntValue("windowDays") > 0 ? baseline.getIntValue("windowDays") : settings.replenishWindowDays();
        Map<String, Object> forecast = forecastService.forecast(windowDays, shop, latestBatch, null);
        Map<String, Object> afterRow = null;
        for (Object item : list(forecast.get("rows"))) {
            Map<String, Object> row = asMap(item);
            if (sku.equals(str(row.get("skuCode")))) {
                afterRow = row;
                break;
            }
        }
        if (afterRow == null) {
            return new ReviewOutcome(false, "INSUFFICIENT_DATA", JSON.toJSONString(Map.of("batchId", latestBatch, "skuCode", sku)),
                    "最新快照中该 SKU 在回看窗口内没有销量，无法计算可售天数。");
        }
        BigDecimal beforeDays = baseline.getBigDecimal("daysOfStock");
        BigDecimal afterDays = dec(afterRow.get("daysOfStock"));
        BigDecimal changeRate = beforeDays == null || beforeDays.signum() == 0 ? null
                : afterDays.subtract(beforeDays).divide(beforeDays, 4, RoundingMode.HALF_UP);
        String effect;
        if ("STOCK_OVERSTOCK".equals(str(raw.get("sourceType")))) {
            // 积压改善必须以“退出积压区间”为结果，可售天数继续上升或高位不变都不能算改善。
            BigDecimal overstockDays = BigDecimal.valueOf(settings.stockOverstockDays());
            if (afterDays.compareTo(overstockDays) <= 0) {
                effect = "IMPROVED";
            } else if (changeRate != null && changeRate.compareTo(EFFECT_THRESHOLD) >= 0) {
                effect = "WORSENED";
            } else {
                effect = "NO_CHANGE";
            }
        } else if (afterDays.compareTo(BigDecimal.valueOf(settings.stockShortageDays())) >= 0
                || (changeRate != null && changeRate.compareTo(EFFECT_THRESHOLD) >= 0)) {
            effect = "IMPROVED";
        } else if (changeRate != null && changeRate.compareTo(EFFECT_THRESHOLD.negate()) <= 0) {
            effect = "WORSENED";
        } else {
            effect = "NO_CHANGE";
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("batchId", latestBatch);
        after.put("skuCode", sku);
        after.put("availableStock", afterRow.get("availableStock"));
        after.put("avgDailySales", afterRow.get("avgDailySales"));
        after.put("daysOfStock", afterDays);
        after.put("riskLevel", afterRow.get("riskLevel"));
        after.put("suggestedQty", afterRow.get("suggestedQty"));
        after.put("changeRate", changeRate);
        StringBuilder conclusion = new StringBuilder();
        conclusion.append("采纳前预计可售 ").append(beforeDays == null ? "—" : beforeDays.toPlainString()).append(" 天");
        if (baseline.get("availableStock") != null) conclusion.append("（可用库存 ").append(baseline.get("availableStock")).append(" 件）");
        conclusion.append("；最新快照为 ").append(afterDays.toPlainString()).append(" 天（可用库存 ")
                .append(afterRow.get("availableStock")).append(" 件，风险 ").append(afterRow.get("riskLevel")).append("）");
        if (changeRate != null) conclusion.append("，变化 ").append(signedPercent(changeRate));
        conclusion.append("，判定：").append(effectLabel(effect)).append("。");
        return new ReviewOutcome(false, effect, JSON.toJSONString(after), conclusion.toString());
    }

    private ReviewOutcome reviewSales(Map<String, Object> raw, JSONObject baseline, String latestBatch, LocalDate today) {
        String sourceType = str(raw.get("sourceType"));
        String dateText = baseline.getString("date");
        String shop = baseline.getString("shop") == null ? "" : baseline.getString("shop");
        LocalDate anchor;
        try {
            anchor = LocalDate.parse(dateText);
        } catch (RuntimeException ex) {
            return new ReviewOutcome(false, "INSUFFICIENT_DATA", JSON.toJSONString(Map.of("batchId", latestBatch)),
                    "建议缺少异常日期，无法回看效果。");
        }
        // 回看窗口从异常次日开始；若采纳发生在异常次日之后，则从采纳日开始，避免使用采纳前的数据评价决策效果。
        LocalDate adoptionDate = adoptionDate(raw);
        LocalDate afterFrom = anchor.plusDays(1);
        if (adoptionDate != null && adoptionDate.isAfter(afterFrom)) afterFrom = adoptionDate;
        LocalDate afterTo = afterFrom.plusDays(AFTER_WINDOW_DAYS - 1L);
        // 快照同步开始时必须已经跨过窗口最后一天，零销量日也计入完整窗口。
        long cutoff = afterTo.plusDays(1).atStartOfDay(DataCenterService.ZONE).toInstant().toEpochMilli();
        if (!today.isAfter(afterTo)) return new ReviewOutcome(true, "PENDING", null, null);
        Map<String, Object> afterMetrics;
        try {
            afterMetrics = dataCenterService.metrics(afterFrom, afterTo, shop, latestBatch);
        } catch (RuntimeException ex) {
            return new ReviewOutcome(false, "INSUFFICIENT_DATA", JSON.toJSONString(Map.of("batchId", latestBatch)),
                    "最新快照无法计算回看窗口指标。");
        }
        Object snapshot = afterMetrics.get("snapshot");
        if (!(snapshot instanceof Map<?, ?> meta) || !(meta.get("started_at") instanceof Number started)
                || started.longValue() < cutoff) {
            return new ReviewOutcome(true, "PENDING", null, null);
        }
        BigDecimal afterOrders = dec(afterMetrics.get("paidOrders"));
        BigDecimal afterRefund = dec(afterMetrics.get("refundAmount"));
        if (afterOrders.signum() == 0 && afterRefund.signum() == 0) {
            return new ReviewOutcome(false, "INSUFFICIENT_DATA",
                    JSON.toJSONString(Map.of("batchId", latestBatch, "from", afterFrom.toString(), "to", afterTo.toString())),
                    "异常日之后的 " + AFTER_WINDOW_DAYS + " 天在最新快照中没有有效支付数据。");
        }
        JSONObject baseMetrics = baseline.getJSONObject("metrics");
        if (baseMetrics == null) baseMetrics = new JSONObject();

        String effect;
        BigDecimal changeRate = null;
        BigDecimal afterAvgNet = dec(afterMetrics.get("netSales")).divide(BigDecimal.valueOf(AFTER_WINDOW_DAYS), 2, RoundingMode.HALF_UP);
        BigDecimal baseNet = baseMetrics.getBigDecimal("netSales");
        BigDecimal baseRate = baseMetrics.getBigDecimal("refundRate");
        // DataCenterService.metrics 不直接返回退款率，这里按 成功退款 / 支付金额 现算回看窗口退款率
        BigDecimal afterPaid = dec(afterMetrics.get("paidAmount"));
        BigDecimal afterRate = afterPaid.signum() == 0 ? null : afterRefund.divide(afterPaid, 4, RoundingMode.HALF_UP);
        if (REFUND_SOURCES.contains(sourceType)) {
            if (baseRate == null || baseRate.signum() == 0 || afterRate == null) {
                return new ReviewOutcome(false, "INSUFFICIENT_DATA",
                        JSON.toJSONString(Map.of("batchId", latestBatch, "from", afterFrom.toString(), "to", afterTo.toString())),
                        "基线或回看窗口缺少可比较的退款率。");
            }
            changeRate = afterRate.subtract(baseRate).divide(baseRate, 4, RoundingMode.HALF_UP);
            if (changeRate.compareTo(EFFECT_THRESHOLD.negate()) <= 0) effect = "IMPROVED";
            else if (changeRate.compareTo(EFFECT_THRESHOLD) >= 0) effect = "WORSENED";
            else effect = "NO_CHANGE";
        } else {
            if (baseNet == null || baseNet.signum() == 0) {
                return new ReviewOutcome(false, "INSUFFICIENT_DATA",
                        JSON.toJSONString(Map.of("batchId", latestBatch, "from", afterFrom.toString(), "to", afterTo.toString())),
                        "基线净销售额为 0，无法计算变化幅度。");
            }
            changeRate = afterAvgNet.subtract(baseNet).divide(baseNet, 4, RoundingMode.HALF_UP);
            if (changeRate.compareTo(EFFECT_THRESHOLD) >= 0) effect = "IMPROVED";
            else if (changeRate.compareTo(EFFECT_THRESHOLD.negate()) <= 0) effect = "WORSENED";
            else effect = "NO_CHANGE";
        }

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("batchId", latestBatch);
        after.put("from", afterFrom.toString());
        after.put("to", afterTo.toString());
        after.put("windowDays", AFTER_WINDOW_DAYS);
        if (adoptionDate != null) after.put("adoptionDate", adoptionDate.toString());
        after.put("paidOrders", afterMetrics.get("paidOrders"));
        after.put("paidAmount", afterMetrics.get("paidAmount"));
        after.put("refundAmount", afterMetrics.get("refundAmount"));
        after.put("netSales", afterMetrics.get("netSales"));
        after.put("refundRate", afterRate);
        after.put("avgNetSales", afterAvgNet);
        after.put("changeRate", changeRate);

        StringBuilder conclusion = new StringBuilder();
        conclusion.append("异常日 ").append(anchor).append(" 净销售额 ").append(baseNet == null ? "—" : baseNet.toPlainString())
                .append(" 元、退款率 ").append(baseRate == null ? "—" : percent(baseRate));
        conclusion.append("；最新快照中采纳后（").append(afterFrom).append(" 至 ").append(afterTo)
                .append("，共 ").append(AFTER_WINDOW_DAYS).append(" 天）日均净销售额 ").append(afterAvgNet.toPlainString()).append(" 元、退款率 ")
                .append(afterRate == null ? "—" : percent(afterRate));
        conclusion.append("；变化 ").append(signedPercent(changeRate)).append("，判定：").append(effectLabel(effect)).append("。");
        return new ReviewOutcome(false, effect, JSON.toJSONString(after), conclusion.toString());
    }

    private static LocalDate adoptionDate(Map<String, Object> raw) {
        Object value = raw.get("decidedTime");
        Long millis = null;
        if (value instanceof Number n) {
            millis = n.longValue();
        } else if (value != null) {
            try {
                millis = Long.parseLong(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                millis = null;
            }
        }
        if (millis == null || millis <= 0) return null;
        return Instant.ofEpochMilli(millis).atZone(DataCenterService.ZONE).toLocalDate();
    }

    // ---------------- 视图与工具 ----------------

    static Map<String, Object> view(Map<String, Object> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", raw.get("id"));
        out.put("suggestionKey", raw.get("suggestionKey"));
        out.put("sourceType", raw.get("sourceType"));
        out.put("title", raw.get("title"));
        out.put("detail", raw.get("detail"));
        out.put("targetType", raw.get("targetType"));
        out.put("targetKey", raw.get("targetKey"));
        out.put("suggestedAction", raw.get("suggestedAction"));
        out.put("baseline", parseJson(raw.get("baselineJson")));
        out.put("after", parseJson(raw.get("afterJson")));
        out.put("effectStatus", raw.get("effectStatus"));
        out.put("effectConclusion", raw.get("effectConclusion"));
        out.put("status", raw.get("status"));
        out.put("createdDate", raw.get("createdDate"));
        out.put("createdTime", raw.get("createdTime"));
        out.put("decidedBy", raw.get("decidedBy"));
        out.put("decidedTime", raw.get("decidedTime"));
        out.put("note", raw.get("note"));
        out.put("reviewDate", raw.get("reviewDate"));
        out.put("reviewedTime", raw.get("reviewedTime"));
        out.put("updatedTime", raw.get("updatedTime"));
        return out;
    }

    private static Object parseJson(Object value) {
        if (value == null) return null;
        try {
            return JSON.parseObject(String.valueOf(value));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String effectLabel(String effect) {
        return switch (effect) {
            case "IMPROVED" -> "改善";
            case "NO_CHANGE" -> "无变化";
            case "WORSENED" -> "恶化";
            default -> "数据不足";
        };
    }

    private static String percent(BigDecimal ratio) {
        return ratio.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP).toPlainString() + "%";
    }

    private static String signedPercent(BigDecimal ratio) {
        BigDecimal value = ratio.multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP);
        return (value.signum() > 0 ? "+" : "") + value.toPlainString() + "%";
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

    private static List<Object> list(Object value) {
        return value instanceof List<?> l ? new ArrayList<>(l) : List.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }
}