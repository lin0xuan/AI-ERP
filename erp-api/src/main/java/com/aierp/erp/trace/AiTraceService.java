package com.aierp.erp.trace;

import com.aierp.erp.memory.MemoryPolicy;
import com.alibaba.fastjson2.JSON;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Service;

import java.sql.DatabaseMetaData;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class AiTraceService {
    private static final Set<String> DOCUMENT_KINDS = Set.of("PURCHASE", "RECEIPT", "ISSUE", "ADJUSTMENT", "VALUATION", "TRANSFER");
    private final JdbcTemplate jdbc;
    @Value("${ai.trace.initialize-schema:true}")
    private boolean init = true;

    public AiTraceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void schema() {
        if (init) {
            new ResourceDatabasePopulator(new ClassPathResource("db/ai-trace.sql"))
                    .execute(Objects.requireNonNull(jdbc.getDataSource()));
            ensureLatencyColumns();
        }
    }

    /** 已有库升级：幂等补齐延迟观测列，失败不阻塞服务启动（主流程仍可记录 trace）。 */
    private void ensureLatencyColumns() {
        addColumnIfMissing("total_ms", "BIGINT");
        addColumnIfMissing("first_token_ms", "BIGINT");
        addColumnIfMissing("tool_ms", "BIGINT");
        addColumnIfMissing("model_ms", "BIGINT");
        addColumnIfMissing("tool_calls", "INT");
        addColumnIfMissing("cache_hits", "INT");
    }

    private void addColumnIfMissing(String column, String ddl) {
        try {
            Boolean exists = jdbc.execute((ConnectionCallback<Boolean>) connection -> {
                DatabaseMetaData meta = connection.getMetaData();
                for (String table : new String[]{"ai_trace_run", "AI_TRACE_RUN"}) {
                    for (String col : new String[]{column, column.toUpperCase(Locale.ROOT)}) {
                        try (var rs = meta.getColumns(null, null, table, col)) {
                            if (rs.next()) return true;
                        }
                    }
                }
                return false;
            });
            if (!Boolean.TRUE.equals(exists)) jdbc.execute("ALTER TABLE ai_trace_run ADD COLUMN " + column + " " + ddl);
        } catch (RuntimeException ignored) { }
    }

    public record Latency(long totalMs, long firstTokenMs, long toolMs, long modelMs, int toolCalls, int cacheHits) {}

    public String start(long user, String session, String input, String model) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ai_trace_run(id,user_id,session_id,input_text,status,model,started_at,finished_at,error_message,output_text) VALUES(?,?,?,?,?,?,?,?,?,?)",
                id, user, session, clip(MemoryPolicy.redact(input), 20000), "RUNNING", model, System.currentTimeMillis(), null, null, null);
        return id;
    }

    public String event(String run, int step, String type, String name, String input) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ai_trace_event(id,run_id,step_no,type,name,status,input_text,output_text,started_at,finished_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
                id, run, step, type, clip(name, 128), "RUNNING", clip(MemoryPolicy.redact(input), 20000), null, System.currentTimeMillis(), null);
        return id;
    }

    public void finishEvent(String id, String output, String status) {
        if (id == null) return;
        jdbc.update("UPDATE ai_trace_event SET output_text=?,status=?,finished_at=? WHERE id=? AND status='RUNNING'",
                clip(MemoryPolicy.redact(output), 20000), status, System.currentTimeMillis(), id);
    }

    /** Records a tool step and, on completion, the business documents found in its result. */
    public void noteTool(String run, int step, String name, String status, String input, String output) {
        if ("running".equals(status)) {
            event(run, step, "TOOL", name, input);
            return;
        }
        jdbc.update("UPDATE ai_trace_event SET output_text=?,status=?,finished_at=? WHERE run_id=? AND step_no=? AND type='TOOL' AND status='RUNNING'",
                clip(MemoryPolicy.redact(output), 20000), "failed".equals(status) ? "FAILED" : "COMPLETED", System.currentTimeMillis(), run, step);
        if ("completed".equals(status)) rememberLinks(run, output);
    }

    public void finish(String run, String output, String status, String error) {
        finish(run, output, status, error, null);
    }

    /** 收尾时一次性写入延迟拆分；旧调用方传 null 时保持兼容。 */
    public void finish(String run, String output, String status, String error, Latency latency) {
        String message = error == null ? null : clip(error, 500);
        if (latency == null) {
            jdbc.update("UPDATE ai_trace_run SET output_text=?,status=?,finished_at=?,error_message=? WHERE id=? AND status='RUNNING'",
                    clip(MemoryPolicy.redact(output), 20000), status, System.currentTimeMillis(), message, run);
            return;
        }
        jdbc.update("UPDATE ai_trace_run SET output_text=?,status=?,finished_at=?,error_message=?,total_ms=?,first_token_ms=?,tool_ms=?,model_ms=?,tool_calls=?,cache_hits=? WHERE id=? AND status='RUNNING'",
                clip(MemoryPolicy.redact(output), 20000), status, System.currentTimeMillis(), message,
                latency.totalMs(), latency.firstTokenMs(), latency.toolMs(), latency.modelMs(), latency.toolCalls(), latency.cacheHits(), run);
    }

    /** 当前用户最近 runs 的延迟汇总：首 token、总耗时、工具耗时、模型耗时、工具调用次数与缓存命中。 */
    public Map<String, Object> latencySummary(long user, String session, int days) {
        int boundedDays = Math.max(1, Math.min(90, days));
        long since = System.currentTimeMillis() - boundedDays * 86400_000L;
        String normalizedSession = session == null || session.isBlank() ? null : session;
        var rows = jdbc.queryForList("SELECT total_ms,first_token_ms,tool_ms,model_ms,tool_calls,cache_hits,status FROM ai_trace_run "
                        + "WHERE user_id=? AND started_at>=? AND total_ms IS NOT NULL AND (? IS NULL OR session_id=?) ORDER BY started_at DESC LIMIT 1000",
                user, since, normalizedSession, normalizedSession);
        List<Long> totals = new ArrayList<>(), firstTokens = new ArrayList<>(), toolTimes = new ArrayList<>(), modelTimes = new ArrayList<>();
        long toolCalls = 0, cacheHits = 0, failed = 0;
        for (var row : rows) {
            totals.add(longValue(row.get("total_ms")));
            firstTokens.add(longValue(row.get("first_token_ms")));
            toolTimes.add(longValue(row.get("tool_ms")));
            modelTimes.add(longValue(row.get("model_ms")));
            toolCalls += longValue(row.get("tool_calls"));
            cacheHits += longValue(row.get("cache_hits"));
            if (!"COMPLETED".equals(String.valueOf(row.get("status")))) failed++;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("days", boundedDays);
        result.put("sessionId", normalizedSession);
        result.put("runs", rows.size());
        result.put("failed", failed);
        result.put("avgToolCalls", round(rows.isEmpty() ? 0 : toolCalls / (double) rows.size()));
        result.put("cacheHits", cacheHits);
        result.put("total", stats(totals));
        result.put("firstToken", stats(firstTokens));
        result.put("tool", stats(toolTimes));
        result.put("model", stats(modelTimes));
        return result;
    }

    private static long longValue(Object value) {
        if (value == null) return 0;
        return ((Number) value).longValue();
    }

    private static Map<String, Object> stats(List<Long> values) {
        if (values.isEmpty()) return Map.of("avg", 0, "p50", 0, "p95", 0, "max", 0);
        List<Long> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.naturalOrder());
        double avg = values.stream().mapToLong(Long::longValue).average().orElse(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("avg", round(avg));
        out.put("p50", percentile(sorted, 0.50));
        out.put("p95", percentile(sorted, 0.95));
        out.put("max", sorted.get(sorted.size() - 1));
        return out;
    }

    private static long percentile(List<Long> sorted, double p) {
        int index = Math.min(sorted.size() - 1, Math.max(0, (int) Math.ceil(p * sorted.size()) - 1));
        return sorted.get(index);
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    public Map<String, Object> run(long user, String id) {
        var rows = jdbc.queryForList("SELECT * FROM ai_trace_run WHERE id=? AND user_id=?", id, user);
        if (rows.isEmpty()) throw new IllegalArgumentException("Trace不存在");
        var result = new LinkedHashMap<>(rows.get(0));
        result.put("events", jdbc.queryForList("SELECT * FROM ai_trace_event WHERE run_id=? ORDER BY step_no,started_at", id));
        result.put("toolCalls", jdbc.queryForList("SELECT id,step_no,tool_name,status,arguments,result,created_at,updated_at FROM ai_memory_work WHERE user_id=? AND run_id=? AND tool_name<>'__turn__' ORDER BY step_no,created_at", user, id));
        result.put("links", jdbc.queryForList("SELECT kind,business_id,label,created_at FROM ai_trace_link WHERE run_id=? ORDER BY created_at,kind,business_id", id));
        return result;
    }

    public List<Map<String, Object>> list(long user, String session) {
        if (session != null && session.isBlank()) session = null;
        return jdbc.queryForList("SELECT id,session_id,status,model,started_at,finished_at,error_message,LEFT(input_text,80) AS input_preview FROM ai_trace_run WHERE user_id=? AND (? IS NULL OR session_id=?) ORDER BY started_at DESC LIMIT 100",
                user, session, session);
    }

    public static List<Map<String, String>> businessLinks(String json) {
        if (json == null || json.isBlank()) return List.of();
        Object parsed;
        try {
            parsed = JSON.parse(json);
        } catch (RuntimeException ex) {
            return List.of();
        }
        var found = new ArrayList<Map<String, String>>();
        boolean broad = parsed instanceof List<?> list && list.size() > 3;
        walk(parsed, found, broad);
        var distinct = new ArrayList<Map<String, String>>();
        var seen = new java.util.HashSet<String>();
        for (var link : found) {
            if (seen.add(link.get("kind") + ":" + link.get("businessId")) && distinct.size() < 8) distinct.add(link);
        }
        return distinct;
    }

    private void rememberLinks(String run, String output) {
        for (var link : businessLinks(output)) {
            try {
                jdbc.update("INSERT INTO ai_trace_link(id,run_id,kind,business_id,label,created_at) VALUES(?,?,?,?,?,?)",
                        UUID.randomUUID().toString(), run, link.get("kind"), link.get("businessId"), link.get("label"), System.currentTimeMillis());
            } catch (DataIntegrityViolationException ignored) {
                // The same document can appear in more than one tool result.
            }
        }
    }

    private static void walk(Object node, List<Map<String, String>> found, boolean broad) {
        if (node instanceof Map<?, ?> map) {
            boolean document = isDocument(map);
            if (!broad || map.get("purchase_id") != null || map.get("purchaseId") != null || document) {
                addId(found, "PURCHASE", first(map, "purchase_id", "purchaseId"), "采购单");
                if (document) addId(found, "DOCUMENT", map.get("id"), String.valueOf(map.get("kind")));
            }
            if (!broad) addId(found, "INVENTORY", first(map, "inventory_id", "inventoryId"), "库存");
            for (Object value : map.values()) walk(value, found, broad);
        } else if (node instanceof List<?> list) {
            for (Object value : list) walk(value, found, broad);
        }
    }

    private static boolean isDocument(Map<?, ?> map) {
        Object kind = map.get("kind");
        Object id = map.get("id");
        return kind != null && DOCUMENT_KINDS.contains(kind.toString()) && id != null && id.toString().length() >= 32;
    }

    private static Object first(Map<?, ?> map, String... keys) {
        for (String key : keys) if (map.get(key) != null) return map.get(key);
        return null;
    }

    private static void addId(List<Map<String, String>> found, String kind, Object id, String label) {
        if (id == null) return;
        String text = id.toString();
        if (text.isBlank() || "0".equals(text) || text.length() > 64) return;
        found.add(Map.of("kind", kind, "businessId", text, "label", label + " " + text));
    }

    private static String clip(String text, int max) {
        if (text == null) return null;
        return text.length() <= max ? text : text.substring(0, max);
    }
}
