package com.aierp.erp.serviceImpl.ai;

import com.aierp.erp.operations.ToolDataScope;
import com.aierp.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 每轮对话按当前用户的数据范围构造一组 AI 查询工具。
 * 旧版 11 个查询工具不再作为 Spring 单例共享，避免把上一轮/其他用户的权限带进下一轮。
 */
@Component
@RequiredArgsConstructor
public class AiToolsetFactory {
    private final OGoodsService goodsService;
    private final OGoodsSkuService skuService;
    private final OGoodsInventoryService inventoryService;
    private final OOrderShipWaybillService waybillService;
    private final ShopMemberService memberService;
    private final ShopOrderService orderService;
    private final ErpPurchaseOrderService purchaseOrderService;
    private final ShopRefundService refundService;
    private final OShopService shopService;
    private final ErpStockInService stockInService;
    private final ErpStockOutService stockOutService;
    private final ErpSupplierService supplierService;
    private final ErpWarehouseService warehouseService;

    public record Toolset(GoodsTools goodsTools, OrderTools orderTools, RefundTools refundTools, InventoryTools inventoryTools,
                          ShopTools shopTools, PurchaseTools purchaseTools, MemberTools memberTools, SupplierTools supplierTools,
                          LogisticsTools logisticsTools, WarehouseTools warehouseTools, StockFlowTools stockFlowTools) {}

    public Toolset forScope(ToolDataScope scope) {
        ToolDataScope s = scope == null ? ToolDataScope.fromGrants(null) : scope;
        return new Toolset(
                new GoodsTools(goodsService, skuService, s),
                new OrderTools(orderService, s),
                new RefundTools(refundService, s),
                new InventoryTools(inventoryService, s),
                new ShopTools(shopService, s),
                new PurchaseTools(purchaseOrderService, s),
                new MemberTools(memberService, s),
                new SupplierTools(supplierService, s),
                new LogisticsTools(waybillService, s),
                new WarehouseTools(warehouseService, s),
                new StockFlowTools(stockInService, stockOutService, s));
    }
}