package com.aierp.erp.insight;

import com.aierp.erp.notify.NotifierService;
import com.aierp.model.entity.SysMessage;
import com.aierp.service.ISysMessageService;
import com.aierp.sse.SseService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 发布到现有通知体系：sys_message 落库、SSE 推送到铃铛，需要时调用 NotifierService（飞书/钉钉/企微 Webhook）。
 * Webhook 失败时 notify_status=2，由现有 retryFailedNotify 定时任务重试；本地开源演示可用 mock-webhook 脚本验收。
 */
@Component
@RequiredArgsConstructor
public class SpringAlertPublisher implements AlertPublisher {
    private final ISysMessageService messageService;
    private final NotifierService notifierService;
    private final SseService sseService;

    @Override
    public void publish(String type, String level, String title, String content, String link, boolean needNotify) {
        SysMessage message = new SysMessage();
        message.setType(type);
        message.setLevel(level);
        message.setTitle(title);
        message.setContent(content);
        message.setLink(link);
        message.setSource("insight");
        message.setIsRead(0);
        message.setNeedNotify(needNotify ? 1 : 0);
        message.setNotifyStatus(0);
        message.setCreatedTime(LocalDateTime.now());
        messageService.save(message);

        if (needNotify) {
            boolean delivered = notifierService.notifyAll(title, content);
            message.setNotifyStatus(delivered ? 1 : 2);
            message.setNotifyTime(LocalDateTime.now());
            messageService.save(message);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", message.getId());
        payload.put("type", type);
        payload.put("level", level);
        payload.put("title", title);
        payload.put("content", content);
        payload.put("link", link);
        sseService.broadcastMessage("message", payload);
    }
}