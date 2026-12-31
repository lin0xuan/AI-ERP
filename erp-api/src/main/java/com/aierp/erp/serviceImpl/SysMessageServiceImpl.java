package com.aierp.erp.serviceImpl;

import com.aierp.erp.insight.InsightAccess;
import com.aierp.mapper.SysMessageMapper;
import com.aierp.model.entity.SysMessage;
import com.aierp.service.ISysMessageService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class SysMessageServiceImpl implements ISysMessageService {

    private final SysMessageMapper mapper;

    @Override
    public void save(SysMessage msg) {
        if (msg.getCreatedTime() == null) {
            msg.setCreatedTime(LocalDateTime.now());
        }
        if (msg.getId() != null) {
            mapper.updateById(msg);
        } else {
            mapper.insert(msg);
        }
    }

    @Override
    public List<SysMessage> getUnread() {
        LambdaQueryWrapper<SysMessage> w = new LambdaQueryWrapper<>();
        w.eq(SysMessage::getIsRead, 0);
        w.orderByDesc(SysMessage::getCreatedTime);
        return mapper.selectList(w);
    }

    @Override
    public long countUnread() {
        LambdaQueryWrapper<SysMessage> w = new LambdaQueryWrapper<>();
        w.eq(SysMessage::getIsRead, 0);
        return mapper.selectCount(w);
    }

    @Override
    public void markRead(Long id) {
        if (id != null) updateUnread(id);
    }

    @Override
    public List<SysMessage> getFailedNotify() {
        LocalDateTime now = LocalDateTime.now();
        QueryWrapper<SysMessage> w = new QueryWrapper<>();
        w.eq("need_notify", 1)
                .lt("notify_retry_count", ISysMessageService.MAX_NOTIFY_RETRY)
                .and(q -> q.eq("notify_status", 2).lt("notify_time", now.minusMinutes(10))
                        .or(r -> r.eq("notify_status", 3).lt("notify_time", now.minusMinutes(15))))
                .orderByAsc("notify_time")
                .last("LIMIT 20");
        return mapper.selectList(w);
    }

    @Override
    public boolean claimFailedNotify(Long id) {
        if (id == null) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        UpdateWrapper<SysMessage> uw = new UpdateWrapper<>();
        uw.eq("id", id)
                .eq("need_notify", 1)
                .lt("notify_retry_count", ISysMessageService.MAX_NOTIFY_RETRY)
                .and(q -> q.eq("notify_status", 2)
                        .or(r -> r.eq("notify_status", 3).lt("notify_time", now.minusMinutes(15))))
                .set("notify_status", 3)
                .set("notify_time", now)
                .setSql("notify_retry_count = COALESCE(notify_retry_count, 0) + 1");
        return mapper.update(null, uw) == 1;
    }

    @Override
    public void completeNotifyAttempt(Long id, boolean success) {
        if (id == null) {
            return;
        }
        SysMessage current = mapper.selectById(id);
        int retryCount = current != null && current.getNotifyRetryCount() != null ? current.getNotifyRetryCount() : 0;
        int nextStatus = success ? 1 : (retryCount >= ISysMessageService.MAX_NOTIFY_RETRY ? 4 : 2);
        UpdateWrapper<SysMessage> uw = new UpdateWrapper<>();
        uw.eq("id", id)
                .eq("notify_status", 3)
                .set("notify_status", nextStatus)
                .set("notify_time", LocalDateTime.now());
        mapper.update(null, uw);
    }

    @Override
    public boolean existsRecentAiFingerprint(String fingerprint, LocalDateTime since) {
        if (fingerprint == null || fingerprint.isBlank() || since == null) {
            return false;
        }
        QueryWrapper<SysMessage> w = new QueryWrapper<>();
        w.eq("type", "ai_analysis")
                .likeRight("title", "[AI:" + fingerprint + "]")
                .ge("created_time", since);
        return mapper.selectCount(w) > 0;
    }

    @Override
    public boolean existsRecent(String type, String title, LocalDateTime since) {
        LambdaQueryWrapper<SysMessage> w = new LambdaQueryWrapper<>();
        w.eq(SysMessage::getType, type);
        w.eq(title != null && !title.isBlank(), SysMessage::getTitle, title);
        w.ge(SysMessage::getCreatedTime, since);
        return mapper.selectCount(w) > 0;
    }

    @Override
    public void markAllRead() {
        updateUnread(null);
    }

    private void updateUnread(Long id) {
        LambdaQueryWrapper<SysMessage> w = new LambdaQueryWrapper<>();
        w.eq(SysMessage::getIsRead, 0);
        if (id != null) w.eq(SysMessage::getId, id);
        if (!InsightAccess.allowed("brief:read")) {
            w.and(q -> q.isNull(SysMessage::getSource).or().ne(SysMessage::getSource, "insight"));
        }
        SysMessage update = new SysMessage();
        update.setIsRead(1);
        update.setReadTime(LocalDateTime.now());
        mapper.update(update, w);
    }
}
