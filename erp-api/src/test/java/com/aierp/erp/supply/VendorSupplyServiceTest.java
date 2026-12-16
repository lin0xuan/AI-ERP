package com.aierp.erp.supply;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import com.aierp.mapper.ErpPurchaseOrderItemMapper;
import com.aierp.mapper.ErpPurchaseOrderMapper;
import com.aierp.model.entity.ErpPurchaseOrder;
import com.aierp.model.entity.ErpPurchaseOrderItem;
import com.aierp.service.impl.VendorSupplyServiceImpl;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 供应商供货单确认流程单测：状态可见性、条件更新防并发重复确认
 */
class VendorSupplyServiceTest {

    private ErpPurchaseOrderMapper purchaseOrderMapper;
    private ErpPurchaseOrderItemMapper purchaseOrderItemMapper;
    private VendorSupplyServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ErpPurchaseOrder.class);
        TableInfoHelper.initTableInfo(assistant, ErpPurchaseOrderItem.class);
    }

    @BeforeEach
    void setUp() {
        purchaseOrderMapper = mock(ErpPurchaseOrderMapper.class);
        purchaseOrderItemMapper = mock(ErpPurchaseOrderItemMapper.class);
        service = new VendorSupplyServiceImpl(purchaseOrderMapper, purchaseOrderItemMapper);
    }

    private ErpPurchaseOrder order(Integer status) {
        ErpPurchaseOrder order = new ErpPurchaseOrder();
        order.setId(1L);
        order.setOrderNum("PO001");
        order.setStatus(status);
        return order;
    }

    @Test
    void confirmRejectsMissingId() {
        ResultVo<Void> result = service.confirmSupply(null, "supplier");
        assertTrue(result.getCode() != 0);
        verify(purchaseOrderMapper, never()).update(any(), any());
    }

    @Test
    void confirmRejectsInvisibleStatus() {
        when(purchaseOrderMapper.selectById(1L)).thenReturn(order(0));
        ResultVo<Void> result = service.confirmSupply(1L, "supplier");
        assertTrue(result.getCode() != 0);
        assertTrue(result.getMsg().contains("供货单不存在"));
        verify(purchaseOrderMapper, never()).update(any(), any());
    }

    @Test
    void confirmRejectsNonPendingOrder() {
        when(purchaseOrderMapper.selectById(1L)).thenReturn(order(101));
        ResultVo<Void> result = service.confirmSupply(1L, "supplier");
        assertTrue(result.getCode() != 0);
        assertTrue(result.getMsg().contains("仅待确认"));
        verify(purchaseOrderMapper, never()).update(any(), any());
    }

    @Test
    void confirmReportsConflictWhenConditionalUpdateLosesRace() {
        when(purchaseOrderMapper.selectById(1L)).thenReturn(order(1));
        // 条件更新 status=1 命中 0 行：说明并发请求已先确认
        when(purchaseOrderMapper.update(isNull(), any())).thenReturn(0);
        ResultVo<Void> result = service.confirmSupply(1L, "supplier");
        assertTrue(result.getCode() != 0);
        assertTrue(result.getMsg().contains("状态已变化"));
    }

    @Test
    void confirmSucceedsWithConditionalUpdate() {
        when(purchaseOrderMapper.selectById(1L)).thenReturn(order(1));
        when(purchaseOrderMapper.update(isNull(), any())).thenReturn(1);
        ResultVo<Void> result = service.confirmSupply(1L, "supplier");
        assertEquals(0, result.getCode());
        verify(purchaseOrderMapper).update(isNull(), any());
    }

    @Test
    void querySupplyPageRejectsInvisibleStatusWithoutQueryingDatabase() {
        PageResult<ErpPurchaseOrder> result = service.querySupplyPage(null, 99, null, new PageQuery());
        assertNotNull(result);
        assertEquals(0, result.getTotal());
        verify(purchaseOrderMapper, never()).selectPage(any(), any());
    }

    @Test
    void detailHidesInvisibleOrder() {
        when(purchaseOrderMapper.selectById(1L)).thenReturn(order(0));
        assertNull(service.getSupplyDetail(1L));
        verify(purchaseOrderItemMapper, never()).selectList(any());
    }

    @Test
    void detailReturnsVisibleOrderWithItems() {
        when(purchaseOrderMapper.selectById(1L)).thenReturn(order(1));
        when(purchaseOrderItemMapper.selectList(any())).thenReturn(Collections.emptyList());
        ErpPurchaseOrder detail = service.getSupplyDetail(1L);
        assertNotNull(detail);
        assertEquals(Collections.emptyList(), detail.getItemList());
    }
}