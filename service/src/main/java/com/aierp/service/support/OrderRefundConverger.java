package com.aierp.service.support;

import com.aierp.enums.EnumOOrderStatus;
import com.aierp.enums.EnumShopOrderRefundStatus;
import com.aierp.mapper.OOrderItemMapper;
import com.aierp.mapper.OOrderMapper;
import com.aierp.mapper.OOrderStockingItemMapper;
import com.aierp.mapper.OOrderStockingMapper;
import com.aierp.mapper.ShopRefundMapper;
import com.aierp.model.entity.OOrder;
import com.aierp.model.entity.OOrderItem;
import com.aierp.model.entity.OOrderStocking;
import com.aierp.model.entity.OOrderStockingItem;
import com.aierp.model.entity.ShopRefund;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 售后状态收敛器：订单（o_order）、子单（o_order_item）、发货单（o_order_stocking）、
 * 发货子单（o_order_stocking_item）售后状态的单一收敛出口。
 *
 * 收敛规则：
 * 1) 子单退款状态只按本订单的 oms_shop_refund 匹配重算（先按 subOrderId 精确匹配，再按 skuId 兜底），
 *    状态 1（关闭）的售后不会把子单锁在 2/4，而是回退为 1（无未结售后）；
 * 2) 部分数量退款成功（已退数量 &lt; 购买数量）不会把子单标为全额退款完成(4)，也不会误关主单/发货单；
 * 3) 只有主单下全部子单都退款成功(4)且退款数量覆盖购买数量时，才把主单与对应发货单置为 CLOSED(13)
 *    并写 cancel_reason="子订单全部退款"，绝不写 11，绝不在无有效子单时误关；
 * 4) 所有查询与更新严格按本店铺/本订单主键维度收敛，不裸按 subOrderNum 跨店更新。
 */
@Component
public class OrderRefundConverger {

    private final OOrderMapper orderMapper;
    private final OOrderItemMapper orderItemMapper;
    private final OOrderStockingMapper orderStockingMapper;
    private final OOrderStockingItemMapper orderStockingItemMapper;
    private final ShopRefundMapper shopRefundMapper;

    public OrderRefundConverger(OOrderMapper orderMapper,
                                OOrderItemMapper orderItemMapper,
                                OOrderStockingMapper orderStockingMapper,
                                OOrderStockingItemMapper orderStockingItemMapper,
                                ShopRefundMapper shopRefundMapper) {
        this.orderMapper = orderMapper;
        this.orderItemMapper = orderItemMapper;
        this.orderStockingMapper = orderStockingMapper;
        this.orderStockingItemMapper = orderStockingItemMapper;
        this.shopRefundMapper = shopRefundMapper;
    }

    public void reconcileOrder(Long shopId, String orderNum) {
        if (!StringUtils.hasText(orderNum)) return;
        LambdaQueryWrapper<OOrder> oq = new LambdaQueryWrapper<>();
        oq.eq(OOrder::getOrderNum, orderNum);
        if (shopId != null) oq.eq(OOrder::getShopId, shopId);
        oq.orderByDesc(OOrder::getId).last("LIMIT 1");
        List<OOrder> orders = orderMapper.selectList(oq);
        if (orders == null || orders.isEmpty() || orders.get(0) == null) return;
        OOrder oOrder = orders.get(0);
        reconcile(oOrder, oOrder.getShopId() != null ? oOrder.getShopId() : shopId, orderNum);
    }

    public void reconcile(OOrder oOrder, Long shopId, String orderNum) {
        if (oOrder == null || !StringUtils.hasText(oOrder.getId())) return;
        Long effectiveShopId = shopId != null ? shopId : oOrder.getShopId();
        LocalDateTime now = LocalDateTime.now();

        List<OOrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>()
                .eq(OOrderItem::getOrderId, oOrder.getId())
                .orderByAsc(OOrderItem::getId));

        LambdaQueryWrapper<ShopRefund> rq = new LambdaQueryWrapper<>();
        rq.eq(ShopRefund::getOrderId, orderNum);
        if (effectiveShopId != null) rq.eq(ShopRefund::getShopId, effectiveShopId);
        List<ShopRefund> shopRefunds = shopRefundMapper.selectList(rq);
        if (shopRefunds == null) shopRefunds = List.of();

        List<OOrderStockingItem> allShipItems = new ArrayList<>();
        Long orderPkLong = toLong(oOrder.getId());
        List<OOrderStocking> stockings = orderStockingMapper.selectList(new LambdaQueryWrapper<OOrderStocking>()
                .eq(OOrderStocking::getOOrderId, orderPkLong != null ? orderPkLong : 0L));
        if (stockings == null) stockings = List.of();
        for (OOrderStocking s : stockings) {
            if (s == null || s.getId() == null) continue;
            List<OOrderStockingItem> siList = orderStockingItemMapper.selectList(new LambdaQueryWrapper<OOrderStockingItem>()
                    .eq(OOrderStockingItem::getShipOrderId, s.getId()));
            if (siList != null) allShipItems.addAll(siList);
        }

        // 每个子单匹配到的售后记录
        Map<String, List<ShopRefund>> matchedByItemId = new LinkedHashMap<>();
        for (OOrderItem item : items) {
            if (item == null || item.getId() == null) continue;
            matchedByItemId.put(item.getId(), new ArrayList<>());
        }
        for (ShopRefund r : shopRefunds) {
            if (r == null) continue;
            List<OOrderItem> matched = matchItems(items, r);
            for (OOrderItem m : matched) {
                List<ShopRefund> bucket = matchedByItemId.get(m.getId());
                if (bucket != null && !bucket.contains(r)) bucket.add(r);
            }
        }

        // 重算每个子单期望的 refundStatus / refundCount / 是否足额退成功
        Map<String, Integer> targetRefundCount = new HashMap<>();
        Map<String, Boolean> fullRefundedByItemId = new HashMap<>();

        for (OOrderItem item : items) {
            if (item == null || item.getId() == null) continue;
            List<ShopRefund> matched = matchedByItemId.getOrDefault(item.getId(), List.of());
            int qty = item.getQuantity() != null && item.getQuantity() > 0 ? item.getQuantity() : 1;
            int succeededQty = 0;
            boolean hasRefunding = false;
            boolean hasActiveProcessing = false;

            for (ShopRefund r : matched) {
                int st = r.getStatus() == null ? 2 : r.getStatus();
                if (st == 1) continue; // 售后关闭：不算有效售后，也不计入退款成功数量
                int rqty = r.getCount() != null && r.getCount() > 0 ? r.getCount()
                        : (r.getSellCount() != null && r.getSellCount() > 0 ? r.getSellCount() : 1);
                if (st == 4) {
                    succeededQty += rqty;
                } else if (st == 3) {
                    hasRefunding = true;
                } else {
                    hasActiveProcessing = true;
                }
            }

            int desiredStatus;
            if (succeededQty >= qty && qty > 0) {
                desiredStatus = EnumShopOrderRefundStatus.COMPLETE.getStatus();
            } else if (hasRefunding) {
                desiredStatus = EnumShopOrderRefundStatus.REFUNDING.getStatus();
            } else if (hasActiveProcessing || succeededQty > 0) {
                desiredStatus = EnumShopOrderRefundStatus.AFTER.getStatus();
            } else {
                desiredStatus = EnumShopOrderRefundStatus.NOT_REFUND.getStatus();
            }
            targetRefundCount.put(item.getId(), succeededQty);
            fullRefundedByItemId.put(item.getId(), desiredStatus == EnumShopOrderRefundStatus.COMPLETE.getStatus() && succeededQty >= qty);

            if (!Objects.equals(item.getRefundStatus(), desiredStatus)
                    || !Objects.equals(item.getRefundCount(), targetRefundCount.get(item.getId()))) {
                OOrderItem upd = new OOrderItem();
                upd.setId(item.getId());
                upd.setRefundStatus(desiredStatus);
                upd.setRefundCount(targetRefundCount.get(item.getId()));
                upd.setUpdateTime(now);
                orderItemMapper.updateById(upd);
            }

            for (OOrderStockingItem si : allShipItems) {
                if (si == null || si.getId() == null || si.getOOrderItemId() == null) continue;
                Long itemPk = toLong(item.getId());
                if (itemPk != null && si.getOOrderItemId().equals(itemPk)
                        && !Objects.equals(si.getRefundStatus(), desiredStatus)) {
                    OOrderStockingItem supd = new OOrderStockingItem();
                    supd.setId(si.getId());
                    supd.setRefundStatus(desiredStatus);
                    supd.setUpdateTime(now);
                    orderStockingItemMapper.updateById(supd);
                }
            }
        }

        // 主单：非空且所有子单均足额退成功才关主单（统一 13 CLOSED，绝不写 11）
        boolean allOrderItemsFullRefunded = !items.isEmpty();
        for (OOrderItem item : items) {
            if (item == null || item.getId() == null || !Boolean.TRUE.equals(fullRefundedByItemId.get(item.getId()))) {
                allOrderItemsFullRefunded = false;
                break;
            }
        }

        // 发货单：该发货单下所有关联子单均足额退成功（或主单已足额全退）才关闭
        for (OOrderStocking s : stockings) {
            if (s == null || s.getId() == null) continue;
            List<OOrderStockingItem> sItems = new ArrayList<>();
            for (OOrderStockingItem si : allShipItems) {
                if (si != null && s.getId().equals(si.getShipOrderId())) sItems.add(si);
            }
            boolean shipFullRefunded = allOrderItemsFullRefunded;
            if (!shipFullRefunded) {
                shipFullRefunded = !sItems.isEmpty();
                for (OOrderStockingItem si : sItems) {
                    if (si == null || si.getOOrderItemId() == null) {
                        shipFullRefunded = false;
                        break;
                    }
                    boolean matchedFull = false;
                    for (OOrderItem oi : items) {
                        if (oi != null && si.getOOrderItemId().equals(toLong(oi.getId()))
                                && Boolean.TRUE.equals(fullRefundedByItemId.get(oi.getId()))) {
                            matchedFull = true;
                            break;
                        }
                    }
                    if (!matchedFull) {
                        shipFullRefunded = false;
                        break;
                    }
                }
            }
            boolean shipClosedByRefund = "子订单全部退款".equals(s.getUpdateBy());
            if (shipFullRefunded && (s.getOrderStatus() == null || s.getOrderStatus() != EnumOOrderStatus.CLOSED.getIndex())) {
                OOrderStocking supd = new OOrderStocking();
                supd.setId(s.getId());
                supd.setOrderStatus(EnumOOrderStatus.CLOSED.getIndex());
                supd.setUpdateBy("子订单全部退款");
                supd.setUpdateTime(now);
                orderStockingMapper.updateById(supd);
            } else if (!shipFullRefunded && shipClosedByRefund
                    && s.getOrderStatus() != null && s.getOrderStatus() == EnumOOrderStatus.CLOSED.getIndex()) {
                OOrderStocking supd = new OOrderStocking();
                supd.setId(s.getId());
                supd.setOrderStatus(EnumOOrderStatus.SHIPPED.getIndex());
                supd.setUpdateBy("售后关闭恢复");
                supd.setUpdateTime(now);
                orderStockingMapper.updateById(supd);
            }
        }

        boolean orderClosedByRefund = "子订单全部退款".equals(oOrder.getCancelReason())
                || "子订单全部退款".equals(oOrder.getUpdateBy());
        if (allOrderItemsFullRefunded
                && (oOrder.getOrderStatus() == null || oOrder.getOrderStatus() != EnumOOrderStatus.CLOSED.getIndex())) {
            OOrder oupd = new OOrder();
            oupd.setId(oOrder.getId());
            oupd.setOrderStatus(EnumOOrderStatus.CLOSED.getIndex());
            oupd.setCancelReason("子订单全部退款");
            oupd.setUpdateBy("子订单全部退款");
            oupd.setUpdateTime(now);
            orderMapper.updateById(oupd);
        } else if (!allOrderItemsFullRefunded && orderClosedByRefund
                && oOrder.getOrderStatus() != null && oOrder.getOrderStatus() == EnumOOrderStatus.CLOSED.getIndex()) {
            OOrder oupd = new OOrder();
            oupd.setId(oOrder.getId());
            oupd.setOrderStatus(EnumOOrderStatus.SHIPPED.getIndex());
            oupd.setCancelReason("售后关闭恢复");
            oupd.setUpdateBy("售后关闭恢复");
            oupd.setUpdateTime(now);
            orderMapper.updateById(oupd);
        }
    }

    private List<OOrderItem> matchItems(List<OOrderItem> items, ShopRefund r) {
        List<OOrderItem> result = new ArrayList<>();
        if (!StringUtils.hasText(r.getSubOrderId())) {
            if (StringUtils.hasText(r.getSkuId())) {
                for (OOrderItem it : items) {
                    if (it != null && r.getSkuId().equals(it.getSkuId())) result.add(it);
                }
            }
            if (result.isEmpty() && items.size() == 1) {
                result.add(items.get(0));
            }
            return result;
        }
        for (OOrderItem it : items) {
            if (it != null && r.getSubOrderId().equals(it.getSubOrderNum())) result.add(it);
        }
        if (result.isEmpty() && StringUtils.hasText(r.getSkuId())) {
            for (OOrderItem it : items) {
                if (it != null && r.getSkuId().equals(it.getSkuId())) result.add(it);
            }
        }
        return result;
    }

    private static Long toLong(String s) {
        if (!StringUtils.hasText(s)) return null;
        try {
            return Long.valueOf(s.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
