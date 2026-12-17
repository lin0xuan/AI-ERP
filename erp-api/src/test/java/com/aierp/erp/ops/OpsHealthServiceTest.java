package com.aierp.erp.ops;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OpsHealthServiceTest {
    JdbcTemplate jdbc() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        return new JdbcTemplate(ds);
    }

    void job(JdbcTemplate jdbc, String id, String status, long finished) {
        jdbc.execute("CREATE TABLE IF NOT EXISTS dc_job(id VARCHAR(36) PRIMARY KEY,status VARCHAR(20),started_at BIGINT,finished_at BIGINT,mode VARCHAR(16),row_count BIGINT,issue_count BIGINT)");
        jdbc.update("MERGE INTO dc_job(id,status,started_at,finished_at,mode,row_count,issue_count) VALUES(?,?,?,?,?,?,?)",
                id, status, finished - 1000, finished, "INCREMENTAL", 10, 0);
    }

    @Test void healthyWhenDatabaseJobFreshAndRedisPong() {
        JdbcTemplate jdbc = jdbc();
        job(jdbc, "b1", "SUCCESS", System.currentTimeMillis() - 60_000);
        @SuppressWarnings("unchecked")
        var redis = (org.springframework.data.redis.core.RedisTemplate<String, String>) mock(org.springframework.data.redis.core.RedisTemplate.class);
        var factory = mock(org.springframework.data.redis.connection.RedisConnectionFactory.class);
        var connection = mock(org.springframework.data.redis.connection.RedisConnection.class);
        when(redis.getConnectionFactory()).thenReturn(factory);
        when(factory.getConnection()).thenReturn(connection);
        when(connection.ping()).thenReturn("PONG");
        var health = new OpsHealthService(jdbc, redis).health();
        assertEquals("UP", health.get("status"));
        assertEquals("OK", ((Map<?, ?>) ((Map<?, ?>) health.get("checks")).get("dataCenter")).get("status"));
        assertEquals("UP", ((Map<?, ?>) ((Map<?, ?>) health.get("checks")).get("redis")).get("status"));
        assertFalse(health.toString().toLowerCase().contains("password"));
    }

    @Test void failedOrStaleSyncDegradesAndBrokenDatabaseIsDown() {
        JdbcTemplate jdbc = jdbc();
        job(jdbc, "bad", "FAILED", System.currentTimeMillis());
        var degraded = new OpsHealthService(jdbc, (org.springframework.data.redis.core.RedisTemplate<String, String>) null).health();
        assertEquals("DEGRADED", degraded.get("status"));
        var dc = (Map<?, ?>) ((Map<?, ?>) degraded.get("checks")).get("dataCenter");
        assertEquals("FAILED", dc.get("status"));
        assertTrue(String.valueOf(dc.get("reason")).contains("旧快照"));
        // 将最近任务换成很久以前成功：判定 STALE
        jdbc.update("DELETE FROM dc_job");
        job(jdbc, "old", "SUCCESS", System.currentTimeMillis() - 72 * 3600_000L);
        var stale = new OpsHealthService(jdbc, (org.springframework.data.redis.core.RedisTemplate<String, String>) null).health();
        assertEquals("STALE", ((Map<?, ?>) ((Map<?, ?>) stale.get("checks")).get("dataCenter")).get("status"));
        JdbcTemplate broken = mock(JdbcTemplate.class);
        when(broken.queryForObject("SELECT 1", Integer.class)).thenThrow(new RuntimeException("connection refused: secret-url"));
        when(broken.queryForList(anyString())).thenReturn(java.util.List.of());
        var down = new OpsHealthService(broken, (org.springframework.data.redis.core.RedisTemplate<String, String>) null).health();
        assertEquals("DOWN", down.get("status"));
        assertFalse(down.toString().contains("secret-url"));
        assertEquals(503, new OpsHealthController(new OpsHealthService(broken, (org.springframework.data.redis.core.RedisTemplate<String, String>) null))
                .health().getStatusCode().value());
    }

    @Test void redisFailureDegradesButDoesNotMarkDatabaseDown() {
        JdbcTemplate jdbc = jdbc();
        job(jdbc, "ok", "SUCCESS", System.currentTimeMillis());
        @SuppressWarnings("unchecked")
        var redis = (org.springframework.data.redis.core.RedisTemplate<String, String>) mock(org.springframework.data.redis.core.RedisTemplate.class);
        when(redis.getConnectionFactory()).thenThrow(new IllegalStateException("redis secret host should not leak"));
        var result = new OpsHealthService(jdbc, redis).health();
        assertEquals("DEGRADED", result.get("status"));
        assertEquals("DOWN", ((Map<?, ?>) ((Map<?, ?>) result.get("checks")).get("redis")).get("status"));
        assertFalse(result.toString().contains("secret host"));
        assertEquals("UP", new OpsHealthController(new OpsHealthService(jdbc, redis)).live().get("status"));
    }
}