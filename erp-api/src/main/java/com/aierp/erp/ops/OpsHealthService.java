package com.aierp.erp.ops;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运行健康检查：数据库、Redis、最近一次数据中台同步与 JVM 堆。
 * 输出仅含状态、耗时与聚合时间，不包含连接串、账号、密码或 SQL 错误。
 */
@Service
public class OpsHealthService {
    private final JdbcTemplate jdbc;
    private final RedisTemplate<String, String> redisTemplate;
    @Value("${ops.monitor.snapshot-max-age-hours:48}")
    private long snapshotMaxAgeHours = 48;
    @Value("${ops.monitor.heap-warn-percent:85}")
    private int heapWarnPercent = 85;

    @Autowired
    public OpsHealthService(JdbcTemplate jdbc, ObjectProvider<RedisTemplate<String, String>> redisProvider) {
        this(jdbc, redisProvider.getIfAvailable());
    }

    /** 测试可直接传入 Redis 模板；生产由 Spring 注入。 */
    public OpsHealthService(JdbcTemplate jdbc, RedisTemplate<String, String> redisTemplate) {
        this.jdbc = jdbc;
        this.redisTemplate = redisTemplate;
    }

    public Map<String, Object> health() {
        Map<String, Object> checks = new LinkedHashMap<>();
        Map<String, Object> db = checkDatabase();
        checks.put("database", db);
        checks.put("redis", checkRedis());
        checks.put("dataCenter", checkDataCenter());

        Runtime runtime = Runtime.getRuntime();
        long used = runtime.totalMemory() - runtime.freeMemory();
        long max = runtime.maxMemory();
        int heapPercent = max <= 0 ? 0 : (int) Math.min(100, Math.round(used * 100.0 / max));
        Map<String, Object> jvm = new LinkedHashMap<>();
        jvm.put("heapUsedMb", used / 1024 / 1024);
        jvm.put("heapMaxMb", max / 1024 / 1024);
        jvm.put("heapUsedPercent", heapPercent);
        jvm.put("uptimeSeconds", ManagementFactory.getRuntimeMXBean().getUptime() / 1000);
        jvm.put("availableProcessors", runtime.availableProcessors());

        String status = "UP";
        String reason = "正常";
        if (!"UP".equals(db.get("status"))) {
            status = "DOWN";
            reason = "数据库不可用";
        } else if ("DOWN".equals(((Map<?, ?>) checks.get("redis")).get("status"))) {
            status = "DEGRADED";
            reason = "Redis 不可用";
        } else if (!"OK".equals(((Map<?, ?>) checks.get("dataCenter")).get("status"))) {
            status = "DEGRADED";
            reason = "数据中台同步异常或快照过期";
        } else if (heapPercent >= heapWarnPercent) {
            status = "DEGRADED";
            reason = "JVM 堆使用率过高";
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", status);
        out.put("reason", reason);
        out.put("service", "ai-erp-api");
        out.put("timestamp", System.currentTimeMillis());
        out.put("checks", checks);
        out.put("jvm", jvm);
        return out;
    }

    private Map<String, Object> checkDatabase() {
        long start = System.currentTimeMillis();
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            return check("UP", System.currentTimeMillis() - start, null);
        } catch (RuntimeException ex) {
            return check("DOWN", System.currentTimeMillis() - start, "数据库连接检查失败");
        }
    }

    private Map<String, Object> checkRedis() {
        if (redisTemplate == null) return check("NOT_CONFIGURED", 0, "未配置 Redis 连接");
        long start = System.currentTimeMillis();
        try {
            var factory = redisTemplate.getConnectionFactory();
            if (factory == null) return check("NOT_CONFIGURED", 0, "未配置 Redis 连接");
            try (var connection = factory.getConnection()) {
                String pong = connection.ping();
                boolean up = pong != null && pong.toUpperCase().contains("PONG");
                return check(up ? "UP" : "DOWN", System.currentTimeMillis() - start, up ? null : "Redis PING 响应异常");
            }
        } catch (RuntimeException ex) {
            return check("DOWN", System.currentTimeMillis() - start, "Redis 连接检查失败");
        }
    }

    private Map<String, Object> checkDataCenter() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            List<Map<String, Object>> jobs = jdbc.queryForList(
                    "SELECT id,status,started_at,finished_at,mode,row_count,issue_count FROM dc_job ORDER BY started_at DESC LIMIT 1");
            if (jobs.isEmpty()) {
                out.put("status", "EMPTY");
                out.put("reason", "尚无同步任务");
                return out;
            }
            var latest = jobs.get(0);
            String jobStatus = String.valueOf(latest.get("status"));
            long finished = number(latest.get("finished_at"));
            long ageMs = finished > 0 ? Math.max(0, System.currentTimeMillis() - finished) : -1;
            out.put("lastJobId", latest.get("id"));
            out.put("lastJobStatus", jobStatus);
            out.put("lastMode", latest.get("mode"));
            out.put("lastFinishedAt", finished > 0 ? finished : null);
            out.put("snapshotAgeMinutes", ageMs >= 0 ? ageMs / 60000 : null);
            if ("FAILED".equals(jobStatus)) {
                out.put("status", "FAILED");
                out.put("reason", "最近一次同步失败，旧快照继续服务");
            } else if ("RUNNING".equals(jobStatus)) {
                out.put("status", "RUNNING");
                out.put("reason", "同步任务运行中");
            } else if (finished <= 0 || ageMs > Math.max(1, snapshotMaxAgeHours) * 3600_000L) {
                out.put("status", "STALE");
                out.put("reason", "最近成功快照超过 " + Math.max(1, snapshotMaxAgeHours) + " 小时未更新");
            } else {
                out.put("status", "OK");
            }
            return out;
        } catch (RuntimeException ex) {
            out.put("status", "EMPTY");
            out.put("reason", "数据中台表尚未初始化");
            return out;
        }
    }

    private static Map<String, Object> check(String status, long latencyMs, String reason) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", status);
        out.put("latencyMs", latencyMs);
        if (reason != null) out.put("reason", reason);
        return out;
    }

    private static long number(Object value) {
        if (value == null) return 0;
        return ((Number) value).longValue();
    }
}