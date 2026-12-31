package com.aierp.service.impl;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.model.entity.GoodsInventoryLock;
import com.aierp.model.query.GoodsInventoryLockQuery;
import com.aierp.mapper.GoodsInventoryLockMapper;
import com.aierp.service.GoodsInventoryLockService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 库存锁定服务实现类
 * @author qihang
 * @date 2026-04-20
 */
@Service
public class GoodsInventoryLockServiceImpl extends ServiceImpl<GoodsInventoryLockMapper, GoodsInventoryLock> implements GoodsInventoryLockService {

    /** 临时锁（sourceType=2）默认有效期：30 分钟，防止过期预占永久占用库存 */
    public static final int DEFAULT_TEMP_LOCK_TTL_MINUTES = 30;

    @Override
    public PageResult<GoodsInventoryLock> queryPageList(GoodsInventoryLockQuery query, PageQuery pageQuery) {
        Page<GoodsInventoryLock> page = pageQuery.build();
        QueryWrapper<GoodsInventoryLock> wrapper = new QueryWrapper<>();
        if (query != null) {
            if (query.getLockNo() != null) {
                wrapper.like("lock_no", query.getLockNo());
            }
            if (query.getSourceType() != null) {
                wrapper.eq("source_type", query.getSourceType());
            }
            if (query.getSourceId() != null) {
                wrapper.eq("source_id", query.getSourceId());
            }
            if (query.getBatchId() != null) {
                wrapper.eq("batch_id", query.getBatchId());
            }
            if (query.getStatus() != null) {
                wrapper.eq("status", query.getStatus());
            }
            if (query.getCreatedTimeStart() != null) {
                wrapper.ge("created_time", query.getCreatedTimeStart());
            }
            if (query.getCreatedTimeEnd() != null) {
                wrapper.le("created_time", query.getCreatedTimeEnd());
            }
        }
        wrapper.orderByDesc("created_time");
        page = baseMapper.selectPage(page, wrapper);
        return PageResult.build(page);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String lockInventory(Long batchId, Integer quantity, Long sourceId, Integer sourceType) {
        if (batchId == null || quantity == null || quantity <= 0 || sourceId == null || sourceType == null) {
            throw new IllegalArgumentException("锁库参数非法：批次ID、来源ID、来源类型不能为空，锁定数量必须大于0");
        }
        String lockNo = "LOCK" + System.currentTimeMillis() + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        LocalDateTime now = LocalDateTime.now();

        GoodsInventoryLock lock = new GoodsInventoryLock();
        lock.setLockNo(lockNo);
        lock.setSourceType(sourceType);
        lock.setSourceId(sourceId);
        lock.setBatchId(batchId);
        lock.setLockQuantity(quantity);
        lock.setStatus(1);
        lock.setCreatedTime(now);
        lock.setUpdatedTime(now);
        if (sourceType == 2) {
            // 临时锁默认 30 分钟过期；调拨正式锁（sourceType=1）绑定调拨单审批生命周期，不设短期过期
            lock.setExpireTime(now.plusMinutes(DEFAULT_TEMP_LOCK_TTL_MINUTES));
        }

        save(lock);
        return lockNo;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean releaseLock(String lockNo) {
        if (lockNo == null || lockNo.isBlank()) {
            return false;
        }
        // 原子条件更新：仅锁定中（status=1）的记录可置为已释放（status=2），重复释放返回 false
        UpdateWrapper<GoodsInventoryLock> uw = new UpdateWrapper<>();
        uw.eq("lock_no", lockNo)
          .eq("status", 1)
          .set("status", 2)
          .set("updated_time", LocalDateTime.now());
        return baseMapper.update(null, uw) == 1;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void autoReleaseExpiredLocks() {
        // 实际执行条件 UPDATE：已过期的锁定中记录置为 3（已取消/过期释放）
        UpdateWrapper<GoodsInventoryLock> uw = new UpdateWrapper<>();
        uw.eq("status", 1)
          .isNotNull("expire_time")
          .lt("expire_time", LocalDateTime.now())
          .set("status", 3)
          .set("updated_time", LocalDateTime.now());
        baseMapper.update(null, uw);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean addLock(GoodsInventoryLock lock) {
        if (lock == null || lock.getBatchId() == null || lock.getLockQuantity() == null || lock.getLockQuantity() <= 0) {
            throw new IllegalArgumentException("锁库记录非法：批次ID不能为空且锁定数量必须大于0");
        }
        LocalDateTime now = LocalDateTime.now();
        if (lock.getLockNo() == null || lock.getLockNo().isEmpty()) {
            lock.setLockNo("LOCK" + System.currentTimeMillis() + UUID.randomUUID().toString().substring(0, 4).toUpperCase());
        }
        lock.setStatus(1);
        if (lock.getCreatedTime() == null) {
            lock.setCreatedTime(now);
        }
        lock.setUpdatedTime(now);
        if (Integer.valueOf(2).equals(lock.getSourceType()) && lock.getExpireTime() == null) {
            lock.setExpireTime(now.plusMinutes(DEFAULT_TEMP_LOCK_TTL_MINUTES));
        }
        return save(lock);
    }
}
