package com.aierp.erp.controller;

import com.aierp.security.common.SecurityUtils;
import com.aierp.sse.SseService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

/**
 * 实时消息推送（SSE）
 */
@Slf4j
@AllArgsConstructor
@RestController
public class NotifyController {

    private final SseService sseService;

    @GetMapping(value = "/api/erp-api/sse/notify_msg", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter handleSse() {
        long userId = SecurityUtils.getUserId();
        String clientId = "u" + userId + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        log.info("SSE 连接建立: userId={}", userId);
        return sseService.createConnection(clientId, userId);
    }
}
