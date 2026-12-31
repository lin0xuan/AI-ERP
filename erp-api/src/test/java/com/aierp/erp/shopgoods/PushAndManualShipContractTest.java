package com.aierp.erp.shopgoods;

import com.aierp.common.AjaxResult;
import com.aierp.common.ResultVo;
import com.aierp.erp.controller.erp.RefundController;
import com.aierp.erp.controller.oms.ShopOrderController;
import com.aierp.erp.controller.oms.ShopRefundController;
import com.aierp.erp.service.ShopPullApiService;
import com.aierp.erp.serviceImpl.ShopSyncService;
import com.aierp.service.ORefundService;
import com.aierp.service.ShopOrderItemService;
import com.aierp.service.ShopOrderService;
import com.aierp.service.ShopRefundService;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/**
 * M-10：批量推送 OMS 全败不得返回 code=200 假成功；部分成功须结构化返回 success/fail 并在前端 warning；
 * /refund/pushErp 空壳桩绝不返回 success；manual_ship.vue 接真实 manualShipment 而非假提示。
 */
class PushAndManualShipContractTest {

    private static Path findRepoRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (dir != null) {
            if (Files.exists(dir.resolve("docs/qihang-erp.sql")) && Files.exists(dir.resolve("erp-api/src/main/java"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("找不到仓库根目录");
    }

    private static Object countField(Object data, String key) {
        assertNotNull(data, "响应 data 中必须包含结构化 success/fail 统计对象");
        assertInstanceOf(Map.class, data, "响应 data 应为 {success, fail} 结构");
        return ((Map<?, ?>) data).get(key);
    }

    @Test
    void shopOrderPushOmsReturnsErrorOnTotalFailureAndStructuredCountsOnPartial() {
        ShopSyncService sync = mock(ShopSyncService.class);
        ShopOrderController c = new ShopOrderController(
                mock(ShopOrderService.class), mock(ShopOrderItemService.class), sync, mock(ShopPullApiService.class));

        when(sync.syncOrder(anyLong())).thenReturn(ResultVo.error("平台拒绝"));
        AjaxResult allFail = c.pushOms(Map.of("ids", List.of(1L, 2L)));
        assertNotEquals(200, allFail.get("code"), "10 条全败时不能返回 code=200 让前端弹绿色成功提示");
        assertTrue(String.valueOf(allFail.get("msg")).contains("2"), String.valueOf(allFail.get("msg")));
        assertEquals(0, ((Number) countField(allFail.get("data"), "success")).intValue());
        assertEquals(2, ((Number) countField(allFail.get("data"), "fail")).intValue());

        clearInvocations(sync);
        when(sync.syncOrder(1L)).thenReturn(ResultVo.success(100L));
        when(sync.syncOrder(2L)).thenReturn(ResultVo.error("库存不足"));
        when(sync.syncOrder(3L)).thenThrow(new RuntimeException("网络超时"));
        AjaxResult partial = c.pushOms(Map.of("ids", List.of(1L, 2L, 3L)));
        assertEquals(200, partial.get("code"));
        assertEquals(1, ((Number) countField(partial.get("data"), "success")).intValue());
        assertEquals(2, ((Number) countField(partial.get("data"), "fail")).intValue());

        AjaxResult empty = c.pushOms(Map.of("ids", List.of()));
        assertNotEquals(200, empty.get("code"), "ids 为空列表必须明确报参数错误而非成功 0 条");
    }

    @Test
    void shopRefundPushOmsReturnsErrorOnTotalFailureAndStructuredCountsOnPartial() {
        ShopSyncService sync = mock(ShopSyncService.class);
        ShopRefundController c = new ShopRefundController(
                mock(ShopRefundService.class), sync, mock(ShopPullApiService.class));

        when(sync.syncRefund(anyLong())).thenReturn(ResultVo.error("同步拒绝"));
        AjaxResult allFail = c.pushOms(Map.of("ids", List.of(11L, 12L)));
        assertNotEquals(200, allFail.get("code"), "售后推送全败不得返回固定 AjaxResult.success");
        assertEquals(0, ((Number) countField(allFail.get("data"), "success")).intValue());
        assertEquals(2, ((Number) countField(allFail.get("data"), "fail")).intValue());

        clearInvocations(sync);
        when(sync.syncRefund(11L)).thenReturn(ResultVo.success(1L));
        when(sync.syncRefund(12L)).thenReturn(ResultVo.error("状态冲突"));
        AjaxResult partial = c.pushOms(Map.of("ids", List.of(11L, 12L)));
        assertEquals(200, partial.get("code"));
        assertEquals(1, ((Number) countField(partial.get("data"), "success")).intValue());
        assertEquals(1, ((Number) countField(partial.get("data"), "fail")).intValue());

        assertNotEquals(200, c.pushOms(Map.of("ids", List.of())).get("code"));
    }

    @Test
    void refundPushErpNeverReturnsFakeSuccessAndRetainsPermission() throws Exception {
        RefundController controller = new RefundController(mock(ORefundService.class));
        Method target = null;
        for (Method m : RefundController.class.getDeclaredMethods()) {
            PostMapping pm = m.getAnnotation(PostMapping.class);
            if (pm != null && java.util.Arrays.asList(pm.value()).contains("/pushErp/{ids}")) {
                target = m;
                break;
            }
        }
        assertNotNull(target, "RefundController 必须保留已声明权限的 /pushErp/{ids} 映射");
        assertNotNull(target.getAnnotation(PreAuthorize.class), "pushErp 必须保留 @PreAuthorize 权限校验");

        AjaxResult res = (AjaxResult) target.invoke(controller, (Object) new Long[]{1L, 2L});
        assertNotEquals(200, res.get("code"), "逻辑全注释的 /refund/pushErp 不能返回 success() 造假");
        String msg = String.valueOf(res.get("msg"));
        assertTrue(msg.contains("停用") || msg.contains("未接入") || msg.contains("不支持"), "必须明确告知调用方功能未启用/停用：" + msg);
    }

    @Test
    void frontendManualShipAndPushOmsSourceContractsAreHonest() throws Exception {
        Path root = findRepoRoot();
        String manualShip = Files.readString(
                root.resolve("vue3/src/views/shipping/cloud_warehouse/manual_ship.vue"), StandardCharsets.UTF_8);
        assertTrue(manualShip.contains("manualShipmentOrder"), "manual_ship.vue 必须调用真实发货接口 manualShipmentOrder");
        assertFalse(manualShip.contains("ElMessage.success('手动确认发货: '"), "禁止只弹假绿色成功提示而不调后端");
        assertTrue(manualShip.contains("order:order:ship"), "手动发货按钮必须加 order:order:ship 权限控制");
        assertTrue(manualShip.contains("warehouseId") && manualShip.contains("shippingNumber"),
                "手动发货必须录入真实本地仓库、物流公司与物流单号");

        String shopOrderView = Files.readString(
                root.resolve("vue3/src/views/shop/order/index.vue"), StandardCharsets.UTF_8);
        assertFalse(shopOrderView.contains("ElMessage.success('推送成功')"),
                "推送完成不能忽略后端实际成功/失败条数直接硬编码弹 '推送成功'，须按 res.data.fail 区分 warning/success");

        String goodsApi = Files.readString(root.resolve("vue3/src/api/shop/goods.ts"), StandardCharsets.UTF_8);
        assertFalse(goodsApi.contains("pull_download"), "后端不存在 /shop/goods/pull_download，前端死 API 包装必须移除");
        String shopOrderApi = Files.readString(root.resolve("vue3/src/api/shop/order.ts"), StandardCharsets.UTF_8);
        assertFalse(shopOrderApi.contains("offlineOrderCreate"), "后端不存在 offlineOrderCreate 接口，死 API 包装须清理");
        assertFalse(shopOrderApi.contains("cancelOrder"), "ShopOrderController 无 cancelOrder 端点，死 API 包装须清理");
        assertFalse(Files.exists(root.resolve("vue3/src/api/order/salesOrder.ts")),
                "api/order/salesOrder.ts 指向不存在的 /api/erp-api/sales/order/** 且全仓 0 引用，孤儿死 API 模块须删除");
    }
}
