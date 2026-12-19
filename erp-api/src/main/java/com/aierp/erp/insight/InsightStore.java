package com.aierp.erp.insight;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 主动经营分析的持久化入口：负责建表（幂等）与简报、预警去重记录读写。
 * 决策表由 {@link DecisionService} 读写，但依赖本 Bean 以保证建表先于使用。
 */
@Component
public class InsightStore {
    private final JdbcTemplate jdbc;
    private final boolean initializeSchema;
    private volatile boolean initialized;

    private final RowMapper<Map<String, Object>> briefMapper = (rs, rowNum) -> {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", rs.getLong("id"));
        row.put("briefDate", rs.getString("brief_date"));
        row.put("shopCode", rs.getString("shop_code"));
        row.put("batchId", rs.getString("batch_id"));
        row.put("status", rs.getString("status"));
        row.put("dataJson", rs.getString("data_json"));
        row.put("narrative", rs.getString("narrative"));
        row.put("adviceMode", rs.getString("advice_mode"));
        row.put("model", rs.getString("model"));
        row.put("elapsedMs", rs.getLong("elapsed_ms"));
        row.put("fallbackReason", rs.getString("fallback_reason"));
        row.put("createdTime", rs.getLong("created_time"));
        row.put("updatedTime", rs.getLong("updated_time"));
        return row;
    };

    public InsightStore(JdbcTemplate jdbc, @Value("${insight.initialize-schema:true}") boolean initializeSchema) {
        this.jdbc = jdbc;
        this.initializeSchema = initializeSchema;
    }

    @PostConstruct
    public void initialize() {
        if (!initializeSchema || initialized) return;
        synchronized (this) {
            if (initialized) return;
            new ResourceDatabasePopulator(new ClassPathResource("db/insight.sql"))
                    .execute(Objects.requireNonNull(jdbc.getDataSource()));
            initialized = true;
        }
    }

    // ---------- 经营简报 ----------

    public Map<String, Object> findBrief(String briefDate, String shopCode, String batchId) {
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT * FROM insight_brief WHERE brief_date=? AND shop_code=? AND batch_id=?",
                briefMapper, briefDate, shopCode, batchId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Map<String, Object> latestBrief(String shopCode) {
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT * FROM insight_brief WHERE shop_code=? ORDER BY brief_date DESC, created_time DESC LIMIT 1",
                briefMapper, shopCode);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 指定批次下最新一份简报（严格按 batch_id 过滤，不跨批次回退）。 */
    public Map<String, Object> latestBriefByBatch(String shopCode, String batchId) {
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT * FROM insight_brief WHERE shop_code=? AND batch_id=? ORDER BY brief_date DESC, created_time DESC LIMIT 1",
                briefMapper, shopCode, batchId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Map<String, Object> findBriefAnyBatch(String briefDate, String shopCode) {
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT * FROM insight_brief WHERE brief_date=? AND shop_code=? ORDER BY created_time DESC LIMIT 1",
                briefMapper, briefDate, shopCode);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<Map<String, Object>> listBriefs(int limit) {
        int size = Math.max(1, Math.min(limit, 100));
        return jdbc.query(
                "SELECT * FROM insight_brief ORDER BY brief_date DESC, created_time DESC LIMIT " + size,
                briefMapper);
    }

    /**
     * 写入简报；若唯一键 (brief_date, shop_code, batch_id) 已存在则返回 false（幂等，不覆盖已有内容）。
     */
    public boolean insertBrief(String briefDate, String shopCode, String batchId, String status, String dataJson,
                               String narrative, String adviceMode, String model, long elapsedMs,
                               String fallbackReason, long now) {
        try {
            jdbc.update("INSERT INTO insight_brief(brief_date,shop_code,batch_id,status,data_json,narrative,advice_mode,model,elapsed_ms,fallback_reason,created_time,updated_time) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                    briefDate, shopCode, batchId, status, dataJson, narrative, adviceMode, model, elapsedMs,
                    truncate(fallbackReason, 300), now, now);
            return true;
        } catch (DataIntegrityViolationException ex) {
            return false;
        }
    }

    /** 对外返回的简报视图：元信息 + 结构化数据 + 叙事。 */
    public static Map<String, Object> briefView(Map<String, Object> row) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.get("id"));
        view.put("briefDate", row.get("briefDate"));
        view.put("shopCode", row.get("shopCode"));
        view.put("batchId", row.get("batchId"));
        view.put("status", row.get("status"));
        view.put("adviceMode", row.get("adviceMode"));
        view.put("model", row.get("model"));
        view.put("elapsedMs", row.get("elapsedMs"));
        view.put("fallbackReason", row.get("fallbackReason"));
        view.put("createdTime", row.get("createdTime"));
        view.put("narrative", row.get("narrative"));
        Object dataJson = row.get("dataJson");
        if (dataJson != null) {
            try {
                JSONObject data = JSON.parseObject(String.valueOf(dataJson));
                view.put("data", data);
            } catch (RuntimeException ex) {
                view.put("data", null);
            }
        }
        return view;
    }

    /** 列表视图：不携带体量较大的 data_json，只保留叙事预览。 */
    public static Map<String, Object> briefListItem(Map<String, Object> row) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.get("id"));
        view.put("briefDate", row.get("briefDate"));
        view.put("shopCode", row.get("shopCode"));
        view.put("batchId", row.get("batchId"));
        view.put("status", row.get("status"));
        view.put("adviceMode", row.get("adviceMode"));
        view.put("model", row.get("model"));
        view.put("elapsedMs", row.get("elapsedMs"));
        view.put("createdTime", row.get("createdTime"));
        String narrative = row.get("narrative") == null ? "" : String.valueOf(row.get("narrative"));
        view.put("narrativePreview", narrative.length() <= 160 ? narrative : narrative.substring(0, 160) + "…");
        return view;
    }

    // ---------- 主动预警去重 ----------

    /** 原子占位：同一 dedupeKey 仅首次返回 true，其余（含并发与重启后）返回 false。 */
    public boolean claimAlert(String dedupeKey, long now) {
        try {
            jdbc.update("INSERT INTO insight_alert_log(dedupe_key, created_time) VALUES(?,?)", dedupeKey, now);
            return true;
        } catch (DataIntegrityViolationException ex) {
            return false;
        }
    }

    public List<String> alertKeys() {
        return new ArrayList<>(jdbc.queryForList("SELECT dedupe_key FROM insight_alert_log ORDER BY created_time", String.class));
    }

    static String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}