package com.aierp.erp.controller;

import com.aierp.common.AjaxResult;
import com.aierp.erp.insight.InsightAccess;
import com.aierp.erp.notify.NotifierService;
import com.aierp.model.entity.SysMessage;
import com.aierp.service.ISysMessageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import com.aierp.security.annotation.AuthenticatedOnly;

@Slf4j
@RestController
@RequestMapping("/api/sys/message")
@RequiredArgsConstructor
public class SysMessageController {

    private final ISysMessageService messageService;
    private final NotifierService notifierService;

    @AuthenticatedOnly(reason = "查询当前登录用户本人的未读消息与未读数量，service 按登录 userId 隔离")
    @GetMapping("/unread")
    public AjaxResult getUnread() {
        return AjaxResult.success(visibleMessages(messageService.getUnread()));
    }

    @AuthenticatedOnly(reason = "查询当前登录用户本人的未读消息与未读数量，service 按登录 userId 隔离")
    @GetMapping("/count")
    public AjaxResult countUnread() {
        if (InsightAccess.allowed("brief:read")) {
            return AjaxResult.success(messageService.countUnread());
        }
        return AjaxResult.success(visibleMessages(messageService.getUnread()).size());
    }

    /** 经营分析通知（source=insight）只对拥有经营简报读取权限的用户可见。 */
    private List<SysMessage> visibleMessages(List<SysMessage> messages) {
        if (messages == null || InsightAccess.allowed("brief:read")) return messages;
        return messages.stream().filter(m -> m == null || !"insight".equals(m.getSource())).toList();
    }

    @AuthenticatedOnly(reason = "仅标记当前登录用户本人的消息为已读，服务端按登录 userId 过滤不可操作他人消息")
    @PostMapping("/read/{id}")
    public AjaxResult markRead(@PathVariable Long id) {
        messageService.markRead(id);
        return AjaxResult.success();
    }

    @AuthenticatedOnly(reason = "仅标记当前登录用户本人的消息为已读，服务端按登录 userId 过滤不可操作他人消息")
    @PostMapping("/read-all")
    public AjaxResult markAllRead() {
        messageService.markAllRead();
        return AjaxResult.success();
    }

    @PreAuthorize("@ss.hasPermi('system:message:retry')")
    @PostMapping("/retry-notify")
    public AjaxResult retryNotify() {
        if (!notifierService.hasEnabledChannels()) {
            return AjaxResult.error("未配置启用的外部推送渠道，未执行外部推送（消息保留在站内）");
        }
        List<SysMessage> failed = messageService.getFailedNotify();
        int success = 0;
        int attempted = 0;
        int skipped = 0;
        for (SysMessage msg : failed) {
            if (!messageService.claimFailedNotify(msg.getId())) {
                skipped++;
                continue;
            }
            attempted++;
            boolean allOk = false;
            try {
                allOk = notifierService.notifyAll(msg.getTitle(), msg.getContent());
            } catch (RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(SysMessageController.class)
                        .warn("手动重试外部推送异常 id={}: {}", msg.getId(), e.toString());
            }
            messageService.completeNotifyAttempt(msg.getId(), allOk);
            if (allOk) {
                success++;
            }
        }
        AjaxResult result = AjaxResult.success("重试完成，成功 " + success + "/" + attempted + " 条"
                + (skipped > 0 ? "，跳过已被其他任务认领 " + skipped + " 条" : ""));
        result.put("successCount", success);
        result.put("attemptedCount", attempted);
        result.put("skippedCount", skipped);
        return result;
    }
}
