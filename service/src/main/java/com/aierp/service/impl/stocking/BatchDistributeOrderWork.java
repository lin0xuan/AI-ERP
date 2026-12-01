package com.aierp.service.impl.stocking;

import com.aierp.common.DateHelper;
import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import com.aierp.enums.*;
import com.aierp.mapper.*;
import com.aierp.model.bo.SupplierShipConfirmRequest;
import com.aierp.model.entity.*;
import com.aierp.model.bo.StockingOrderBo;
import com.aierp.model.bo.WarehouseManualShipOrderBo;
import com.aierp.model.vo.PushOrderToShipperResult;
import com.aierp.request.ShipRecordQueryRequest;
import com.aierp.request.SupplierShipOrderSearchRequest;
import com.aierp.service.*;
import com.aierp.common.utils.DateUtils;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.util.StringUtils;
import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class BatchDistributeOrderWork {
    private final OOrderItemService orderItemService;
    private final OOrderService orderService;
    private final OGoodsSkuService goodsSkuService;
    private final OGoodsService goodsService;
    private final OShopService shopService;
    private final ErpMerchantService merchantService;
    private final OOrderStockingMapper shipOrderMapper;
    private final OOrderStockingItemService shipOrderItemService;
    private final ErpSupplierService supplierService;
    private final ErpSalesOrderMapper erpSalesOrderMapper;
    private final ErpSalesOrderItemMapper erpSalesOrderItemMapper;
    private final ShopOrderService shopOrderService;
    private final ShopOrderItemMapper shopOrderItemMapper;
    private final ShopGoodsSkuService shopGoodsSkuMappingService;
    private final ErpWarehouseService erpWarehouseService;
    private final ErpSupplierCustomerMapper supplierCustomerMapper;
    private final ErpSupplierProductItemService supplierProductItemService;
    private final ErpSupplierProductItemMapper supplierProductItemMapper;

    public ResultVo<String> batchDistributeOrderToSupplierShip(List<Long> orderIds, Long supplierId) {
        if (orderIds == null || orderIds.isEmpty()) {
            return ResultVo.error("请选择要推送的订单");
        }
        if (supplierId == null || supplierId <= 0) {
            return ResultVo.error("缺少参数：供应商ID");
        }
        ErpSupplier supplier = supplierService.getById(supplierId);
        if (supplier == null) return ResultVo.error("供应商不存在");
        if (supplier.getIsShipper() != 1) return ResultVo.error("供应商不支持发货");
        if (supplier.getWarehouseId() == null || supplier.getWarehouseId() <= 0) return ResultVo.error("供应商未设置发货仓库");

        ErpWarehouse warehouse = erpWarehouseService.getById(supplier.getWarehouseId());
        if (warehouse == null) return ResultVo.error("仓库不存在");

        int success = 0;
        int fail = 0;
        for (Long orderId : orderIds) {
            try {
                OOrder order = orderService.getById(orderId);
                if (order == null) {
                    log.error("分配供应商发货失败：订单不存在，orderId={}", orderId);
                    fail++;
                    continue;
                }
                if (order.getOrderStatus() != 1) {
                    log.error("分配供应商发货失败：订单状态不是待发货，orderId={}", orderId);
                    fail++;
                    continue;
                }
                if (order.getDistStatus() != null && order.getDistStatus() == 2) {
                    log.error("分配供应商发货失败：订单已全部分配，orderId={}", orderId);
                    fail++;
                    continue;
                }

                List<OOrderItem> items = orderItemService.list(new LambdaQueryWrapper<OOrderItem>()
                        .eq(OOrderItem::getOrderId, orderId)
                        .eq(OOrderItem::getRefundStatus, 1)
                        .eq(OOrderItem::getShipStatus, 0)
                );
                if (items == null || items.isEmpty()) {
                    log.error("分配供应商发货失败：没有待发货的item，orderId={}", orderId);
                    fail++;
                    continue;
                }

                // 校验商品在供应商中是否存在
                List<OOrderStockingItem> stockingItemList = new ArrayList<>();
                boolean hasError = false;
                for (OOrderItem item : items) {
                    Long goodsSkuId = item.getGoodsSkuId();
                    Long goodsId = item.getGoodsId();
                    if (item.getGoodsSkuId() == null || item.getGoodsSkuId() == 0) {
                        log.error("订单商品未绑定商品库，itemId={}", item.getId());
                        OOrderItem updateOrderItem = new OOrderItem();
                        updateOrderItem.setId(item.getId());
                        updateOrderItem.setUpdateTime(LocalDateTime.now());
                        updateOrderItem.setUpdateBy("商品未绑定商品库");
                        updateOrderItem.setRemark("商品未绑定商品库");
                        orderItemService.updateById(updateOrderItem);
                        hasError = true;
                        fail++;
                        continue;
                    }
                    ErpSupplierProductItem supplierProductItem = supplierProductItemMapper.selectOne(
                            new LambdaQueryWrapper<ErpSupplierProductItem>()
                                    .eq(ErpSupplierProductItem::getSupplierId, supplierId)
                                    .eq(ErpSupplierProductItem::getErpGoodsSkuId, goodsSkuId)
                    );
                    if (supplierProductItem == null || supplierProductItem.getWarehouseGoodsId() == null || supplierProductItem.getWarehouseGoodsId() == 0) {
                        log.error("订单商品在供应商中不存在：skuId={}, supplierId={}", goodsSkuId, supplierId);
                        OOrderItem updateOrderItem = new OOrderItem();
                        updateOrderItem.setId(item.getId());
                        updateOrderItem.setUpdateTime(LocalDateTime.now());
                        updateOrderItem.setUpdateBy("供应商商品不存在");
                        updateOrderItem.setRemark("供应商商品不存在");
                        orderItemService.updateById(updateOrderItem);
                        hasError = true;
                        fail++;
                        continue;
                    }

                    OOrderStockingItem stockingItem = new OOrderStockingItem();
                    stockingItem.setMerchantId(item.getMerchantId());
                    stockingItem.setOOrderId(Long.parseLong(item.getOrderId()));
                    stockingItem.setOOrderItemId(Long.parseLong(item.getId()));
                    stockingItem.setOrderTime(item.getOrderTime());
                    stockingItem.setOrderNum(item.getOrderNum());
                    stockingItem.setSubOrderNum(item.getSubOrderNum());
                    stockingItem.setSupplierId(supplierId);
                    stockingItem.setSkuId(item.getSkuId());
                    stockingItem.setProductId(item.getProductId());
                    stockingItem.setGoodsId(item.getGoodsId());
                    stockingItem.setGoodsSkuId(item.getGoodsSkuId());
                    stockingItem.setWarehouseGoodsId(supplierProductItem.getWarehouseGoodsId());
                    stockingItem.setRefundStatus(item.getRefundStatus());
                    stockingItem.setGoodsName(item.getGoodsTitle());
                    stockingItem.setGoodsNum(item.getGoodsNum());
                    stockingItem.setGoodsImg(item.getGoodsImg());
                    stockingItem.setSkuName(item.getGoodsSpec());
                    stockingItem.setSkuCode(item.getSkuNum());
                    stockingItem.setBarcode(item.getBarcode());
                    stockingItem.setSendStatus(EnumShipStatus.NOT.getIndex());
                    stockingItem.setCreateTime(LocalDateTime.now());
                    stockingItem.setQuantity(item.getQuantity() - (item.getRefundCount() == null ? 0 : item.getRefundCount()));
                    stockingItem.setUnshippedQuantity(stockingItem.getQuantity());
                    stockingItemList.add(stockingItem);
                }

                if (stockingItemList.isEmpty()) {
                    log.error("没有可分配供应商发货的商品，orderId={}", orderId);
                    continue;
                }

                OOrderStocking shipOrder = new OOrderStocking();
                shipOrder.setMerchantId(order.getMerchantId());
                shipOrder.setOOrderId(Long.parseLong(order.getId()));
                shipOrder.setShipperId(supplier.getId());
                shipOrder.setWarehouseId(warehouse.getId());
                shipOrder.setWarehouseName(warehouse.getWarehouseName());
                shipOrder.setWarehouseType(warehouse.getWarehouseType());
                shipOrder.setWarehouseNo(warehouse.getWarehouseNo());
                shipOrder.setType(EnumShipType.SUPPLIER.getIndex());
                shipOrder.setShipMode(0);
                shipOrder.setOrderNum(order.getOrderNum());
                shipOrder.setOrderTime(order.getOrderTime());
                shipOrder.setShopType(order.getShopType());
                shipOrder.setShopId(order.getShopId());
                shipOrder.setRemark(order.getRemark());
                shipOrder.setBuyerMemo(order.getBuyerMemo());
                shipOrder.setSellerMemo(order.getSellerMemo());
                shipOrder.setSendStatus(1);
                shipOrder.setCreateTime(LocalDateTime.now());
                shipOrder.setProvince(order.getProvince());
                shipOrder.setCity(order.getCity());
                shipOrder.setTown(order.getTown());
                shipOrder.setAddress(order.getAddress());
                shipOrder.setReceiverName(order.getReceiverName());
                shipOrder.setReceiverMobile(order.getReceiverMobile());
                shipOrder.setOrderStatus(order.getOrderStatus());
                shipOrderMapper.insert(shipOrder);

                for (OOrderStockingItem item : stockingItemList) {
                    item.setShipOrderId(shipOrder.getId());
                    shipOrderItemService.save(item);
                    OOrderItem up = new OOrderItem();
                    up.setId(item.getOOrderItemId().toString());
                    up.setShipType(EnumShipType.SUPPLIER.getIndex());
                    up.setShipperType(EnumShipType.SUPPLIER.toString());
                    up.setShipperName(supplier.getName());
                    up.setShipperNo(supplier.getNumber());
                    up.setShipperId(supplier.getId());
                    up.setShipStatus(1);
                    up.setUpdateTime(LocalDateTime.now());
                    up.setUpdateBy("分配给供应商发货");
                    orderItemService.updateById(up);
                    success++;
                }

                long unassignedCount = orderItemService.count(new LambdaQueryWrapper<OOrderItem>()
                        .eq(OOrderItem::getOrderId, orderId)
                        .eq(OOrderItem::getRefundStatus, 1)
                        .eq(OOrderItem::getShipStatus, 0)
                );
                OOrder updateOrder = new OOrder();
                updateOrder.setId(order.getId());
                if (unassignedCount == 0) {
                    updateOrder.setDistStatus(2);
                } else {
                    updateOrder.setDistStatus(1);
                }
                orderService.updateById(updateOrder);

                log.info("分配供应商发货成功：orderId={}, orderNum={}", orderId, order.getOrderNum());
            } catch (Exception e) {
                log.error("分配供应商发货异常：orderId={}", orderId, e);
                fail++;
            }
        }
        String msg = "推送完成，成功：" + success + "，失败：" + fail;
        if (fail > 0) return ResultVo.error(msg);
        return ResultVo.success(msg);
    }
}