package com.aierp.erp.ewaybill;

import com.aierp.mapper.OOrderMapper;
import com.aierp.mapper.OOrderShipWaybillMapper;
import com.aierp.model.entity.OOrder;
import com.aierp.model.entity.OOrderShipWaybill;
import com.aierp.service.impl.PlatformEwaybillLocalServiceImpl;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 取号结果本地落库事务服务单测：
 * - 订单条件更新与面单记录写入在同一 @Transactional 方法中
 * - 锁归属不匹配/状态变化时返回 false 且不写面单表
 * - 面单记录保存异常直接抛出，交由事务回滚并触发控制器侧的平台单号补偿
 */
class PlatformEwaybillLocalServiceTest {

    private OOrderMapper orderMapper;
    private OOrderShipWaybillMapper shipWaybillMapper;
    private PlatformEwaybillLocalServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, OOrder.class);
        TableInfoHelper.initTableInfo(assistant, OOrderShipWaybill.class);
    }

    @BeforeEach
    void setUp() {
        orderMapper = mock(OOrderMapper.class);
        shipWaybillMapper = mock(OOrderShipWaybillMapper.class);
        service = new PlatformEwaybillLocalServiceImpl(orderMapper, shipWaybillMapper);
    }

    private OOrder order() {
        OOrder order = new OOrder();
        order.setId("101");
        order.setOrderNum("SO101");
        order.setShopId(10L);
        order.setMerchantId(1L);
        order.setShopType(2);
        return order;
    }

    private boolean commit(OOrder order, LocalDateTime now) {
        return service.commitWaybillCode(order, "YT999", "SO101", "圆通速递", "[]", "YTO", null,
                "LOCK-abc", "tester", now);
    }

    @Test
    void commitReturnsFalseWithoutWritingRecordWhenOrderStateOrLockChanged() {
        when(orderMapper.update(isNull(), any())).thenReturn(0);

        assertFalse(commit(order(), LocalDateTime.now()));

        verify(shipWaybillMapper, never()).selectList(any());
        verify(shipWaybillMapper, never()).insert(any(OOrderShipWaybill.class));
        verify(shipWaybillMapper, never()).updateById(any(OOrderShipWaybill.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void commitUsesLockTokenAndStatusConditionsThenInsertsRecord() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 17, 10, 0, 0);
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(shipWaybillMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(shipWaybillMapper.insert(any(OOrderShipWaybill.class))).thenReturn(1);

        assertTrue(commit(order(), now));

        ArgumentCaptor<LambdaUpdateWrapper<OOrder>> wrapperCaptor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(orderMapper, times(1)).update(isNull(), wrapperCaptor.capture());
        LambdaUpdateWrapper<OOrder> wrapper = wrapperCaptor.getValue();
        // MyBatis-Plus 的 SQL 片段是懒渲染的，先触发生成才会有完整参数与条件
        String sqlSet = wrapper.getSqlSet();
        String where = wrapper.getSqlSegment();
        assertTrue(sqlSet.contains("waybill_lock_token"), sqlSet);
        assertTrue(sqlSet.contains("waybill_lock_time"), sqlSet);
        assertTrue(where.contains("waybill_lock_token"), where);
        assertTrue(where.contains("waybill_status"), where);
        // 条件与赋值都绑定锁标识和“取号中”状态（更新后锁字段清空）
        assertTrue(wrapper.getParamNameValuePairs().containsValue("LOCK-abc"), where);
        assertTrue(wrapper.getParamNameValuePairs().containsValue(9), where);

        ArgumentCaptor<OOrderShipWaybill> recordCaptor = ArgumentCaptor.forClass(OOrderShipWaybill.class);
        verify(shipWaybillMapper, times(1)).insert(recordCaptor.capture());
        OOrderShipWaybill record = recordCaptor.getValue();
        assertEquals("101", record.getOrderId());
        assertEquals(0L, record.getShipOrderId());
        assertEquals(10L, record.getShopId());
        assertEquals(1L, record.getMerchantId());
        assertEquals("YT999", record.getWaybillCode());
        assertEquals("YTO", record.getLogisticsCode());
        assertEquals("SO101", record.getWaybillOrderId());
        assertEquals("[]", record.getGoodsDetail());
        assertEquals(1, record.getStatus());
        assertEquals("tester", record.getCreateBy());
        assertEquals(now, record.getCreateTime());
    }

    @Test
    void commitUpdatesExistingRecordAndClearsOldPrintData() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 17, 10, 0, 0);
        OOrderShipWaybill existing = new OOrderShipWaybill();
        existing.setId(9L);
        existing.setOrderId("101");
        existing.setStatus(2);
        existing.setPrintData("{\"encrypted\":\"old\"}");
        existing.setSign("old-sign");
        existing.setParams("old-params");
        existing.setWaybillCode("OLD");
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(shipWaybillMapper.selectList(any())).thenReturn(List.of(existing));
        when(shipWaybillMapper.updateById(any(OOrderShipWaybill.class))).thenReturn(1);

        assertTrue(commit(order(), now));

        verify(shipWaybillMapper, never()).insert(any(OOrderShipWaybill.class));
        verify(shipWaybillMapper, times(1)).updateById(existing);
        assertEquals(0L, existing.getShipOrderId());
        assertEquals("YT999", existing.getWaybillCode());
        assertEquals("YTO", existing.getLogisticsCode());
        assertEquals("SO101", existing.getWaybillOrderId());
        assertNull(existing.getPrintData());
        assertNull(existing.getSign());
        assertNull(existing.getParams());
        assertEquals(1, existing.getStatus());
        assertEquals("tester", existing.getUpdateBy());
        assertEquals(now, existing.getUpdateTime());
    }

    @Test
    void commitPropagatesRecordWriteFailureSoTransactionRollsBack() {
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(shipWaybillMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(shipWaybillMapper.insert(any(OOrderShipWaybill.class))).thenThrow(new RuntimeException("duplicate key"));

        RuntimeException ex = assertThrows(RuntimeException.class, () -> commit(order(), LocalDateTime.now()));

        assertEquals("duplicate key", ex.getMessage());
    }

    @Test
    void commitMethodIsTransactionalForAllExceptions() throws Exception {
        Method method = PlatformEwaybillLocalServiceImpl.class.getMethod("commitWaybillCode",
                OOrder.class, String.class, String.class, String.class, String.class, String.class,
                String.class, String.class, String.class, LocalDateTime.class);
        Transactional transactional = method.getAnnotation(Transactional.class);
        assertNotNull(transactional);
        assertArrayEquals(new Class<?>[]{Exception.class}, transactional.rollbackFor());
    }
}