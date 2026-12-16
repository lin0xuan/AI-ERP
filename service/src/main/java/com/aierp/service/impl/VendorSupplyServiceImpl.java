package com.aierp.service.impl;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import com.aierp.mapper.ErpPurchaseOrderItemMapper;
import com.aierp.mapper.ErpPurchaseOrderMapper;
import com.aierp.model.entity.ErpPurchaseOrder;
import com.aierp.model.entity.ErpPurchaseOrderItem;
import com.aierp.service.VendorSupplyService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@AllArgsConstructor
@Service
public class VendorSupplyServiceImpl implements VendorSupplyService {

    /**
     * 供应商可见的供货单状态：1待确认 101已确认 102已发货 2已收货 3已入库
     */
    private static final List<Integer> VISIBLE_STATUS = List.of(1, 101, 102, 2, 3);

    private final ErpPurchaseOrderMapper purchaseOrderMapper;
    private final ErpPurchaseOrderItemMapper purchaseOrderItemMapper;

    @Override
    public PageResult<ErpPurchaseOrder> querySupplyPage(String orderNum, Integer status, Long supplierId, PageQuery pageQuery) {
        if (status != null && !VISIBLE_STATUS.contains(status)) {
            return PageResult.build(Collections.emptyList());
        }
        LambdaQueryWrapper<ErpPurchaseOrder> wrapper = new LambdaQueryWrapper<ErpPurchaseOrder>()
                .in(ErpPurchaseOrder::getStatus, status != null ? List.of(status) : VISIBLE_STATUS)
                .like(StringUtils.hasText(orderNum), ErpPurchaseOrder::getOrderNum, orderNum)
                .eq(supplierId != null, ErpPurchaseOrder::getSupplierId, supplierId)
                .orderByDesc(ErpPurchaseOrder::getCreateTime)
                .orderByDesc(ErpPurchaseOrder::getId);
        Page<ErpPurchaseOrder> page = purchaseOrderMapper.selectPage(pageQuery.build(), wrapper);
        fillItemLists(page.getRecords());
        return PageResult.build(page);
    }

    @Override
    public ErpPurchaseOrder getSupplyDetail(Long id) {
        if (id == null) {
            return null;
        }
        ErpPurchaseOrder order = purchaseOrderMapper.selectById(id);
        if (order == null || !VISIBLE_STATUS.contains(order.getStatus())) {
            return null;
        }
        order.setItemList(purchaseOrderItemMapper.selectList(
                new LambdaQueryWrapper<ErpPurchaseOrderItem>().eq(ErpPurchaseOrderItem::getOrderId, id)));
        return order;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo<Void> confirmSupply(Long id, String username) {
        if (id == null) {
            return ResultVo.error("缺少供货单ID");
        }
        ErpPurchaseOrder order = purchaseOrderMapper.selectById(id);
        if (order == null || !VISIBLE_STATUS.contains(order.getStatus())) {
            return ResultVo.error("供货单不存在");
        }
        if (order.getStatus() == null || order.getStatus() != 1) {
            return ResultVo.error("当前状态不可确认，仅待确认的供货单可以确认");
        }
        LocalDateTime now = LocalDateTime.now();
        // 条件更新防止并发重复确认
        int rows = purchaseOrderMapper.update(null, new LambdaUpdateWrapper<ErpPurchaseOrder>()
                .eq(ErpPurchaseOrder::getId, id)
                .eq(ErpPurchaseOrder::getStatus, 1)
                .set(ErpPurchaseOrder::getStatus, 101)
                .set(ErpPurchaseOrder::getSupplierConfirmTime, now)
                .set(ErpPurchaseOrder::getUpdateBy, username)
                .set(ErpPurchaseOrder::getUpdateTime, now));
        if (rows == 0) {
            return ResultVo.error("供货单状态已变化，请刷新后重试");
        }
        return ResultVo.success();
    }

    private void fillItemLists(List<ErpPurchaseOrder> orders) {
        if (CollectionUtils.isEmpty(orders)) {
            return;
        }
        List<Long> orderIds = orders.stream().map(ErpPurchaseOrder::getId).collect(Collectors.toList());
        List<ErpPurchaseOrderItem> items = purchaseOrderItemMapper.selectList(
                new LambdaQueryWrapper<ErpPurchaseOrderItem>().in(ErpPurchaseOrderItem::getOrderId, orderIds));
        Map<Long, List<ErpPurchaseOrderItem>> grouped = items.stream()
                .collect(Collectors.groupingBy(ErpPurchaseOrderItem::getOrderId));
        for (ErpPurchaseOrder order : orders) {
            order.setItemList(grouped.getOrDefault(order.getId(), Collections.emptyList()));
        }
    }
}