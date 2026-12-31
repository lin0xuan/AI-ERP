package com.aierp.service.impl.order;

import com.aierp.common.ResultVo;
import com.aierp.enums.EnumOOrderStatus;
import com.aierp.enums.EnumShopType;
import com.aierp.mapper.ErpLogisticsCompanyMapper;
import com.aierp.mapper.ErpSalesOrderItemMapper;
import com.aierp.mapper.ErpSalesOrderMapper;
import com.aierp.mapper.ErpWarehouseMapper;
import com.aierp.mapper.ErpWarehouseShopMapper;
import com.aierp.mapper.OOrderItemMapper;
import com.aierp.mapper.OOrderMapper;
import com.aierp.mapper.OOrderStockingItemMapper;
import com.aierp.mapper.OOrderStockingMapper;
import com.aierp.mapper.OShopMapper;
import com.aierp.mapper.ShopOrderItemMapper;
import com.aierp.mapper.SysThirdSystemPushMapper;
import com.aierp.model.entity.ErpLogisticsCompany;
import com.aierp.model.entity.OOrder;
import com.aierp.model.entity.OOrderItem;
import com.aierp.model.entity.OOrderStocking;
import com.aierp.model.entity.ShopOrder;
import com.aierp.model.entity.ShopOrderItem;
import com.aierp.model.util.OrderItemNormalizer;
import com.aierp.service.ShopGoodsSkuService;
import com.aierp.service.ShopOrderService;
import com.aierp.service.msg.ErpOrderMessageService;
import com.aierp.service.support.OrderRefundConverger;
import com.aierp.sse.SseService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 平台订单（oms_shop_order）汇聚到 ERP 订单（o_order / o_order_item）。
 * 注意：平台 oms_shop_order_item.refund_status 可能为空或为陈旧快照，不能据此直接关闭主单/发货单；
 * 所有售后状态与关单收敛统一由 OrderRefundConverger 根据 oms_shop_refund 实退状态与数量计算。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ShopOrderMessageWork {
    private final SseService sseService;
    private final ErpWarehouseMapper warehouseMapper;
    private final ShopOrderService shopOrderService;
    private final ShopOrderItemMapper shopOrderItemMapper;
    private final OOrderMapper orderMapper;
    private final OOrderItemMapper orderItemMapper;
    private final OOrderStockingMapper shipOrderMapper;
    private final OOrderStockingItemMapper shipOrderItemMapper;
    private final ErpOrderMessageService erpOrderMessageService;
    private final ErpSalesOrderMapper erpSalesOrderMapper;
    private final ErpSalesOrderItemMapper erpSalesOrderItemMapper;
    private final ShopGoodsSkuService shopGoodsSkuMappingService;
    private final ErpWarehouseShopMapper erpWarehouseShopMapper;
    private final OShopMapper oShopMapper;
    private final ErpLogisticsCompanyMapper erpLogisticsCompanyMapper;
    private final OOrderStockingMapper orderStockingMapper;
    private final OOrderStockingItemMapper orderStockingItemMapper;
    private final SysThirdSystemPushMapper pushMapper;
    private final OrderRefundConverger orderRefundConverger;

    @Transactional(rollbackFor = Exception.class)
    public ResultVo<Long> shopOrderMessage(Long shopOrderId) {
        if (shopOrderId == null || shopOrderId <= 0) {
            return ResultVo.error("shopOrderId无效");
        }
        ShopOrder shopOrder = shopOrderService.getById(shopOrderId);
        if (shopOrder == null) {
            log.error("=====没有找到shopOrder数据=== id={}", shopOrderId);
            return ResultVo.error("数据不存在");
        }

        log.info("=============统一shopOrder{}-{}订单消息========", shopOrder.getId(), shopOrder.getShopType());
        Long shopId = shopOrder.getShopId();
        List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>()
                .eq(OOrder::getOrderNum, shopOrder.getOrderId())
                .eq(OOrder::getShopId, shopId));

        boolean isNew = oOrders == null || oOrders.isEmpty();
        OOrder target = new OOrder();
        if (!isNew) {
            target.setId(oOrders.get(0).getId());
        }
        target.setOrderMode(shopOrder.getOrderMode() != null ? shopOrder.getOrderMode() : 0);
        target.setOrderNum(shopOrder.getOrderId());
        target.setShopType(shopOrder.getShopType());
        target.setShopId(shopId);
        target.setMerchantId(shopOrder.getMerchantId());
        target.setBuyerMemo(shopOrder.getBuyerMemo());
        target.setSellerMemo(shopOrder.getSellerMemo());
        target.setPlatformStatusCode(shopOrder.getPlatformOrderStatus());
        target.setPlatformStatusDesc(shopOrder.getPlatformOrderStatusText());
        target.setGoodsAmount(fenToYuan(shopOrder.getGoodsAmount()));
        target.setPostFee(fenToYuan(shopOrder.getFreight()));
        target.setAmount(fenToYuan(shopOrder.getOrderAmount()));
        target.setChangeAmount(fenToYuan(shopOrder.getChangePrice()));
        target.setPayment(fenToYuan(shopOrder.getPaymentAmount()));
        target.setPlatformDiscount(fenToYuan(shopOrder.getPlatformDiscount()));
        target.setSellerDiscount(fenToYuan(shopOrder.getSellerDiscount()));
        target.setMerchantAmount(target.getAmount());
        target.setReceiverName(shopOrder.getReceiverName());
        target.setReceiverMobile(shopOrder.getReceiverPhone());
        target.setAddress(shopOrder.getAddress());
        target.setProvince(shopOrder.getProvince());
        target.setCity(shopOrder.getCity());
        target.setTown(shopOrder.getCounty());
        target.setOrderFinishTime(shopOrder.getFinishTime());

        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        long nowSec = System.currentTimeMillis() / 1000;
        long orderTs = shopOrder.getOrderTime() != null ? shopOrder.getOrderTime() : nowSec;
        long updateTs = shopOrder.getUpdateTime() != null ? shopOrder.getUpdateTime() : orderTs;
        try {
            LocalDateTime orderTime = Instant.ofEpochSecond(orderTs).atZone(ZoneId.of("Asia/Shanghai")).toLocalDateTime();
            LocalDateTime updateTime = Instant.ofEpochSecond(updateTs).atZone(ZoneId.of("Asia/Shanghai")).toLocalDateTime();
            target.setOrderTime(orderTime);
            target.setOrderModifiedTime(updateTime.format(formatter));
        } catch (Exception e) {
            log.warn("订单时间转换异常 shopOrderId={}: {}", shopOrderId, e.getMessage());
            if (isNew) target.setOrderTime(LocalDateTime.now());
        }

        Integer targetStatus = shopOrder.getOrderStatus();
        if (isNew) {
            target.setOrderStatus(targetStatus != null ? targetStatus : EnumOOrderStatus.WAIT_SHIP.getIndex());
            target.setCreateTime(LocalDateTime.now());
            target.setCreateBy("ORDER_MESSAGE");
            target.setSalesmanId(shopOrder.getFinderId());
            target.setSalesmanName(shopOrder.getLiveId());
            orderMapper.insert(target);
            sseService.broadcastNewOrderMessage(EnumShopType.getByIndex(target.getShopType()), target.getOrderNum());
        } else {
            OOrder existingOrder = oOrders.get(0);
            // 若主单已因全额退款关闭(13)，且平台快照并非明确关闭/取消，不用陈旧平台状态重开主单
            boolean closedByFullRefund = existingOrder.getOrderStatus() != null
                    && existingOrder.getOrderStatus() == EnumOOrderStatus.CLOSED.getIndex()
                    && (existingOrder.getCancelReason() != null && existingOrder.getCancelReason().contains("退款"));
            boolean platformClosed = targetStatus != null
                    && (targetStatus == EnumOOrderStatus.CANCEL.getIndex() || targetStatus == EnumOOrderStatus.CLOSED.getIndex());
            if (closedByFullRefund && !platformClosed) {
                target.setOrderStatus(null);
            } else {
                target.setOrderStatus(targetStatus);
            }
            target.setUpdateTime(LocalDateTime.now());
            target.setUpdateBy("ORDER_MESSAGE");
            orderMapper.updateById(target);

            // 发货单状态仅在平台给出非空且非退款误关状态下同步；关单收敛随后由收敛器统一裁决
            List<OOrderStocking> stockings = shipOrderMapper.selectList(
                    new LambdaQueryWrapper<OOrderStocking>().eq(OOrderStocking::getOOrderId, toLongSafe(target.getId())));
            if (stockings != null && target.getOrderStatus() != null) {
                for (OOrderStocking s : stockings) {
                    if (s == null || s.getId() == null) continue;
                    if (target.getOrderStatus() == EnumOOrderStatus.CLOSED.getIndex()
                            && s.getOrderStatus() != null && s.getOrderStatus() != EnumOOrderStatus.CLOSED.getIndex()
                            && closedByFullRefund) {
                        continue;
                    }
                    OOrderStocking stockingUpdate = new OOrderStocking();
                    stockingUpdate.setId(s.getId());
                    stockingUpdate.setOrderStatus(target.getOrderStatus());
                    stockingUpdate.setUpdateBy("通知更新订单状态");
                    stockingUpdate.setUpdateTime(LocalDateTime.now());
                    shipOrderMapper.updateById(stockingUpdate);
                }
            }
        }

        addShopOrderItem(target, shopOrder);
        // 统一由收敛器按 oms_shop_refund 重算子单/发货子项/主单/发货单售后与关单状态
        orderRefundConverger.reconcileOrder(shopId, shopOrder.getOrderId());
        return ResultVo.success(shopOrderId);
    }

    private void addShopOrderItem(OOrder oOrder, ShopOrder shopOrder) {
        List<ShopOrderItem> shopOrderItemList = shopOrderService.queryOrderItemList(shopOrder.getId());
        if (shopOrderItemList == null || shopOrderItemList.isEmpty()) {
            log.error("===========同步shopOrder====没有找到shopOrderItem, shopOrderId={}", shopOrder.getId());
            return;
        }
        // 固定顺序保证空 subOrderId 的重复键序号跨次同步保持一致，实现幂等
        shopOrderItemList.sort(Comparator.comparing(ShopOrderItem::getId, Comparator.nullsLast(Comparator.naturalOrder())));
        Set<String> usedSubOrderNums = new HashSet<>();
        LocalDateTime now = LocalDateTime.now();

        for (ShopOrderItem itemObject : shopOrderItemList) {
            if (itemObject == null) continue;

            OOrderItem orderItem = new OOrderItem();
            orderItem.setOrderId(oOrder.getId());
            orderItem.setShopId(oOrder.getShopId());
            orderItem.setShopType(oOrder.getShopType());
            orderItem.setMerchantId(oOrder.getMerchantId());
            orderItem.setOrderTime(oOrder.getOrderTime());
            orderItem.setOrderNum(oOrder.getOrderNum());

            String subNum = OrderItemNormalizer.subOrderKey(
                    oOrder.getOrderNum(), itemObject.getSkuId(), itemObject.getProductId(), itemObject.getSubOrderId());
            if (!usedSubOrderNums.add(subNum)) {
                String base = subNum.length() > 47 ? subNum.substring(0, 47) : subNum;
                int seq = 2;
                while (!usedSubOrderNums.add(base + "-" + seq)) {
                    seq++;
                }
                subNum = base + "-" + seq;
            }
            orderItem.setSubOrderNum(subNum);

            orderItem.setSkuNum(itemObject.getSkuCode());
            if (!StringUtils.hasText(orderItem.getSkuNum())) {
                orderItem.setSkuNum(itemObject.getOuterSkuId());
            }
            orderItem.setSkuId(itemObject.getSkuId());
            orderItem.setBarcode(itemObject.getBarcode());
            orderItem.setProductId(itemObject.getProductId());
            orderItem.setGoodsId(itemObject.getErpGoodsId());
            orderItem.setGoodsSkuId(itemObject.getErpGoodsSkuId());
            orderItem.setGoodsImg(itemObject.getImg());
            orderItem.setGoodsTitle(itemObject.getTitle());
            orderItem.setGoodsSpec(itemObject.getSkuName());

            int qty = itemObject.getQuantity() != null && itemObject.getQuantity() > 0 ? itemObject.getQuantity() : 1;
            int salePriceFen = itemObject.getSalePrice() != null ? itemObject.getSalePrice() : 0;
            int itemAmountFen = itemObject.getItemAmount() != null ? itemObject.getItemAmount() : salePriceFen * qty;
            int realPriceFen = itemObject.getRealPrice() != null ? itemObject.getRealPrice() : salePriceFen;
            orderItem.setGoodsPrice(salePriceFen / 100.0);
            orderItem.setItemAmount(itemAmountFen / 100.0);
            orderItem.setPayment(realPriceFen / 100.0);
            orderItem.setQuantity(qty);

            Long itemShopId = itemObject.getShopId() != null ? itemObject.getShopId() : oOrder.getShopId();
            if ((itemObject.getErpGoodsSkuId() == null || itemObject.getErpGoodsSkuId() <= 0)
                    && StringUtils.hasText(itemObject.getSkuId())) {
                var shopGoodsSkuMapping = shopGoodsSkuMappingService.selectByPlatformSkuId(itemObject.getSkuId(), itemShopId);
                if (shopGoodsSkuMapping != null) {
                    orderItem.setGoodsId(shopGoodsSkuMapping.getErpGoodsId());
                    orderItem.setGoodsSkuId(shopGoodsSkuMapping.getErpGoodsSkuId());
                } else {
                    orderItem.setGoodsId(0L);
                    orderItem.setGoodsSkuId(0L);
                }
            }

            // 用归一化后的 subOrderNum + 本订单 orderId + shopId 查重（绝不使用未归一化的原始 null subOrderId）
            List<OOrderItem> oOrderItems = orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>()
                    .eq(OOrderItem::getOrderId, orderItem.getOrderId())
                    .eq(OOrderItem::getShopId, oOrder.getShopId())
                    .eq(OOrderItem::getSubOrderNum, subNum));

            if (oOrderItems == null || oOrderItems.isEmpty()) {
                // 新增：refundStatus 为 null 时显式默认 1（无售后/售后关闭），绝不写 NULL
                orderItem.setRefundStatus(itemObject.getRefundStatus() != null ? itemObject.getRefundStatus() : 1);
                orderItem.setRefundCount(0);
                orderItem.setCreateTime(now);
                orderItem.setCreateBy("ORDER_MESSAGE");
                orderItemMapper.insert(orderItem);
            } else {
                // 更新：不覆盖已收敛的 refundStatus/refundCount（交由 OrderRefundConverger 按实退单状态收敛）
                orderItem.setRefundStatus(null);
                orderItem.setRefundCount(null);
                orderItem.setId(oOrderItems.get(0).getId());
                if (orderItem.getGoodsSkuId() == null || orderItem.getGoodsSkuId() == 0) {
                    orderItem.setGoodsId(null);
                    orderItem.setGoodsSkuId(null);
                }
                orderItem.setUpdateTime(now);
                orderItem.setUpdateBy("ORDER_MESSAGE");
                orderItemMapper.updateById(orderItem);
            }
        }
        log.info("===========同步shopOrder子单完成，shopOrderId={}，共{}条", shopOrder.getId(), shopOrderItemList.size());
    }

    private static Double fenToYuan(Integer fen) {
        return (fen != null ? fen : 0) / 100.0;
    }

    private static Long toLongSafe(String s) {
        if (!StringUtils.hasText(s)) return null;
        try {
            return Long.valueOf(s.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
