package com.aierp.erp.controller;

import com.aierp.common.AjaxResult;
import com.aierp.erp.insight.InsightAccess;
import com.aierp.erp.notify.NotifierService;
import com.aierp.model.entity.SysMessage;
import com.aierp.service.ISysMessageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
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
        List<SysMessage> failed = messageService.getFailedNotify();
        int success = 0;
        for (SysMessage msg : failed) {
            boolean allOk = notifierService.notifyAll(msg.getTitle(), msg.getContent());
            msg.setNotifyStatus(allOk ? 1 : 2);
            msg.setNotifyTime(LocalDateTime.now());
            messageService.save(msg);
            if (allOk) success++;
        }
        return AjaxResult.success("重试完成，成功 " + success + "/" + failed.size() + " 条");
    }
}
