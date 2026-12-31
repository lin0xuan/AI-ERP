package com.aierp.erp.controller;

import com.aierp.security.common.SecurityUtils;
import com.aierp.common.AjaxResult;
import com.aierp.security.service.SseTicketService;
import java.util.Map;
import com.aierp.sse.SseService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;
import com.aierp.security.annotation.AuthenticatedOnly;

/**
 * 实时消息推送（SSE）
 */
@Slf4j
@AllArgsConstructor
@RestController
public class NotifyController {

    private final SseService sseService;
    private final SseTicketService sseTicketService;

    @AuthenticatedOnly(reason = "订阅当前登录用户本人的实时消息推送 SSE 通道，登录认证后建立连接")
    @GetMapping(value = "/api/erp-api/sse/notify_msg", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter handleSse() {
        long userId = SecurityUtils.getUserId();
        String clientId = "u" + userId + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        log.info("SSE 连接建立: userId={}", userId);
        return sseService.createConnection(clientId, userId);
    }

    @AuthenticatedOnly(reason = "登录用户申请本人 SSE 一次性短期票据（90秒有效、单次消费），替代 URL 拼接长期 token")
    @GetMapping(value = "/api/erp-api/sse/ticket")
    public AjaxResult issueSseTicket() {
        Long userId = SecurityUtils.getUserId();
        String ticket = sseTicketService.issueTicket(userId);
        return AjaxResult.success(Map.of("ticket", ticket, "expiresIn", SseTicketService.TTL_SECONDS));
    }
}
