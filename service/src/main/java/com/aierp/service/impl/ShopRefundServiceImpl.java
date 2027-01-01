package com.aierp.service.impl;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import com.aierp.enums.EnumShopOrderStatus;
import com.aierp.enums.EnumShopRefundPhase;
import com.aierp.enums.PlatformRefundStatusMapper;
import com.aierp.mapper.OOrderItemMapper;
import com.aierp.mapper.OOrderMapper;
import com.aierp.mapper.ShopOrderItemMapper;
import com.aierp.mapper.ShopOrderMapper;
import com.aierp.mapper.ShopRefundMapper;
import com.aierp.model.entity.OOrderItem;
import com.aierp.model.entity.OOrder;
import com.aierp.model.entity.OShop;
import com.aierp.model.entity.ShopOrder;
import com.aierp.model.entity.ShopOrderItem;
import com.aierp.model.entity.ShopRefund;
import com.aierp.model.request.SaleOrderAfterAddRequest;
import com.aierp.service.ORefundService;
import com.aierp.service.OShopService;
import com.aierp.service.ShopRefundService;
import com.alibaba.fastjson2.util.DateUtils;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 针对表【oms_shop_refund(平台售后单)】的数据库操作Service实现
 */
@Service
@AllArgsConstructor
public class ShopRefundServiceImpl extends ServiceImpl<ShopRefundMapper, ShopRefund>
        implements ShopRefundService {
    private final OShopService shopService;
    private final ShopOrderItemMapper shopOrderItemMapper;
    private final ShopOrderMapper shopOrderMapper;
    private final OOrderItemMapper orderItemMapper;
    private final OOrderMapper orderMapper;
    private final ORefundService oRefundService;

    @Override
    public PageResult<ShopRefund> queryPageList(ShopRefund bo, PageQuery pageQuery) {
        ShopRefund q = bo == null ? new ShopRefund() : bo;
        LambdaQueryWrapper<ShopRefund> queryWrapper = new LambdaQueryWrapper<ShopRefund>()
                .eq(q.getMerchantId() != null, ShopRefund::getMerchantId, q.getMerchantId())
                .eq(StringUtils.hasText(q.getAfterId()), ShopRefund::getAfterId, q.getAfterId())
                .eq(q.getStatus() != null, ShopRefund::getStatus, q.getStatus())
                .eq(q.getType() != null, ShopRefund::getType, q.getType())
                .eq(q.getShopType() != null, ShopRefund::getShopType, q.getShopType())
                .eq(q.getShopId() != null, ShopRefund::getShopId, q.getShopId())
                .eq(StringUtils.hasText(q.getOrderId()), ShopRefund::getOrderId, q.getOrderId())
                .orderByDesc(ShopRefund::getId);
        Page<ShopRefund> page = this.baseMapper.selectPage(pageQuery.build(), queryWrapper);
        return PageResult.build(page);
    }

    /**
     * 保存/幂等更新平台售后单到 oms_shop_refund。
     * - 查重键：(shop_id, after_id, sku_id)，skuId 为空时归一化为 ""，保证幂等；
     * - 落库前补齐全部 NOT NULL 列（优先从同店铺 oms_shop_order / oms_shop_order_item 富化真实值，缺失时用安全默认值），
     *   避免 SQL 1364 / 23502 NOT NULL 失败；
     * - status 限定在标准域(0,1,2,3,4,5,6,8)，oms refund_status 由标准 status 推导（退款成功 status=4 -> refund_status=3）；
     * - 新增与更新的 update_time（秒级时间戳）与 update_on 均写当前时间，不再留 0/null。
     */
    @Override
    public ResultVo<Long> saveRefund(Long shopId, ShopRefund refund) {
        if (refund == null) return ResultVo.error("售后数据不能为空");
        if (!StringUtils.hasText(refund.getAfterId())) return ResultVo.error("缺少售后单号afterId");
        if (!StringUtils.hasText(refund.getOrderId())) return ResultVo.error("缺少平台订单号orderId");

        OShop shop = null;
        if (StringUtils.hasText(refund.getPlatformSellerId())) {
            shop = shopService.selectShopBySellerId(refund.getPlatformSellerId());
        }
        if (shop == null && shopId != null) {
            shop = shopService.getById(shopId);
        }
        if (shop == null && refund.getShopId() != null) {
            shop = shopService.getById(refund.getShopId());
        }
        if (shop == null) return ResultVo.error("店铺不存在");
        Long effectiveShopId = shop.getId();
        refund.setShopId(effectiveShopId);
        refund.setShopType(shop.getType() != null ? shop.getType() : (refund.getShopType() != null ? refund.getShopType() : 0));
        if (refund.getMerchantId() == null) {
            refund.setMerchantId(shop.getMerchantId() != null ? shop.getMerchantId() : 0L);
        }

        refund.setAfterId(PlatformRefundStatusMapper.truncate(refund.getAfterId().trim(), 50));
        refund.setOrderId(PlatformRefundStatusMapper.truncate(refund.getOrderId().trim(), 55));

        // 从同店铺 OMS 订单/子单富化商品、子单号、金额、数量与订单状态
        ShopOrder omsOrder = findOmsOrder(effectiveShopId, refund.getOrderId());
        List<ShopOrderItem> candidates = findOmsItemCandidates(effectiveShopId, omsOrder, refund.getOrderId());
        ShopOrderItem matchedItem = pickMatchedItem(candidates, refund);

        if (matchedItem != null) {
            // 已匹配到本店铺真实 OMS 子单：以库内真实 skuId / subOrderId 为准，修正平台编码或占位符差异
            if (StringUtils.hasText(matchedItem.getSkuId())) {
                refund.setSkuId(matchedItem.getSkuId());
            }
            if (StringUtils.hasText(matchedItem.getSubOrderId())) {
                refund.setSubOrderId(matchedItem.getSubOrderId());
            }
        }

        String normalizedSkuId = StringUtils.hasText(refund.getSkuId()) ? refund.getSkuId().trim() : "";
        refund.setSkuId(normalizedSkuId);
        enrichFromMatched(matchedItem, omsOrder, refund);

        // 幂等查重：(shopId, afterId, skuId)，兼容历史 sku_id 为 NULL 的记录
        LambdaQueryWrapper<ShopRefund> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ShopRefund::getShopId, effectiveShopId)
                .eq(ShopRefund::getAfterId, refund.getAfterId());
        if (normalizedSkuId.isEmpty()) {
            wrapper.and(w -> w.eq(ShopRefund::getSkuId, "").or().isNull(ShopRefund::getSkuId));
        } else {
            wrapper.eq(ShopRefund::getSkuId, normalizedSkuId);
        }
        wrapper.orderByAsc(ShopRefund::getId).last("LIMIT 1");
        List<ShopRefund> existList = this.baseMapper.selectList(wrapper);
        boolean isInsert = (existList == null || existList.isEmpty());

        normalizeColumns(refund, omsOrder, matchedItem, isInsert);

        LocalDateTime now = LocalDateTime.now();
        long nowSec = now.atZone(ZoneId.of("Asia/Shanghai")).toEpochSecond();
        refund.setUpdateTime(nowSec);
        refund.setUpdateOn(now);

        if (!isInsert) {
            ShopRefund exist = existList.get(0);
            refund.setId(exist.getId());
            // 更新分支不覆盖原始创建时间与非目标列
            refund.setCreateTime(null);
            refund.setCreateOn(null);
            this.baseMapper.updateById(refund);
            return ResultVo.success(exist.getId());
        }

        if (refund.getCreateTime() == null || refund.getCreateTime() <= 0) {
            refund.setCreateTime(nowSec);
        }
        refund.setCreateOn(now);
        this.baseMapper.insert(refund);
        return ResultVo.success(refund.getId());
    }

    private ShopOrder findOmsOrder(Long shopId, String orderId) {
        try {
            List<ShopOrder> list = shopOrderMapper.selectList(new LambdaQueryWrapper<ShopOrder>()
                    .eq(ShopOrder::getShopId, shopId)
                    .eq(ShopOrder::getOrderId, orderId)
                    .orderByDesc(ShopOrder::getId)
                    .last("LIMIT 1"));
            return (list == null || list.isEmpty()) ? null : list.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    private List<ShopOrderItem> findOmsItemCandidates(Long shopId, ShopOrder omsOrder, String orderId) {
        try {
            LambdaQueryWrapper<ShopOrderItem> iq = new LambdaQueryWrapper<>();
            iq.eq(ShopOrderItem::getShopId, shopId);
            if (omsOrder != null && omsOrder.getId() != null) {
                iq.and(w -> w.eq(ShopOrderItem::getOrderId, orderId)
                        .or().eq(ShopOrderItem::getShopOrderId, omsOrder.getId()));
            } else {
                iq.eq(ShopOrderItem::getOrderId, orderId);
            }
            List<ShopOrderItem> list = shopOrderItemMapper.selectList(iq);
            return list == null ? List.of() : list;
        } catch (Exception e) {
            return List.of();
        }
    }

    private ShopOrderItem pickMatchedItem(List<ShopOrderItem> candidates, ShopRefund refund) {
        if (candidates == null || candidates.isEmpty()) return null;
        if (refund.getShopOrderItemId() != null && refund.getShopOrderItemId() > 0) {
            for (ShopOrderItem c : candidates) {
                if (c != null && refund.getShopOrderItemId().equals(c.getId())) return c;
            }
        }
        if (StringUtils.hasText(refund.getSubOrderId())) {
            for (ShopOrderItem c : candidates) {
                if (c != null && refund.getSubOrderId().equals(c.getSubOrderId())) return c;
            }
        }
        if (StringUtils.hasText(refund.getSkuId())) {
            for (ShopOrderItem c : candidates) {
                if (c != null && (refund.getSkuId().equals(c.getSkuId()) || refund.getSkuId().equals(c.getOuterSkuId()))) {
                    return c;
                }
            }
        }
        // 仅在调用方未显式指定 subOrderId 时才允许单行兜底；已指定非子单标识(如 ORDER-LEVEL 运费/差额调整行)时不得强挂子单
        if (!StringUtils.hasText(refund.getSubOrderId()) && candidates.size() == 1) {
            return candidates.get(0);
        }
        return null;
    }

    private void enrichFromMatched(ShopOrderItem item, ShopOrder order, ShopRefund refund) {
        if (item != null) {
            if (!StringUtils.hasText(refund.getSubOrderId())) refund.setSubOrderId(item.getSubOrderId());
            if (!StringUtils.hasText(refund.getProductId())) refund.setProductId(item.getProductId());
            if (refund.getCount() == null) refund.setCount(item.getQuantity());
            if (refund.getSellCount() == null) refund.setSellCount(item.getQuantity());
            if (refund.getOrderAmount() == null) {
                refund.setOrderAmount(item.getItemAmount() != null ? item.getItemAmount() : item.getSalePrice());
            }
            if (!StringUtils.hasText(refund.getGoodsName())) refund.setGoodsName(item.getTitle());
            if (!StringUtils.hasText(refund.getGoodsImage())) refund.setGoodsImage(item.getImg());
            if (refund.getGoodsPrice() == null) refund.setGoodsPrice(item.getSalePrice());
            if (!StringUtils.hasText(refund.getOuterId())) refund.setOuterId(item.getOuterSkuId());
            if (refund.getShopOrderItemId() == null && item.getId() != null) refund.setShopOrderItemId(item.getId());
            if (refund.getShopOrderId() == null && item.getShopOrderId() != null) refund.setShopOrderId(item.getShopOrderId());
        }
        if (order != null) {
            if (refund.getOrderAmount() == null) refund.setOrderAmount(order.getOrderAmount());
            if (refund.getShopOrderId() == null && order.getId() != null) refund.setShopOrderId(order.getId());
            refund.setOrderStatus(PlatformRefundStatusMapper.standardOrderStatusCode(order.getOrderStatus()));
        }
    }

    private void normalizeColumns(ShopRefund refund, ShopOrder order, ShopOrderItem item, boolean isInsert) {
        refund.setStatus(PlatformRefundStatusMapper.ensureStandardStatus(refund.getStatus()));
        refund.setType(refund.getType() != null ? refund.getType() : 11);
        refund.setRefundStatus(PlatformRefundStatusMapper.omsRefundStatus(refund.getStatus()));
        refund.setUserShipStatus(refund.getUserShipStatus() != null ? refund.getUserShipStatus() : 0);
        refund.setDisputeRefundStatus(refund.getDisputeRefundStatus() != null ? refund.getDisputeRefundStatus() : 0);
        refund.setOrderShipStatus(refund.getOrderShipStatus() != null ? refund.getOrderShipStatus() : 0);
        refund.setGoodsStatus(refund.getGoodsStatus() != null ? refund.getGoodsStatus() : 0);
        if (refund.getRefundAmount() == null && isInsert) {
            refund.setRefundAmount(0);
        }

        String phase = StringUtils.hasText(refund.getRefundPhase())
                ? refund.getRefundPhase() : EnumShopRefundPhase.AFTER_SALE.getCode();
        refund.setRefundPhase(PlatformRefundStatusMapper.truncate(phase, 10));
        if (!StringUtils.hasText(refund.getStatusCode())) {
            refund.setStatusCode(PlatformRefundStatusMapper.codeOrUnknown(refund.getStatus()));
        } else {
            refund.setStatusCode(PlatformRefundStatusMapper.truncate(refund.getStatusCode(), 50));
        }
        if (!StringUtils.hasText(refund.getStatusName())) {
            refund.setStatusName(PlatformRefundStatusMapper.standardLabel(refund.getStatus()));
        }
        refund.setStatusName(PlatformRefundStatusMapper.truncate(refund.getStatusName(), 34));

        if (StringUtils.hasText(refund.getOrderStatus())) {
            refund.setOrderStatus(PlatformRefundStatusMapper.truncate(refund.getOrderStatus(), 15));
        } else if (isInsert) {
            refund.setOrderStatus("UNKNOWN");
        }

        if (isInsert) {
            if (!StringUtils.hasText(refund.getProductId())) refund.setProductId("0");
            if (refund.getOrderAmount() == null) refund.setOrderAmount(0);
            if (refund.getSellCount() == null) {
                refund.setSellCount(refund.getCount() != null && refund.getCount() > 0 ? refund.getCount() : 1);
            }
            if (refund.getCount() == null) refund.setCount(refund.getSellCount());
            if (refund.getShopOrderId() == null) refund.setShopOrderId(0L);
            if (refund.getShopOrderItemId() == null) refund.setShopOrderItemId(0L);
        } else {
            // 更新分支：若富化得到了真实 count/sellCount 则更新，缺失时保留库中原值（MP 非空策略忽略 null）
            if (refund.getCount() == null && refund.getSellCount() != null) refund.setCount(refund.getSellCount());
            if (refund.getSellCount() == null && refund.getCount() != null) refund.setSellCount(refund.getCount());
        }
        if (refund.getShopOrderId() == null) refund.setShopOrderId(0L);
        if (refund.getShopOrderItemId() == null) refund.setShopOrderItemId(0L);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo<Long> addRefund(SaleOrderAfterAddRequest addRequest) {
        if (addRequest == null || addRequest.getOrderItemId() == null) return ResultVo.error("缺少订单明细ID");
        if (addRequest.getType() != null && !Set.of(1, 10, 11, 20, 30, 80).contains(addRequest.getType())) {
            return ResultVo.error("不支持的售后类型：" + addRequest.getType());
        }
        if (addRequest.getRefundAmount() != null
                && (addRequest.getRefundAmount().isNaN() || addRequest.getRefundAmount() <= 0)) {
            return ResultVo.error("退款金额必须大于 0");
        }
        ShopOrderItem shopOrderItem = shopOrderItemMapper.selectById(addRequest.getOrderItemId());
        if (shopOrderItem == null) return ResultVo.error("订单item数据不存在");
        if (!Integer.valueOf(1).equals(shopOrderItem.getRefundStatus())) {
            return ResultVo.error("已申请售后，不能继续申请！");
        }
        if (Integer.valueOf(0).equals(shopOrderItem.getShipStatus())) {
            return ResultVo.error("未发货子订单，不能申请售后，如需取消请到订单列表中取消！");
        }

        ShopOrder shopOrder = shopOrderMapper.selectById(shopOrderItem.getShopOrderId());
        if (shopOrder == null) return ResultVo.error("订单数据不存在");
        Integer orderStatus = shopOrder.getOrderStatus();
        if (orderStatus == null || Set.of(
                EnumShopOrderStatus.NEW.getStatus(),
                EnumShopOrderStatus.WAIT_SHIP.getStatus(),
                EnumShopOrderStatus.CANCEL.getStatus(),
                EnumShopOrderStatus.CLOSED.getStatus(),
                EnumShopOrderStatus.WAIT_PAY.getStatus(),
                EnumShopOrderStatus.DELETED.getStatus(),
                EnumShopOrderStatus.LOCKED.getStatus(),
                EnumShopOrderStatus.REFUND.getStatus()).contains(orderStatus)) {
            return ResultVo.error("当前订单状态【" + PlatformRefundStatusMapper.standardOrderStatusCode(orderStatus)
                    + "】不允许手动添加售后（未发货请前往订单列表取消）");
        }

        ShopRefund refund = new ShopRefund();
        refund.setMerchantId(shopOrder.getMerchantId());
        refund.setShopId(shopOrder.getShopId());
        refund.setShopType(shopOrder.getShopType());
        refund.setShopOrderId(shopOrder.getId());
        refund.setShopOrderItemId(shopOrderItem.getId());
        String defaultAfterId = shopOrder.getShopId() + "-"
                + DateUtils.format(LocalDateTime.now(), "yyyyMMddHHmmss") + "-"
                + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        refund.setAfterId(StringUtils.hasText(addRequest.getRefundId()) ? addRequest.getRefundId() : defaultAfterId);
        refund.setType(addRequest.getType() != null ? addRequest.getType() : 11);
        refund.setOrderId(StringUtils.hasText(shopOrderItem.getOrderId()) ? shopOrderItem.getOrderId() : shopOrder.getOrderId());
        String subOrderId = shopOrderItem.getSubOrderId();
        refund.setSubOrderId(subOrderId);
        refund.setOrderAmount(shopOrderItem.getItemAmount() != null ? shopOrderItem.getItemAmount() : 0);
        if (shopOrderItem.getOrderTime() != null) {
            try {
                LocalDateTime dateTime = LocalDateTime.ofInstant(Instant.ofEpochSecond(shopOrderItem.getOrderTime()), ZoneId.of("Asia/Shanghai"));
                refund.setOrderTime(dateTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            } catch (Exception ignored) {
                // 时间格式失败不影响售后入库
            }
        }
        refund.setOrderStatus(PlatformRefundStatusMapper.standardOrderStatusCode(shopOrder.getOrderStatus()));
        refund.setOrderShipStatus(Integer.valueOf(0).equals(shopOrderItem.getShipStatus()) ? 0 : 1);
        refund.setProductId(shopOrderItem.getProductId());
        refund.setSkuId(shopOrderItem.getSkuId());
        refund.setSkuName(shopOrderItem.getSkuName());
        refund.setGoodsName(shopOrderItem.getTitle());
        refund.setGoodsImage(shopOrderItem.getImg());
        refund.setGoodsPrice(shopOrderItem.getSalePrice());
        refund.setOuterId(shopOrderItem.getOuterSkuId());
        int qty = shopOrderItem.getQuantity() != null && shopOrderItem.getQuantity() > 0 ? shopOrderItem.getQuantity() : 1;
        refund.setSellCount(qty);
        refund.setCount(qty);
        if (addRequest.getRefundAmount() != null) {
            refund.setRefundAmount(BigDecimal.valueOf(addRequest.getRefundAmount())
                    .multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).intValue());
        } else {
            refund.setRefundAmount(refund.getOrderAmount());
        }
        refund.setReason(addRequest.getReasonType());
        refund.setReturnWaybillId(addRequest.getReturnLogistics());
        refund.setUserShipStatus(0);
        refund.setDisputeRefundStatus(0);
        refund.setGoodsStatus(addRequest.getHasGoodReturn() != null ? addRequest.getHasGoodReturn() : 0);
        refund.setStatus(2); // 售后处理中
        refund.setStatusCode("MANUAL");
        refund.setStatusName("手动录入售后");
        refund.setRefundStatus(1); // oms 列：1待退款
        refund.setRefundPhase(EnumShopRefundPhase.AFTER_SALE.getCode());
        refund.setPlatformType(shopOrder.getPlatformType());
        refund.setRemark(addRequest.getRemark());
        LocalDateTime now = LocalDateTime.now();
        long nowSec = now.atZone(ZoneId.of("Asia/Shanghai")).toEpochSecond();
        refund.setCreateTime(nowSec);
        refund.setUpdateTime(nowSec);
        refund.setCreateOn(now);
        refund.setUpdateOn(now);
        this.baseMapper.insert(refund);

        // 更新 oms 子单状态为售后中
        ShopOrderItem itemUpdate = new ShopOrderItem();
        itemUpdate.setId(addRequest.getOrderItemId());
        itemUpdate.setRefundStatus(2);
        itemUpdate.setUpdateBy("手动添加售后");
        itemUpdate.setUpdateOn(now);
        shopOrderItemMapper.updateById(itemUpdate);

        // 同步至 ERP o_refund 并由收敛器按本店铺订单精确收敛 o_order_item / o_order_stocking_item（失败抛异常回滚整个事务）
        ResultVo<Long> syncResult = oRefundService.shopRefundMessage(refund.getId());
        if (syncResult == null || syncResult.getCode() != 0) {
            throw new IllegalStateException("手动售后同步至 ERP 失败：" + (syncResult == null ? "无响应" : syncResult.getMsg()));
        }

        return ResultVo.success(refund.getId());
    }
}
