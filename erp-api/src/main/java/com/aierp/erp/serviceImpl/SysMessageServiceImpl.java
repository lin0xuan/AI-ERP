package com.aierp.erp.serviceImpl;

import com.aierp.erp.insight.InsightAccess;
import com.aierp.mapper.SysMessageMapper;
import com.aierp.model.entity.SysMessage;
import com.aierp.service.ISysMessageService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
        LambdaQueryWrapper<SysMessage> w = new LambdaQueryWrapper<>();
        w.eq(SysMessage::getNeedNotify, 1);
        w.eq(SysMessage::getNotifyStatus, 2);
        w.lt(SysMessage::getNotifyTime, LocalDateTime.now().minusMinutes(10));
        w.orderByAsc(SysMessage::getNotifyTime);
        w.last("LIMIT 20");
        return mapper.selectList(w);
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
