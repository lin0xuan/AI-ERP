package com.aierp.erp.pull;

import com.aierp.common.ResultVo;
import com.aierp.common.api.ShopApiParams;
import com.aierp.erp.service.ShopApiCommon;
import com.aierp.erp.serviceImpl.ShopSyncService;
import com.aierp.model.entity.OShop;
import com.aierp.model.entity.ShopOrder;
import com.aierp.model.entity.ShopOrderItem;
import com.aierp.model.entity.ShopRefund;
import com.aierp.open.common.ApiResultVo;
import com.aierp.open.pdd.PddRefundApiHelper;
import com.aierp.open.pdd.model.AfterSale;
import com.aierp.open.wei.model.AfterSaleOrder;
import com.aierp.open.xhs.response.AfterSaleInfoResponse;
import com.aierp.service.OShopPullLasttimeService;
import com.aierp.service.OShopPullLogsService;
import com.aierp.service.OShopService;
import com.aierp.service.ShopGoodsService;
import com.aierp.service.ShopOrderService;
import com.aierp.service.ShopRefundService;
import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 各平台 *ShopPull 的 toRefund/toOrder 与拉售后返回结果的契约测试（MH-01 / H-05 / H-01 / M-04）。
 * 核心不变量：
 * - oms_shop_refund.status 与 o_refund.status 使用标准域 0..8（0申请 1关闭 2处理中 3退款中 4成功...），绝不写平台原始状态码；
 * - type 统一映射为内部标准类型（1售前 10退货 11仅退款 20换货 30维修 80补发）；
 * - statusCode/statusName 保留平台原始状态码与中文说明，且长度满足 DDL varchar(50)/varchar(35)；
 * - 子单 subOrderId 可确定生成，退款保存或汇聚同步任一失败时不返回假成功、不推进拉取水位。
 */
class PlatformRefundMappingContractTest {

    private static PullKit kit(ShopApiCommon api, ShopOrderService orderService, ShopRefundService refundService, ShopSyncService syncService) {
        return new PullKit(
                api != null ? api : mock(ShopApiCommon.class),
                mock(OShopService.class),
                orderService != null ? orderService : mock(ShopOrderService.class),
                refundService != null ? refundService : mock(ShopRefundService.class),
                mock(ShopGoodsService.class),
                syncService != null ? syncService : mock(ShopSyncService.class),
                mock(OShopPullLogsService.class),
                mock(OShopPullLasttimeService.class));
    }

    private static ShopRefund invokeToRefund(Object pull, Class<?> paramType, Object arg) throws Exception {
        for (Method m : pull.getClass().getDeclaredMethods()) {
            if (m.getParameterCount() == 1 && ShopRefund.class.isAssignableFrom(m.getReturnType())
                    && (m.getParameterTypes()[0].equals(paramType) || m.getParameterTypes()[0].isAssignableFrom(arg.getClass()))) {
                m.setAccessible(true);
                return (ShopRefund) m.invoke(pull, arg);
            }
        }
        throw new NoSuchMethodException(pull.getClass().getName() + " refund converter for " + paramType.getName());
    }

    private static ShopOrder invokeMethodOrder(Object pull, String method, Class<?> paramType, Object arg) throws Exception {
        Method m = pull.getClass().getDeclaredMethod(method, paramType);
        m.setAccessible(true);
        return (ShopOrder) m.invoke(pull, arg);
    }

    private static void assertStandardStatus(Integer status) {
        assertNotNull(status, "售后标准状态 status 不能为 null");
        assertTrue(status >= 0 && status <= 8, "售后标准状态必须在 0..8 内，实际=" + status);
    }

    private static void assertMetaValid(ShopRefund r) {
        assertNotNull(r.getStatusCode(), "statusCode 必须保留平台原始状态");
        assertNotNull(r.getStatusName(), "statusName 必须提供状态说明");
        assertTrue(r.getStatusCode().length() <= 50, "statusCode 长度不能超过 varchar(50)");
        assertTrue(r.getStatusName().length() <= 35, "statusName 长度不能超过 varchar(35)");
    }

    @Test
    void pddRefundMapsRawStatusAndTypeToStandardDomain() throws Exception {
        PddShopPull pull = new PddShopPull(kit(null, null, null, null));

        AfterSale success = new AfterSale();
        success.setId(5001L);
        success.setOrderSn("PDD-1");
        success.setSkuId("SKU-1");
        success.setGoodsId(123L);
        success.setGoodsNumber(2);
        success.setOrderAmount(100.0);
        success.setRefundAmount(50.0);
        success.setGoodsPrice("50.00");
        success.setAfterSalesStatus(10);
        success.setAfterSalesType(2);
        success.setCreatedTime("2026-12-01 10:00:00");
        success.setUpdatedTime("2026-12-01 10:05:00");

        ShopRefund r = invokeToRefund(pull, AfterSale.class, success);
        assertEquals(Integer.valueOf(4), r.getStatus(), "PDD afterSalesStatus=10 退款成功必须映射为标准 status=4");
        assertEquals(Integer.valueOf(10), r.getType(), "PDD afterSalesType=2 退货退款必须映射为标准 type=10");
        assertMetaValid(r);

        AfterSale unknown = new AfterSale();
        unknown.setId(5002L);
        unknown.setOrderSn("PDD-2");
        unknown.setSkuId("SKU-1");
        unknown.setAfterSalesStatus(999);
        unknown.setAfterSalesType(1);
        ShopRefund ru = invokeToRefund(pull, AfterSale.class, unknown);
        assertStandardStatus(ru.getStatus());
        assertNotEquals(Integer.valueOf(1), ru.getStatus(), "未知平台状态绝不能默认映射为关闭(1)");
        assertNotEquals(Integer.valueOf(4), ru.getStatus(), "未知平台状态绝不能默认映射为成功(4)");
        assertEquals(Integer.valueOf(11), ru.getType(), "PDD 仅退款 afterSalesType=1 映射为标准 type=11");
    }

    @Test
    void taoRefundMapsStringStatusAndOidToSubOrderId() throws Exception {
        TaoShopPull pull = new TaoShopPull(kit(null, null, null, null));
        JSONObject rf = new JSONObject();
        rf.put("refund_id", "9001");
        rf.put("tid", "TB-1");
        rf.put("oid", "TB-1-01");
        rf.put("num_iid", "800");
        rf.put("sku_id", "601");
        rf.put("sku", "601");
        rf.put("num", 2);
        rf.put("refund_fee", "30.00");
        rf.put("total_fee", "60.00");
        rf.put("status", "SUCCESS");
        rf.put("has_good_return", 1);
        rf.put("dispute_type", "REFUND_AND_RETURN");
        rf.put("created", "2026-12-01 10:00:00");

        ShopRefund r = invokeToRefund(pull, JSONObject.class, rf);
        assertEquals(Integer.valueOf(4), r.getStatus(), "淘宝字符串状态 SUCCESS 不能因 getIntValue 变成 0，必须映射为 4");
        assertEquals("TB-1-01", r.getSubOrderId(), "淘宝售后必须带上子订单号 oid");
        assertEquals(Integer.valueOf(10), r.getType());
        assertEquals("SUCCESS", r.getStatusCode());
        assertMetaValid(r);

        rf.put("status", "CLOSED");
        assertEquals(Integer.valueOf(1), invokeToRefund(pull, JSONObject.class, rf).getStatus(), "CLOSED 必须映射为 1 关闭");

        rf.put("status", "WAIT_SELLER_AGREE");
        assertEquals(Integer.valueOf(0), invokeToRefund(pull, JSONObject.class, rf).getStatus(), "待卖家同意必须映射为 0 申请");
    }

    @Test
    void jdRefundMapsServiceStatusOrderAmountAndCount() throws Exception {
        JdShopPull pull = new JdShopPull(kit(null, null, null, null));
        com.aierp.open.jd.model.AfterSale rf = new com.aierp.open.jd.model.AfterSale();
        rf.setServiceId(7001L);
        rf.setOrderId(880022L);
        rf.setSkuId(9001L);
        rf.setWareName("京东测试商品");
        rf.setActualPayPrice(88.50);
        rf.setServiceCount(3);
        rf.setCustomerExpect(1);
        rf.setServiceStatus(10010);
        rf.setServiceStatusName("完成");
        rf.setApproveResult(3);
        rf.setApplyTime("2026-12-01 10:00:00");
        rf.setUpdateDate("2026-12-01 11:00:00");

        ShopRefund r = invokeToRefund(pull, com.aierp.open.jd.model.AfterSale.class, rf);
        assertEquals(Integer.valueOf(4), r.getStatus(), "JD serviceStatus=10010 必须映射为标准 status=4");
        assertEquals("880022", r.getOrderId(), "JD 售后必须设置 orderId");
        assertNotNull(r.getOrderAmount(), "orderAmount 不能为 null（NOT NULL 列）");
        assertEquals(Integer.valueOf(3), r.getCount(), "售后数量 count 必须取 serviceCount");
        assertNotNull(r.getSellCount(), "sellCount 不能为 null（NOT NULL 列）");
        assertMetaValid(r);

        rf.setServiceStatus(10004);
        assertEquals(Integer.valueOf(1), invokeToRefund(pull, com.aierp.open.jd.model.AfterSale.class, rf).getStatus(), "JD 10004 审核关闭 -> 1");
        rf.setServiceStatus(10002);
        assertEquals(Integer.valueOf(2), invokeToRefund(pull, com.aierp.open.jd.model.AfterSale.class, rf).getStatus(), "JD 10002 待客户反馈 -> 2");
    }

    @Test
    void douRefundMapsStatusTypeAndSkuOrderId() throws Exception {
        DouShopPull pull = new DouShopPull(kit(null, null, null, null));
        com.aierp.open.dou.model.after.AfterSale rf = new com.aierp.open.dou.model.after.AfterSale();
        com.aierp.open.dou.model.after.AftersaleInfoBean af = new com.aierp.open.dou.model.after.AftersaleInfoBean();
        af.setAftersaleId("DY-A1");
        af.setAftersaleStatus(12);
        af.setAftersaleType(1);
        af.setAftersaleNum(2);
        af.setRefundAmount(2500);
        rf.setAftersaleInfo(af);

        com.aierp.open.dou.model.after.OrderInfoBean oi = new com.aierp.open.dou.model.after.OrderInfoBean();
        oi.setShopOrderId("DY-ORD-1");
        com.aierp.open.dou.model.after.RelatedOrderInfoBean ro = new com.aierp.open.dou.model.after.RelatedOrderInfoBean();
        ro.setProductId(123L);
        ro.setSkuOrderId("DY-SKU-ORD-1");
        ro.setShopSkuCode("SHOP-SKU-1");
        ro.setAftersaleItemNum(2);
        oi.setRelatedOrderInfo(List.of(ro));
        rf.setOrderInfo(oi);

        ShopRefund r = invokeToRefund(pull, com.aierp.open.dou.model.after.AfterSale.class, rf);
        assertEquals(Integer.valueOf(4), r.getStatus(), "抖音 aftersaleStatus=12 售后成功必须映射为标准 4");
        assertEquals(Integer.valueOf(11), r.getType(), "抖音 aftersaleType=1 已发货仅退款必须映射为标准 11");
        assertEquals("DY-SKU-ORD-1", r.getSubOrderId(), "抖音必须提取 sku_order_id 作为子订单号");
        assertMetaValid(r);

        af.setAftersaleStatus(28);
        assertEquals(Integer.valueOf(1), invokeToRefund(pull, com.aierp.open.dou.model.after.AfterSale.class, rf).getStatus(),
                "抖音 28 售后失败属于终态失败，必须关闭（1），不能常驻处理中(2)");

        af.setAftersaleStatus(6);
        assertEquals(Integer.valueOf(2), invokeToRefund(pull, com.aierp.open.dou.model.after.AfterSale.class, rf).getStatus(), "抖音 6 待商家同意 -> 2 处理中");
    }

    @Test
    void weiRefundMapsStatusesTypesAndUnknownSafely() throws Exception {
        WeiShopPull pull = new WeiShopPull(kit(null, null, null, null));
        AfterSaleOrder rf = new AfterSaleOrder();
        rf.setAfter_sale_order_id("WEI-A1");
        rf.setOrder_id("WEI-O1");
        rf.setType("REFUND");
        rf.setStatus("MERCHANT_REFUND_SUCCESS");
        rf.setReason_text("不想要了");

        ShopRefund r = invokeToRefund(pull, AfterSaleOrder.class, rf);
        assertEquals(Integer.valueOf(4), r.getStatus(), "微信 MERCHANT_REFUND_SUCCESS 必须映射为 4，不能落入 default->1 被误关");
        assertEquals("MERCHANT_REFUND_SUCCESS", r.getStatusCode());
        assertMetaValid(r);

        rf.setStatus("MERCHANT_PROCESSING");
        assertEquals(Integer.valueOf(2), invokeToRefund(pull, AfterSaleOrder.class, rf).getStatus(), "MERCHANT_PROCESSING 必须映射为 2 处理中");

        rf.setStatus("FUTURE_UNKNOWN");
        assertStandardStatus(invokeToRefund(pull, AfterSaleOrder.class, rf).getStatus());
        assertNotEquals(Integer.valueOf(1), invokeToRefund(pull, AfterSaleOrder.class, rf).getStatus(), "微信未知状态绝不能默认关闭");

        rf.setStatus("WAIT_SELLER_ACCEPT");
        rf.setType("EXCHANGE");
        ShopRefund ex = invokeToRefund(pull, AfterSaleOrder.class, rf);
        assertEquals(Integer.valueOf(0), ex.getStatus());
        assertEquals(Integer.valueOf(20), ex.getType(), "微信换货 EXCHANGE 必须映射为 20 而不是 11");
    }

    @Test
    void xhsRefundMapsStatusAndReturnType() throws Exception {
        XhsShopPull pull = new XhsShopPull(kit(null, null, null, null));
        AfterSaleInfoResponse rf = new AfterSaleInfoResponse();
        rf.setReturnsId("XHS-A1");
        rf.setOrderId("XHS-ORD-1");
        rf.setReturnType(2);
        rf.setStatus(1);
        rf.setAppliedSkusAmountYuan(120.0);
        rf.setRefundAmountYuan(120.0);
        rf.setReasonNameZh("尺寸不合适");

        ShopRefund pending = invokeToRefund(pull, AfterSaleInfoResponse.class, rf);
        assertEquals(Integer.valueOf(0), pending.getStatus(), "小红书 status=1 待审核必须映射为 0 申请，绝不能映射成 1 关闭");
        assertEquals(Integer.valueOf(20), pending.getType(), "小红书 returnType=2 换货必须映射为 20 换货");
        assertMetaValid(pending);

        rf.setStatus(4);
        assertEquals(Integer.valueOf(4), invokeToRefund(pull, AfterSaleInfoResponse.class, rf).getStatus(), "小红书 4 已完成 -> 4");
        rf.setStatus(5);
        assertEquals(Integer.valueOf(1), invokeToRefund(pull, AfterSaleInfoResponse.class, rf).getStatus(), "小红书 5 已取消 -> 1 关闭");
        rf.setStatus(14);
        assertEquals(Integer.valueOf(8), invokeToRefund(pull, AfterSaleInfoResponse.class, rf).getStatus(), "小红书 14 平台介入中 -> 8");
    }

    @Test
    void kwaiRefundMapsUnknownStatusIntoStandardDomain() throws Exception {
        KwaiShopPull pull = new KwaiShopPull(kit(null, null, null, null));
        JSONObject rf = new JSONObject();
        rf.put("refundId", "KS-1");
        rf.put("orderId", "KS-ORD-1");
        rf.put("refundType", 1);
        rf.put("refundStatus", 99999);
        rf.put("refundAmount", 1000);
        JSONObject item = new JSONObject();
        item.put("productId", "P1");
        item.put("skuId", "S1");
        item.put("count", 2);
        item.put("price", 500);
        rf.put("itemInfo", item);

        ShopRefund r = invokeToRefund(pull, JSONObject.class, rf);
        assertStandardStatus(r.getStatus());
        assertNotEquals(Integer.valueOf(1), r.getStatus(), "快手未知状态不得映射为关闭");
        assertNotEquals(Integer.valueOf(4), r.getStatus(), "快手未知状态不得映射为成功");
        assertNotNull(r.getOrderAmount(), "快手 orderAmount 必须有值（NOT NULL 列）");
        assertNotNull(r.getSellCount(), "快手 sellCount 必须有值（NOT NULL 列）");
        assertMetaValid(r);
    }

    @Test
    void pddOrderItemsGetSubOrderIdAndDefaults() throws Exception {
        PddShopPull pull = new PddShopPull(kit(null, null, null, null));
        com.aierp.open.pdd.model.Order o = new com.aierp.open.pdd.model.Order();
        o.setOrderSn("PDD-O-1");
        o.setOrderStatus(1);
        o.setRefundStatus(1);
        o.setGoodsAmount(89.8);
        o.setPayAmount(89.8);
        o.setPostage(0.0);
        o.setCreatedTime("2026-12-01 10:00:00");
        com.aierp.open.pdd.model.OrderItem it = new com.aierp.open.pdd.model.OrderItem();
        it.setGoodsId(11L);
        it.setSkuId(22L);
        it.setGoodsCount(2);
        it.setGoodsPrice(44.9);
        it.setGoodsName("测试商品");
        it.setGoodsSpec("黑色;XL");
        o.setItemList(List.of(it));

        ShopOrder so = invokeMethodOrder(pull, "toOrder", com.aierp.open.pdd.model.Order.class, o);
        assertNotNull(so.getItems());
        assertEquals(1, so.getItems().size());
        ShopOrderItem i = so.getItems().get(0);
        assertNotNull(i.getSubOrderId(), "PDD 子单 subOrderId 不能为 null，否则汇聚与子单匹配失效");
        assertNotNull(i.getItemAmount(), "子单 itemAmount 必须有默认值");
        assertEquals(Integer.valueOf(1), i.getRefundStatus(), "无售后子单 refundStatus 必须显式默认为 1");
    }

    @Test
    void pddPullRefundDoesNotReportSuccessWhenSaveFails() throws Exception {
        ShopApiCommon api = mock(ShopApiCommon.class);
        ShopApiParams params = new ShopApiParams();
        params.setAppKey("test-key");
        params.setAppSecret("test-secret");
        params.setAccessToken("test-token");
        when(api.checkBefore(eq(1L), eq(300))).thenReturn(ResultVo.success(params));

        ShopRefundService refundService = mock(ShopRefundService.class);
        when(refundService.saveRefund(eq(1L), any(ShopRefund.class)))
                .thenReturn(ResultVo.error("模拟插入 oms_shop_refund 失败"));
        ShopSyncService syncService = mock(ShopSyncService.class);
        OShopPullLasttimeService lasttimeService = mock(OShopPullLasttimeService.class);

        PullKit kit = new PullKit(api, mock(OShopService.class), mock(ShopOrderService.class), refundService,
                mock(ShopGoodsService.class), syncService, mock(OShopPullLogsService.class), lasttimeService);
        PddShopPull pull = new PddShopPull(kit);

        OShop shop = new OShop();
        shop.setId(1L);
        shop.setType(300);
        shop.setMerchantId(11L);

        AfterSale af = new AfterSale();
        af.setId(8001L);
        af.setOrderSn("PDD-FAIL-1");
        af.setSkuId("SKU-1");
        af.setAfterSalesStatus(2);
        af.setAfterSalesType(1);

        try (MockedStatic<PddRefundApiHelper> ms = mockStatic(PddRefundApiHelper.class)) {
            ms.when(() -> PddRefundApiHelper.pullRefundList(any(), any(), any(), anyInt(), anyInt(), anyInt(), anyInt()))
                    .thenReturn(ApiResultVo.success(1, List.of(af)));
            ResultVo<String> result = pull.pullPddRefund(shop, System.currentTimeMillis());
            assertNotEquals(0, result.getCode(), "保存全部失败时 pullRefund 绝不能返回 code=0 假成功，否则下游会发成功通知");
            assertNotNull(result.getMsg());
            verify(syncService, never()).syncRefund(anyLong());
            verify(lasttimeService, never()).save(any(com.aierp.model.entity.OShopPullLasttime.class));
            verify(lasttimeService, never()).updateById(any(com.aierp.model.entity.OShopPullLasttime.class));
        }
    }

    @Test
    void pddPullRefundDoesNotAdvanceWatermarkOrReportSuccessWhenSyncFails() throws Exception {
        ShopApiCommon api = mock(ShopApiCommon.class);
        ShopApiParams params = new ShopApiParams();
        params.setAppKey("test-key");
        params.setAppSecret("test-secret");
        params.setAccessToken("test-token");
        when(api.checkBefore(eq(1L), eq(300))).thenReturn(ResultVo.success(params));

        ShopRefundService refundService = mock(ShopRefundService.class);
        when(refundService.saveRefund(eq(1L), any(ShopRefund.class)))
                .thenReturn(ResultVo.success(123L));
        ShopSyncService syncService = mock(ShopSyncService.class);
        when(syncService.syncRefund(123L)).thenReturn(ResultVo.error("汇聚到 o_refund 失败"));
        OShopPullLasttimeService lasttimeService = mock(OShopPullLasttimeService.class);

        PullKit kit = new PullKit(api, mock(OShopService.class), mock(ShopOrderService.class), refundService,
                mock(ShopGoodsService.class), syncService, mock(OShopPullLogsService.class), lasttimeService);
        PddShopPull pull = new PddShopPull(kit);

        OShop shop = new OShop();
        shop.setId(1L);
        shop.setType(300);
        shop.setMerchantId(11L);

        AfterSale af = new AfterSale();
        af.setId(8002L);
        af.setOrderSn("PDD-SYNC-FAIL");
        af.setSkuId("SKU-1");
        af.setAfterSalesStatus(2);
        af.setAfterSalesType(1);

        try (MockedStatic<PddRefundApiHelper> ms = mockStatic(PddRefundApiHelper.class)) {
            ms.when(() -> PddRefundApiHelper.pullRefundList(any(), any(), any(), anyInt(), anyInt(), anyInt(), anyInt()))
                    .thenReturn(ApiResultVo.success(1, List.of(af)));
            ResultVo<String> result = pull.pullPddRefund(shop, System.currentTimeMillis());
            assertNotEquals(0, result.getCode(), "汇聚同步失败时不能报告拉取成功（水库闸门未灌入 ERP 不得推进水位）");
            verify(lasttimeService, never()).save(any(com.aierp.model.entity.OShopPullLasttime.class));
            verify(lasttimeService, never()).updateById(any(com.aierp.model.entity.OShopPullLasttime.class));
        }
    }

    @Test
    void legacyPlatformRefundIngressDeadClassesAndMethodsRemoved() {
        String[] deadClasses = {
                "JdRefundIngress", "JdvcRefundIngress", "TaoRefundIngress",
                "PddRefundIngress", "DouRefundIngress", "WeiRefundIngress"
        };
        for (String name : deadClasses) {
            assertThrows(ClassNotFoundException.class,
                    () -> Class.forName("com.aierp.service.impl.refund." + name),
                    "未接线死汇聚类必须删除，避免误接 " + name);
        }
        assertDoesNotThrow(() -> Class.forName("com.aierp.service.impl.refund.ShopRefundIngress"));

        String[] deadMethods = {
                "jdRefundMessage", "jdvcRefundMessage", "taoRefundMessage",
                "pddRefundMessage", "douRefundMessage", "weiRefundMessage"
        };
        List<String> declared = java.util.Arrays.stream(com.aierp.service.ORefundService.class.getDeclaredMethods())
                .map(Method::getName).toList();
        for (String m : deadMethods) {
            assertFalse(declared.contains(m), "ORefundService 死方法声明必须移除：" + m);
        }
        assertTrue(declared.contains("shopRefundMessage"), "统一汇聚入口 shopRefundMessage 必须保留");

        assertEquals("CANCEL", com.aierp.enums.EnumShopOrderStatus.CANCEL.getCode());
        assertEquals(Integer.valueOf(11), com.aierp.enums.EnumShopOrderStatus.getStatus("CANCEL"));
        assertEquals(Integer.valueOf(3), com.aierp.enums.EnumShopOrderStatus.getStatus("COMPLETE"));
    }
}
