package com.aierp.erp.ewaybill;

import com.aierp.common.AjaxResult;
import com.aierp.common.ResultVo;
import com.aierp.common.api.ShopApiParams;
import com.aierp.enums.EnumShopType;
import com.aierp.erp.controller.oms.dou.DouApiCommon;
import com.aierp.erp.controller.oms.ewaybill.PlatformEwaybillController;
import com.aierp.mapper.OOrderItemMapper;
import com.aierp.mapper.OOrderMapper;
import com.aierp.mapper.OOrderShipWaybillMapper;
import com.aierp.model.entity.OOrder;
import com.aierp.model.entity.OOrderItem;
import com.aierp.model.entity.OOrderShipWaybill;
import com.aierp.model.entity.ShopWaybillAccount;
import com.aierp.model.request.EwaybillActionRequest;
import com.aierp.open.common.ApiResultVo;
import com.aierp.open.dou.DouOrderApiHelper;
import com.aierp.open.dou.DouWaybillApiHelper;
import com.aierp.open.dou.model.WaybillCode;
import com.aierp.open.dou.request.WaybillCodeRequest;
import com.aierp.security.LoginUser;
import com.aierp.security.common.SecurityUtils;
import com.aierp.service.PlatformEwaybillLocalService;
import com.aierp.service.ShopWaybillAccountService;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 平台电子面单接口单测：
 * - 回收单号必须先调用平台取消接口，平台失败/已发货时不清理本地
 * - 取号通过原子条件更新占用“取号中”状态，并发失败直接拒绝，失败释放锁，状态被改写时回退平台单号
 */
class PlatformEwaybillControllerTest {

    private OOrderMapper orderMapper;
    private OOrderItemMapper orderItemMapper;
    private OOrderShipWaybillMapper shipWaybillMapper;
    private ShopWaybillAccountService accountService;
    private DouApiCommon douApiCommon;
    private PlatformEwaybillLocalService ewaybillLocalService;
    private PlatformEwaybillController controller;
    private MockedStatic<SecurityUtils> securityMock;

    @BeforeAll
    static void initTableInfo() {
        // 无 Spring 容器时 LambdaUpdateWrapper 需要手动初始化实体元数据
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, OOrder.class);
        TableInfoHelper.initTableInfo(assistant, OOrderItem.class);
        TableInfoHelper.initTableInfo(assistant, OOrderShipWaybill.class);
        TableInfoHelper.initTableInfo(assistant, ShopWaybillAccount.class);
    }

    @BeforeEach
    void setUp() {
        orderMapper = mock(OOrderMapper.class);
        orderItemMapper = mock(OOrderItemMapper.class);
        shipWaybillMapper = mock(OOrderShipWaybillMapper.class);
        accountService = mock(ShopWaybillAccountService.class);
        douApiCommon = mock(DouApiCommon.class);
        ewaybillLocalService = mock(PlatformEwaybillLocalService.class);
        controller = new PlatformEwaybillController(orderMapper, orderItemMapper, shipWaybillMapper,
                accountService, douApiCommon, ewaybillLocalService);

        LoginUser loginUser = mock(LoginUser.class);
        when(loginUser.getUsername()).thenReturn("tester");
        securityMock = mockStatic(SecurityUtils.class);
        securityMock.when(SecurityUtils::getLoginUser).thenReturn(loginUser);
    }

    @AfterEach
    void tearDown() {
        securityMock.close();
    }

    private OOrder order() {
        OOrder order = new OOrder();
        order.setId("101");
        order.setOrderNum("SO101");
        order.setShopId(10L);
        order.setMerchantId(1L);
        order.setShopType(EnumShopType.DOU.getIndex());
        order.setShipStatus(0);
        order.setWaybillStatus(0);
        order.setReceiverName("李四");
        order.setReceiverMobile("13900000000");
        order.setProvince("广东省");
        order.setCity("深圳市");
        order.setTown("南山区");
        order.setAddress("科技园1号");
        return order;
    }

    private ShopWaybillAccount account() {
        ShopWaybillAccount account = new ShopWaybillAccount();
        account.setId(5L);
        account.setShopId(10L);
        account.setName("圆通面单账户");
        account.setCode("YTO");
        account.setRefLogisticsCode("YTO");
        account.setRefLogisticsName("圆通速递");
        account.setDeliverName("张三");
        account.setDeliverMobile("13800000000");
        account.setProvinceName("广东省");
        account.setCityName("深圳市");
        account.setCountrysideName("龙华区");
        account.setDetail("测试仓");
        return account;
    }

    private ShopApiParams apiParams() {
        ShopApiParams api = new ShopApiParams();
        api.setAppKey("ak");
        api.setAppSecret("sk");
        api.setAccessToken("tk");
        return api;
    }

    private EwaybillActionRequest actionRequest(String orderId) {
        EwaybillActionRequest request = new EwaybillActionRequest();
        request.setId(orderId);
        request.setIds(List.of(orderId));
        request.setAccountId(5L);
        return request;
    }

    private OOrderShipWaybill waybillRecord() {
        OOrderShipWaybill record = new OOrderShipWaybill();
        record.setId(9L);
        record.setOrderId("101");
        record.setWaybillCode("YT123");
        record.setLogisticsCode("YTO");
        return record;
    }

    // ---------- 回收单号 ----------

    @Test
    void cancelCallsPlatformFirstAndClearsLocalOnlyAfterSuccess() {
        OOrder order = order();
        order.setWaybillCode("YT123");
        order.setWaybillStatus(1);
        when(orderMapper.selectById("101")).thenReturn(order);
        when(douApiCommon.checkBefore(10L)).thenReturn(ResultVo.success(apiParams()));
        when(shipWaybillMapper.selectList(any())).thenReturn(List.of(waybillRecord()));
        when(orderMapper.update(isNull(), any())).thenReturn(1);

        try (MockedStatic<DouWaybillApiHelper> helper = mockStatic(DouWaybillApiHelper.class)) {
            helper.when(() -> DouWaybillApiHelper.cancelWaybillCode("ak", "sk", "tk", "YTO", "YT123"))
                    .thenReturn(ApiResultVo.success("取消成功"));

            AjaxResult result = controller.cancelWaybillCode("dou", actionRequest("101"));

            assertEquals(200, result.get("code"));
            helper.verify(() -> DouWaybillApiHelper.cancelWaybillCode("ak", "sk", "tk", "YTO", "YT123"), times(1));
        }
        verify(orderMapper, times(1)).update(isNull(), any());
        verify(shipWaybillMapper, times(1)).delete(any());
    }

    @Test
    void cancelKeepsLocalDataWhenPlatformRejects() {
        OOrder order = order();
        order.setWaybillCode("YT123");
        order.setWaybillStatus(1);
        when(orderMapper.selectById("101")).thenReturn(order);
        when(douApiCommon.checkBefore(10L)).thenReturn(ResultVo.success(apiParams()));
        when(shipWaybillMapper.selectList(any())).thenReturn(List.of(waybillRecord()));

        try (MockedStatic<DouWaybillApiHelper> helper = mockStatic(DouWaybillApiHelper.class)) {
            helper.when(() -> DouWaybillApiHelper.cancelWaybillCode("ak", "sk", "tk", "YTO", "YT123"))
                    .thenReturn(ApiResultVo.error(1, "订单已揽收，无法取消"));

            AjaxResult result = controller.cancelWaybillCode("dou", actionRequest("101"));

            assertNotEquals(200, result.get("code"));
            assertTrue(String.valueOf(result.get("msg")).contains("已揽收"));
        }
        verify(orderMapper, never()).update(any(), any());
        verify(shipWaybillMapper, never()).delete(any());
    }

    @Test
    void cancelRejectsShippedOrderWithoutCallingPlatform() {
        OOrder order = order();
        order.setWaybillCode("YT123");
        order.setWaybillStatus(1);
        order.setShipStatus(1);
        when(orderMapper.selectById("101")).thenReturn(order);

        try (MockedStatic<DouWaybillApiHelper> helper = mockStatic(DouWaybillApiHelper.class)) {
            AjaxResult result = controller.cancelWaybillCode("dou", actionRequest("101"));
            assertNotEquals(200, result.get("code"));
            helper.verifyNoInteractions();
        }
        verify(douApiCommon, never()).checkBefore(any());
        verify(orderMapper, never()).update(any(), any());
    }

    @Test
    void cancelRejectsWhenLogisticsCodeMissing() {
        OOrder order = order();
        order.setWaybillCode("YT123");
        order.setWaybillStatus(1);
        when(orderMapper.selectById("101")).thenReturn(order);
        when(shipWaybillMapper.selectList(any())).thenReturn(Collections.emptyList());

        try (MockedStatic<DouWaybillApiHelper> helper = mockStatic(DouWaybillApiHelper.class)) {
            AjaxResult result = controller.cancelWaybillCode("dou", actionRequest("101"));
            assertNotEquals(200, result.get("code"));
            helper.verifyNoInteractions();
        }
        verify(orderMapper, never()).update(any(), any());
    }

    // ---------- 并发取号 ----------

    private void stubCommitReturn(boolean result) {
        when(ewaybillLocalService.commitWaybillCode(any(), anyString(), anyString(), anyString(), anyString(),
                anyString(), isNull(), anyString(), anyString(), any(LocalDateTime.class))).thenReturn(result);
    }

    private void verifyCommitNeverCalled() {
        verify(ewaybillLocalService, never()).commitWaybillCode(any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any());
    }

    @Test
    void getCodeRejectsWhenAtomicClaimLosesRace() {
        when(accountService.getById(5L)).thenReturn(account());
        when(orderMapper.selectById("101")).thenReturn(order());
        when(douApiCommon.checkBefore(10L)).thenReturn(ResultVo.success(apiParams()));
        when(orderMapper.update(isNull(), any())).thenReturn(0);

        try (MockedStatic<DouWaybillApiHelper> helper = mockStatic(DouWaybillApiHelper.class)) {
            AjaxResult result = controller.getWaybillCode("dou", actionRequest("101"));

            assertNotEquals(200, result.get("code"));
            assertTrue(String.valueOf(result.get("msg")).contains("正在取号"));
            helper.verifyNoInteractions();
        }
        verifyCommitNeverCalled();
        verify(shipWaybillMapper, never()).insert(any(OOrderShipWaybill.class));
    }

    @Test
    void getCodeClaimsThenCommitsThroughTransactionalService() {
        OOrder order = order();
        when(accountService.getById(5L)).thenReturn(account());
        when(orderMapper.selectById("101")).thenReturn(order);
        when(douApiCommon.checkBefore(10L)).thenReturn(ResultVo.success(apiParams()));
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        OOrderItem item = new OOrderItem();
        item.setGoodsTitle("测试商品");
        item.setGoodsSpec("红色");
        item.setQuantity(2);
        item.setSkuNum("SKU-1");
        when(orderItemMapper.selectList(any())).thenReturn(List.of(item));
        stubCommitReturn(true);

        ArgumentCaptor<WaybillCodeRequest> requestCaptor = ArgumentCaptor.forClass(WaybillCodeRequest.class);
        try (MockedStatic<DouWaybillApiHelper> helper = mockStatic(DouWaybillApiHelper.class)) {
            WaybillCode code = new WaybillCode();
            code.setTrackNo("YT999");
            code.setCompany("圆通速递");
            helper.when(() -> DouWaybillApiHelper.getWaybillCode(eq("ak"), eq("sk"), eq("tk"), any(WaybillCodeRequest.class)))
                    .thenReturn(ApiResultVo.success(List.of(code)));

            AjaxResult result = controller.getWaybillCode("dou", actionRequest("101"));

            assertEquals(200, result.get("code"), String.valueOf(result.get("msg")));
            helper.verify(() -> DouWaybillApiHelper.getWaybillCode(eq("ak"), eq("sk"), eq("tk"), requestCaptor.capture()),
                    times(1));
        }
        // 商品明细只查询一次，同一批数据同时用于取号请求和面单打印明细
        verify(orderItemMapper, times(1)).selectList(any());
        WaybillCodeRequest sentRequest = requestCaptor.getValue();
        assertEquals(1, sentRequest.getOrder_infos().size());
        assertEquals("测试商品", sentRequest.getOrder_infos().get(0).getItems().get(0).getItem_name());
        assertEquals(2, sentRequest.getOrder_infos().get(0).getItems().get(0).getItem_count());
        // 只有一次占用更新；订单回写与面单记录保存由事务服务完成
        verify(orderMapper, times(1)).update(isNull(), any());
        ArgumentCaptor<String> lockCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> goodsDetailCaptor = ArgumentCaptor.forClass(String.class);
        verify(ewaybillLocalService, times(1)).commitWaybillCode(eq(order), eq("YT999"), eq("SO101"), eq("圆通速递"),
                goodsDetailCaptor.capture(), eq("YTO"), isNull(), lockCaptor.capture(), eq("tester"), any(LocalDateTime.class));
        assertTrue(goodsDetailCaptor.getValue().contains("测试商品"), goodsDetailCaptor.getValue());
        assertTrue(goodsDetailCaptor.getValue().contains("SKU-1"), goodsDetailCaptor.getValue());
        String claimToken = capturedLockTokens(1).iterator().next();
        assertEquals(claimToken, lockCaptor.getValue(), "提交事务应携带占用时的同一个锁标识");
        // 落库类调用（selectList/insert）已迁移到事务服务内部，控制器不再直接写面单表
        verify(shipWaybillMapper, never()).insert(any(OOrderShipWaybill.class));
        verify(shipWaybillMapper, never()).selectList(any());
    }

    @Test
    void getCodeSkipsClaimAndPlatformWhenGoodsDetailQueryFails() {
        when(accountService.getById(5L)).thenReturn(account());
        when(orderMapper.selectById("101")).thenReturn(order());
        when(douApiCommon.checkBefore(10L)).thenReturn(ResultVo.success(apiParams()));
        when(orderItemMapper.selectList(any())).thenThrow(new RuntimeException("数据库连接异常"));

        try (MockedStatic<DouWaybillApiHelper> helper = mockStatic(DouWaybillApiHelper.class)) {
            AjaxResult result = controller.getWaybillCode("dou", actionRequest("101"));

            assertNotEquals(200, result.get("code"));
            String message = String.valueOf(result.get("msg"));
            assertTrue(message.contains("商品明细读取失败"), message);
            assertTrue(message.contains("未向平台取号"), message);
            assertTrue(message.contains("请稍后重试"), message);
            // 数据库等内部异常细节不能透传给前端
            assertTrue(!message.contains("数据库连接异常"), message);
            // 查询失败发生在占锁与调用平台之前：不占用锁、不请求平台面单额度
            helper.verifyNoInteractions();
        }
        verify(orderMapper, never()).update(any(), any());
        verifyCommitNeverCalled();
        verify(shipWaybillMapper, never()).insert(any(OOrderShipWaybill.class));
    }

    @Test
    void getCodeReleasesLockWhenPlatformFails() {
        when(accountService.getById(5L)).thenReturn(account());
        when(orderMapper.selectById("101")).thenReturn(order());
        when(douApiCommon.checkBefore(10L)).thenReturn(ResultVo.success(apiParams()));
        when(orderMapper.update(isNull(), any())).thenReturn(1, 1);

        try (MockedStatic<DouWaybillApiHelper> helper = mockStatic(DouWaybillApiHelper.class)) {
            helper.when(() -> DouWaybillApiHelper.getWaybillCode(anyString(), anyString(), anyString(), any(WaybillCodeRequest.class)))
                    .thenReturn(ApiResultVo.error(1, "余额不足"));

            AjaxResult result = controller.getWaybillCode("dou", actionRequest("101"));

            assertNotEquals(200, result.get("code"));
            assertTrue(String.valueOf(result.get("msg")).contains("余额不足"));
        }
        // 一次占用 + 一次释放
        verify(orderMapper, times(2)).update(isNull(), any());
        verifyCommitNeverCalled();
        verify(shipWaybillMapper, never()).insert(any(OOrderShipWaybill.class));
        assertEquals(1, capturedLockTokens(2).size(), "占用与释放应使用同一个唯一锁标识");
    }

    @SuppressWarnings("unchecked")
    private Set<String> capturedLockTokens(int expectedUpdates) {
        ArgumentCaptor<LambdaUpdateWrapper<OOrder>> wrapperCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(orderMapper, times(expectedUpdates)).update(isNull(), wrapperCaptor.capture());
        return wrapperCaptor.getAllValues().stream()
                .flatMap(wrapper -> wrapper.getParamNameValuePairs().values().stream())
                .filter(value -> value instanceof String && ((String) value).startsWith("LOCK-"))
                .map(String.class::cast)
                .collect(Collectors.toSet());
    }

    @Test
    void getCodeCompensatesPlatformWaybillWhenStateChangedAfterSuccess() {
        when(accountService.getById(5L)).thenReturn(account());
        when(orderMapper.selectById("101")).thenReturn(order());
        when(douApiCommon.checkBefore(10L)).thenReturn(ResultVo.success(apiParams()));
        // 占用成功，但事务提交时状态已被其他流程改写（条件更新 0 行）
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        stubCommitReturn(false);

        try (MockedStatic<DouWaybillApiHelper> helper = mockStatic(DouWaybillApiHelper.class)) {
            WaybillCode code = new WaybillCode();
            code.setTrackNo("YT999");
            code.setCompany("圆通速递");
            helper.when(() -> DouWaybillApiHelper.getWaybillCode(eq("ak"), eq("sk"), eq("tk"), any(WaybillCodeRequest.class)))
                    .thenReturn(ApiResultVo.success(List.of(code)));
            helper.when(() -> DouWaybillApiHelper.cancelWaybillCode("ak", "sk", "tk", "YTO", "YT999"))
                    .thenReturn(ApiResultVo.success("取消成功"));

            AjaxResult result = controller.getWaybillCode("dou", actionRequest("101"));

            assertNotEquals(200, result.get("code"));
            assertTrue(String.valueOf(result.get("msg")).contains("已回退"));
            helper.verify(() -> DouWaybillApiHelper.cancelWaybillCode("ak", "sk", "tk", "YTO", "YT999"), times(1));
        }
        verify(shipWaybillMapper, never()).insert(any(OOrderShipWaybill.class));
    }

    @Test
    void getCodeCompensationFailureAsksForManualCancel() {
        when(accountService.getById(5L)).thenReturn(account());
        when(orderMapper.selectById("101")).thenReturn(order());
        when(douApiCommon.checkBefore(10L)).thenReturn(ResultVo.success(apiParams()));
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        stubCommitReturn(false);

        try (MockedStatic<DouWaybillApiHelper> helper = mockStatic(DouWaybillApiHelper.class)) {
            WaybillCode code = new WaybillCode();
            code.setTrackNo("YT999");
            code.setCompany("圆通速递");
            helper.when(() -> DouWaybillApiHelper.getWaybillCode(eq("ak"), eq("sk"), eq("tk"), any(WaybillCodeRequest.class)))
                    .thenReturn(ApiResultVo.success(List.of(code)));
            helper.when(() -> DouWaybillApiHelper.cancelWaybillCode("ak", "sk", "tk", "YTO", "YT999"))
                    .thenReturn(ApiResultVo.error(1, "平台繁忙"));

            AjaxResult result = controller.getWaybillCode("dou", actionRequest("101"));

            assertNotEquals(200, result.get("code"));
            String message = String.valueOf(result.get("msg"));
            assertTrue(message.contains("回退失败"));
            assertTrue(message.contains("YT999"));
            assertTrue(message.contains("手工取消"));
        }
        verify(shipWaybillMapper, never()).insert(any(OOrderShipWaybill.class));
    }

    @Test
    void getCodeCommitExceptionReleasesLockAndCompensatesPlatform() {
        when(accountService.getById(5L)).thenReturn(account());
        when(orderMapper.selectById("101")).thenReturn(order());
        when(douApiCommon.checkBefore(10L)).thenReturn(ResultVo.success(apiParams()));
        // 占用成功；事务服务抛异常 → 释放锁再回退平台单号
        when(orderMapper.update(isNull(), any())).thenReturn(1, 1);
        when(orderItemMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(ewaybillLocalService.commitWaybillCode(any(), anyString(), anyString(), anyString(), anyString(),
                anyString(), isNull(), anyString(), anyString(), any(LocalDateTime.class)))
                .thenThrow(new RuntimeException("面单记录写入失败"));

        try (MockedStatic<DouWaybillApiHelper> helper = mockStatic(DouWaybillApiHelper.class)) {
            WaybillCode code = new WaybillCode();
            code.setTrackNo("YT999");
            code.setCompany("圆通速递");
            helper.when(() -> DouWaybillApiHelper.getWaybillCode(eq("ak"), eq("sk"), eq("tk"), any(WaybillCodeRequest.class)))
                    .thenReturn(ApiResultVo.success(List.of(code)));
            helper.when(() -> DouWaybillApiHelper.cancelWaybillCode("ak", "sk", "tk", "YTO", "YT999"))
                    .thenReturn(ApiResultVo.success("取消成功"));

            AjaxResult result = controller.getWaybillCode("dou", actionRequest("101"));

            assertNotEquals(200, result.get("code"));
            String message = String.valueOf(result.get("msg"));
            assertTrue(message.contains("保存失败"), message);
            assertTrue(message.contains("已回退"), message);
            helper.verify(() -> DouWaybillApiHelper.cancelWaybillCode("ak", "sk", "tk", "YTO", "YT999"), times(1));
        }
        // 一次占用 + 一次释放
        verify(orderMapper, times(2)).update(isNull(), any());
        assertEquals(1, capturedLockTokens(2).size(), "落库异常释放锁应使用占用时的同一个唯一锁标识");
        verify(shipWaybillMapper, never()).insert(any(OOrderShipWaybill.class));
    }

    @Test
    void getCodeCommitExceptionReportsCompensationFailure() {
        when(accountService.getById(5L)).thenReturn(account());
        when(orderMapper.selectById("101")).thenReturn(order());
        when(douApiCommon.checkBefore(10L)).thenReturn(ResultVo.success(apiParams()));
        when(orderMapper.update(isNull(), any())).thenReturn(1, 1);
        when(orderItemMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(ewaybillLocalService.commitWaybillCode(any(), anyString(), anyString(), anyString(), anyString(),
                anyString(), isNull(), anyString(), anyString(), any(LocalDateTime.class)))
                .thenThrow(new RuntimeException("面单记录写入失败"));

        try (MockedStatic<DouWaybillApiHelper> helper = mockStatic(DouWaybillApiHelper.class)) {
            WaybillCode code = new WaybillCode();
            code.setTrackNo("YT999");
            code.setCompany("圆通速递");
            helper.when(() -> DouWaybillApiHelper.getWaybillCode(eq("ak"), eq("sk"), eq("tk"), any(WaybillCodeRequest.class)))
                    .thenReturn(ApiResultVo.success(List.of(code)));
            helper.when(() -> DouWaybillApiHelper.cancelWaybillCode("ak", "sk", "tk", "YTO", "YT999"))
                    .thenReturn(ApiResultVo.error(1, "平台繁忙"));

            AjaxResult result = controller.getWaybillCode("dou", actionRequest("101"));

            assertNotEquals(200, result.get("code"));
            String message = String.valueOf(result.get("msg"));
            assertTrue(message.contains("保存失败"), message);
            assertTrue(message.contains("回退失败"), message);
            assertTrue(message.contains("YT999"), message);
            assertTrue(message.contains("手工取消"), message);
        }
    }

    // ---------- 打印成功回写 / 发货 ----------

    @Test
    void pushPrintSuccessMarksRecordAndOrderPrinted() {
        OOrder order = order();
        order.setWaybillStatus(1);
        OOrderShipWaybill record = waybillRecord();
        record.setStatus(1);
        record.setPrintData("{\"encrypted\":\"data\"}");
        when(orderMapper.selectById("101")).thenReturn(order);
        when(shipWaybillMapper.selectList(any())).thenReturn(List.of(record));
        when(shipWaybillMapper.updateById(any(OOrderShipWaybill.class))).thenReturn(1);
        when(orderMapper.update(isNull(), any())).thenReturn(1);

        AjaxResult result = controller.pushPrintSuccess("dou", actionRequest("101"));

        assertEquals(200, result.get("code"));
        verify(shipWaybillMapper, times(1)).updateById(any(OOrderShipWaybill.class));
        verify(orderMapper, times(1)).update(isNull(), any());
        ArgumentCaptor<OOrderShipWaybill> captor = ArgumentCaptor.forClass(OOrderShipWaybill.class);
        verify(shipWaybillMapper).updateById(captor.capture());
        assertEquals(2, captor.getValue().getStatus());
    }

    @Test
    void pushShipSendPublishesLogisticsAndUpdatesOrderAndItems() {
        OOrder order = order();
        order.setWaybillCode("YT123");
        order.setWaybillStatus(2);
        order.setWaybillCompany("圆通速递");
        when(orderMapper.selectById("101")).thenReturn(order);
        when(shipWaybillMapper.selectList(any())).thenReturn(List.of(waybillRecord()));
        when(douApiCommon.checkBefore(10L)).thenReturn(ResultVo.success(apiParams()));
        when(accountService.list(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(Collections.emptyList());
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(orderItemMapper.update(isNull(), any())).thenReturn(1);
        when(shipWaybillMapper.updateById(any(OOrderShipWaybill.class))).thenReturn(1);

        try (MockedStatic<DouOrderApiHelper> helper = mockStatic(DouOrderApiHelper.class)) {
            helper.when(() -> DouOrderApiHelper.orderLogisticsAdd(anyString(), anyString(), anyString(),
                            anyString(), nullable(Long.class), anyString(), anyString()))
                    .thenReturn(ApiResultVo.success("发货成功"));

            AjaxResult result = controller.pushShipSend("dou", actionRequest("101"));

            assertEquals(200, result.get("code"));
            helper.verify(() -> DouOrderApiHelper.orderLogisticsAdd(eq("ak"), eq("sk"), eq("tk"),
                    eq("SO101"), isNull(), eq("YT123"), eq("圆通速递")), times(1));
        }
        verify(orderMapper, times(1)).update(isNull(), any());
        verify(orderItemMapper, times(1)).update(isNull(), any());
        verify(shipWaybillMapper, times(1)).updateById(any(OOrderShipWaybill.class));
    }

    @Test
    void pushShipSendKeepsLocalStateWhenPlatformFails() {
        OOrder order = order();
        order.setWaybillCode("YT123");
        order.setWaybillStatus(2);
        order.setWaybillCompany("圆通速递");
        when(orderMapper.selectById("101")).thenReturn(order);
        when(shipWaybillMapper.selectList(any())).thenReturn(List.of(waybillRecord()));
        when(douApiCommon.checkBefore(10L)).thenReturn(ResultVo.success(apiParams()));
        when(accountService.list(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(Collections.emptyList());

        try (MockedStatic<DouOrderApiHelper> helper = mockStatic(DouOrderApiHelper.class)) {
            helper.when(() -> DouOrderApiHelper.orderLogisticsAdd(anyString(), anyString(), anyString(),
                            anyString(), nullable(Long.class), anyString(), anyString()))
                    .thenReturn(ApiResultVo.error(1, "物流单号已被使用"));

            AjaxResult result = controller.pushShipSend("dou", actionRequest("101"));

            assertNotEquals(200, result.get("code"));
            assertTrue(String.valueOf(result.get("msg")).contains("物流单号已被使用"));
        }
        verify(orderMapper, never()).update(any(), any());
        verify(orderItemMapper, never()).update(any(), any());
        verify(shipWaybillMapper, never()).updateById(any(OOrderShipWaybill.class));
    }
}

