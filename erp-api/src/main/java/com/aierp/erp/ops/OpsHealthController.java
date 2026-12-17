package com.aierp.erp.ops;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** 运维监控入口：/live 只判断进程存活，/health 聚合依赖与快照状态（无敏感信息）。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/ops")
public class OpsHealthController {
    private final OpsHealthService healthService;

    @GetMapping("/health/live")
    public Map<String, Object> live() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "UP");
        out.put("timestamp", System.currentTimeMillis());
        return out;
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        Map<String, Object> body = healthService.health();
        HttpStatus http = "DOWN".equals(body.get("status")) ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.OK;
        return ResponseEntity.status(http).body(body);
    }
}