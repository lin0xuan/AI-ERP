package com.aierp.erp.insight;

import com.aierp.erp.notify.NotifierService;
import com.aierp.model.entity.SysMessage;
import com.aierp.model.entity.SysUser;
import com.aierp.service.ISysMessageService;
import com.aierp.service.ISysUserService;
import com.aierp.service.SysPermissionService;
import com.aierp.sse.SseService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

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
    private final ISysUserService userService;
    private final SysPermissionService permissionService;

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
            if (!notifierService.hasEnabledChannels()) {
                // 未配置外部渠道：保留站内信（状态 5），不标记外发成功 1，也不进入失败重试队列 2
                message.setNotifyStatus(5);
                messageService.save(message);
            } else {
                boolean delivered = false;
                try {
                    delivered = notifierService.notifyAll(title, content);
                } catch (Exception ignored) {
                    // External push failure does not suppress the in-app alert.
                }
                message.setNotifyStatus(delivered ? 1 : 2);
                message.setNotifyTime(LocalDateTime.now());
                messageService.save(message);
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", message.getId());
        payload.put("type", type);
        payload.put("level", level);
        payload.put("title", title);
        payload.put("content", content);
        payload.put("link", link);
        // 经营数据通知只推送给有经营简报读取权限的在线用户，避免全员广播泄露销售额/退款率/库存风险
        sseService.broadcastMessage("message", payload, this::canReceiveBrief);
    }

    private boolean canReceiveBrief(Long userId) {
        try {
            SysUser user = userService.selectUserById(userId);
            if (user == null) return false;
            if (user.isAdmin()) return true;
            if (!"0".equals(user.getStatus()) || "2".equals(user.getDelFlag())) return false;
            Set<String> permissions = permissionService.getMenuPermission(user);
            return InsightAccess.allows(false, permissions, "brief:read");
        } catch (RuntimeException ex) {
            return false;
        }
    }
}