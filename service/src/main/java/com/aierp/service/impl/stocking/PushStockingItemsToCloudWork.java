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
public class PushStockingItemsToCloudWork {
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

    public ResultVo<String> pushOrderItemToCloudWarehouseByIds(List<Long> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return ResultVo.error("请选择要推送的商品");
        }
        List<OOrderItem> selectedItems = orderItemService.listByIds(itemIds.stream().map(String::valueOf).collect(Collectors.toList()));
        if (selectedItems == null || selectedItems.isEmpty()) {
            return ResultVo.error("未找到订单商品数据");
        }
        Map<String, List<OOrderItem>> groupedByOrder = selectedItems.stream()
                .collect(Collectors.groupingBy(OOrderItem::getOrderId));

        int success = 0;
        int fail = 0;
        for (Map.Entry<String, List<OOrderItem>> entry : groupedByOrder.entrySet()) {
            String orderId = entry.getKey();
            List<OOrderItem> items = entry.getValue();
            try {
                OOrder order = orderService.getById(orderId);
                if (order == null) {
                    log.error("推送云仓失败：订单不存在，orderId={}", orderId);
                    fail += items.size();
                    continue;
                }
                if (order.getOrderStatus() != 1) {
                    log.error("推送云仓失败：订单状态不是待发货，orderId={}", orderId);
                    fail += items.size();
                    continue;
                }

                List<OOrderStocking> existStockings = shipOrderMapper.selectList(new LambdaQueryWrapper<OOrderStocking>()
                        .eq(OOrderStocking::getOOrderId, Long.parseLong(orderId))
                        .eq(OOrderStocking::getType, EnumShipType.CLOUD_WAREHOUSE.getIndex())
                );

                OOrderStocking stocking;
                if (existStockings != null && !existStockings.isEmpty()) {
                    stocking = existStockings.get(0);
                    log.info("订单已有备货单，追加商品：orderId={}, stockingId={}", orderId, stocking.getId());
                } else {
                    stocking = new OOrderStocking();
                    stocking.setType(EnumShipType.CLOUD_WAREHOUSE.getIndex());
                    stocking.setMerchantId(order.getMerchantId());
                    stocking.setOOrderId(Long.parseLong(order.getId()));
                    stocking.setOrderNum(order.getOrderNum());
                    stocking.setOrderTime(order.getOrderTime());
                    stocking.setShopType(order.getShopType());
                    stocking.setShopId(order.getShopId());
                    stocking.setShipMode(0);
                    stocking.setRemark(order.getRemark());
                    stocking.setBuyerMemo(order.getBuyerMemo());
                    stocking.setSellerMemo(order.getSellerMemo());
                    stocking.setSendStatus(1);
                    stocking.setOrderStatus(order.getOrderStatus());
                    stocking.setWaybillStatus(0);
                    stocking.setStockingStatus(0);
                    stocking.setOrderType(0);
                    stocking.setErpPushStatus(1);
                    stocking.setErpPushResult("SUCCESS");
                    stocking.setCreateTime(LocalDateTime.now());
                    stocking.setCreateBy("推送云仓发货");
                    stocking.setProvince(order.getProvince());
                    stocking.setCity(order.getCity());
                    stocking.setTown(order.getTown());
                    stocking.setAddress(order.getAddress());
                    stocking.setReceiverName(order.getReceiverName());
                    stocking.setReceiverMobile(order.getReceiverMobile());
                    shipOrderMapper.insert(stocking);
                }

                for (OOrderItem item : items) {
                    long existCount = shipOrderItemService.count(new LambdaQueryWrapper<OOrderStockingItem>()
                            .eq(OOrderStockingItem::getOOrderItemId, Long.parseLong(item.getId()))
                            .eq(OOrderStockingItem::getShipOrderId, stocking.getId())
                    );
                    if (existCount > 0) {
                        log.info("商品已推送，跳过：itemId={}", item.getId());
                        continue;
                    }

                    OOrderStockingItem stockingItem = new OOrderStockingItem();
                    stockingItem.setShipOrderId(stocking.getId());
                    stockingItem.setMerchantId(order.getMerchantId());
                    stockingItem.setOOrderId(Long.parseLong(order.getId()));
                    stockingItem.setOOrderItemId(Long.parseLong(item.getId()));
                    stockingItem.setOrderNum(item.getOrderNum());
                    stockingItem.setSubOrderNum(item.getSubOrderNum());
                    stockingItem.setSkuId(item.getSkuId());
                    stockingItem.setProductId(item.getProductId());
                    stockingItem.setGoodsId(item.getGoodsId());
                    stockingItem.setGoodsSkuId(item.getGoodsSkuId());
                    stockingItem.setRefundStatus(item.getRefundStatus());
                    stockingItem.setGoodsName(item.getGoodsTitle());
                    stockingItem.setGoodsNum(item.getGoodsNum());
                    stockingItem.setGoodsImg(item.getGoodsImg());
                    stockingItem.setSkuName(item.getGoodsSpec());
                    stockingItem.setSkuCode(item.getSkuNum());
                    stockingItem.setBarcode(item.getBarcode());
                    stockingItem.setQuantity(item.getQuantity());
                    stockingItem.setUnshippedQuantity(item.getQuantity());
                    stockingItem.setSendStatus(0);
                    stockingItem.setOrderTime(item.getOrderTime());
                    stockingItem.setCreateTime(LocalDateTime.now());
                    stockingItem.setCreateBy("推送云仓发货");
                    shipOrderItemService.save(stockingItem);

                    OOrderItem updateItem = new OOrderItem();
                    updateItem.setId(item.getId());
                    updateItem.setShipType(EnumShipType.CLOUD_WAREHOUSE.getIndex());
                    updateItem.setShipStatus(1);
                    updateItem.setHasPushErp(1);
                    updateItem.setUpdateTime(LocalDateTime.now());
                    updateItem.setUpdateBy("推送云仓发货");
                    orderItemService.updateById(updateItem);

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

                log.info("推送云仓成功：orderId={}, orderNum={}", orderId, order.getOrderNum());
            } catch (Exception e) {
                log.error("推送云仓异常：orderId={}", orderId, e);
                fail += items.size();
            }
        }
        String msg = "推送完成，成功：" + success + "，失败：" + fail;
        if (fail > 0) return ResultVo.error(msg);
        return ResultVo.success(msg);
    }
}