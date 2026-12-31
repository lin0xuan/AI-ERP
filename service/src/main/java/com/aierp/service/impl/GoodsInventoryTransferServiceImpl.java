package com.aierp.service.impl;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.model.entity.GoodsInventoryLock;
import com.aierp.model.entity.GoodsInventoryTransfer;
import com.aierp.model.query.GoodsInventoryTransferQuery;
import com.aierp.mapper.GoodsInventoryTransferMapper;
import com.aierp.service.GoodsInventoryLockService;
import com.aierp.service.GoodsInventoryTransferService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 跨门店调拨申请服务实现类
 * @author qihang
 * @date 2026-04-20
 */
@Service
@RequiredArgsConstructor
public class GoodsInventoryTransferServiceImpl extends ServiceImpl<GoodsInventoryTransferMapper, GoodsInventoryTransfer> implements GoodsInventoryTransferService {

    private final GoodsInventoryLockService goodsInventoryLockService;

    @Override
    public PageResult<GoodsInventoryTransfer> queryPageList(GoodsInventoryTransferQuery query, PageQuery pageQuery) {
        Page<GoodsInventoryTransfer> page = pageQuery.build();
        QueryWrapper<GoodsInventoryTransfer> wrapper = new QueryWrapper<>();
        if (query != null) {
            if (query.getApplyNo() != null) {
                wrapper.like("apply_no", query.getApplyNo());
            }
            if (query.getFromShopId() != null) {
                wrapper.eq("from_shop_id", query.getFromShopId());
            }
            if (query.getToShopId() != null) {
                wrapper.eq("to_shop_id", query.getToShopId());
            }
            if (query.getStatus() != null) {
                wrapper.eq("status", query.getStatus());
            }
            if (query.getCreatedBy() != null) {
                wrapper.like("created_by", query.getCreatedBy());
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
    public boolean applyTransfer(GoodsInventoryTransfer application) {
        if (application == null || application.getBatchId() == null || application.getSkuId() == null
                || application.getApplyQuantity() == null || application.getApplyQuantity() <= 0) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        if (application.getApplyNo() == null || application.getApplyNo().isEmpty()) {
            application.setApplyNo(generateApplyNo());
        }
        application.setStatus(GoodsInventoryTransfer.STATUS_PENDING);
        if (application.getCreatedTime() == null) {
            application.setCreatedTime(now);
        }
        application.setUpdatedTime(now);
        return save(application);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean approveTransfer(Long id, boolean approved, String remark, String operator) {
        if (id == null) {
            return false;
        }
        GoodsInventoryTransfer application = getById(id);
        if (application == null || !Integer.valueOf(GoodsInventoryTransfer.STATUS_PENDING).equals(application.getStatus())) {
            return false;
        }

        LocalDateTime now = LocalDateTime.now();
        int targetStatus = approved ? GoodsInventoryTransfer.STATUS_APPROVED : GoodsInventoryTransfer.STATUS_REJECTED;
        // 先做 status=1 原子 CAS，只有唯一获胜线程继续锁库存，杜绝并发重复审批/重复锁库
        UpdateWrapper<GoodsInventoryTransfer> uw = new UpdateWrapper<>();
        uw.eq("id", id)
          .eq("status", GoodsInventoryTransfer.STATUS_PENDING)
          .set("status", targetStatus)
          .set("approval_remark", remark)
          .set("approved_by", operator)
          .set("approved_time", now)
          .set("updated_time", now);
        if (baseMapper.update(null, uw) != 1) {
            return false;
        }

        if (!approved) {
            return true;
        }

        try {
            String lockNo = goodsInventoryLockService.lockInventory(
                application.getBatchId(),
                application.getApplyQuantity(),
                id,
                1
            );
            if (lockNo == null) {
                compensateApproveToPending(id);
                return false;
            }
        } catch (RuntimeException ex) {
            compensateApproveToPending(id);
            throw ex;
        }
        return true;
    }

    private void compensateApproveToPending(Long id) {
        UpdateWrapper<GoodsInventoryTransfer> back = new UpdateWrapper<>();
        back.eq("id", id)
            .eq("status", GoodsInventoryTransfer.STATUS_APPROVED)
            .set("status", GoodsInventoryTransfer.STATUS_PENDING)
            .set("updated_time", LocalDateTime.now());
        baseMapper.update(null, back);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean confirmOutbound(Long id, String operator) {
        if (id == null) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        UpdateWrapper<GoodsInventoryTransfer> uw = new UpdateWrapper<>();
        uw.eq("id", id)
          .eq("status", GoodsInventoryTransfer.STATUS_APPROVED)
          .set("status", GoodsInventoryTransfer.STATUS_OUTBOUND)
          .set("outbound_time", now)
          .set("updated_time", now);
        if (baseMapper.update(null, uw) != 1) {
            return false;
        }
        // 出库完成释放本调拨单全部有效库存锁（锁定记录状态 1 -> 2 已释放）
        releaseActiveLocksForTransfer(id);
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean confirmInbound(Long id, String operator) {
        if (id == null) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        UpdateWrapper<GoodsInventoryTransfer> uw = new UpdateWrapper<>();
        uw.eq("id", id)
          .eq("status", GoodsInventoryTransfer.STATUS_OUTBOUND)
          .set("status", GoodsInventoryTransfer.STATUS_COMPLETED)
          .set("inbound_time", now)
          .set("updated_time", now);
        return baseMapper.update(null, uw) == 1;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean cancelTransfer(Long id) {
        if (id == null) {
            return false;
        }
        GoodsInventoryTransfer current = getById(id);
        if (current == null || current.getStatus() == null) {
            return false;
        }
        int st = current.getStatus();
        // 仅待审批(1)、已批准待出库(2)允许取消；已驳回(3)、已出库在途(4)、已完成(5)、已取消(6)均拒绝
        if (st != GoodsInventoryTransfer.STATUS_PENDING && st != GoodsInventoryTransfer.STATUS_APPROVED) {
            return false;
        }
        UpdateWrapper<GoodsInventoryTransfer> uw = new UpdateWrapper<>();
        uw.eq("id", id)
          .in("status", GoodsInventoryTransfer.STATUS_PENDING, GoodsInventoryTransfer.STATUS_APPROVED)
          .set("status", GoodsInventoryTransfer.STATUS_CANCELLED)
          .set("updated_time", LocalDateTime.now());
        if (baseMapper.update(null, uw) != 1) {
            return false;
        }
        if (st == GoodsInventoryTransfer.STATUS_APPROVED) {
            releaseActiveLocksForTransfer(id);
        }
        return true;
    }

    private void releaseActiveLocksForTransfer(Long id) {
        QueryWrapper<GoodsInventoryLock> qw = new QueryWrapper<>();
        qw.eq("source_id", id).eq("source_type", 1).eq("status", 1);
        List<GoodsInventoryLock> activeLocks = goodsInventoryLockService.list(qw);
        for (GoodsInventoryLock lock : activeLocks) {
            goodsInventoryLockService.releaseLock(lock.getLockNo());
        }
    }

    private String generateApplyNo() {
        return "TF" + System.currentTimeMillis() + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
    }
}
