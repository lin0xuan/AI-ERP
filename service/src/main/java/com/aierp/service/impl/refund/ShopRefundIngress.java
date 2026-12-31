package com.aierp.service.impl.refund;

import com.aierp.common.ResultVo;
import com.aierp.enums.PlatformRefundStatusMapper;
import com.aierp.mapper.*;
import com.aierp.model.entity.ORefund;
import com.aierp.model.entity.ShopRefund;
import com.aierp.service.ShopGoodsSkuService;
import com.aierp.service.support.OrderRefundConverger;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 平台售后单（oms_shop_refund）汇聚到 ERP 售后（o_refund）并联动收敛订单/发货单状态。
 * 单一活链路：所有平台售后汇聚均经由此类，平台原生状态已在 pull 转换器映射为标准域。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ShopRefundIngress {

    private final ORefundMapper mapper;
    private final ORefundAfterSaleMapper afterSaleMapper;
    private final OOrderItemMapper orderItemMapper;
    private final OOrderMapper orderMapper;
    private final OOrderStockingMapper orderStockingMapper;
    private final OOrderStockingItemMapper orderStockingItemMapper;
    private final OGoodsSkuMapper goodsSkuMapper;
    private final ErpSalesOrderMapper erpSalesOrderMapper;
    private final ErpSalesOrderItemMapper erpSalesOrderItemMapper;
    private final ShopGoodsSkuService shopGoodsSkuService;
    private final ShopGoodsMapper shopGoodsMapper;
    private final ErpWarehouseMapper erpWarehouseMapper;
    private final ErpSupplierMapper goodsSupplierMapper;
    private final ShopRefundMapper shopRefundMapper;
    private final OrderRefundConverger orderRefundConverger;

    @Transactional(rollbackFor = Exception.class)
    public ResultVo<Long> shopRefundMessage(Long shopRefundId) {
        if (shopRefundId == null || shopRefundId <= 0) {
            return ResultVo.error("售后ID无效");
        }
        ShopRefund shopRefund = shopRefundMapper.selectById(shopRefundId);
        if (shopRefund == null) {
            log.error("售后汇聚失败：未找到 oms_shop_refund 记录，id={}", shopRefundId);
            return ResultVo.error("售后记录不存在");
        }

        String orderNum = shopRefund.getOrderId();
        String afterId = PlatformRefundStatusMapper.truncate(
                StringUtils.hasText(shopRefund.getAfterId()) ? shopRefund.getAfterId() : String.valueOf(shopRefundId), 50);
        String skuId = shopRefund.getSkuId() != null ? shopRefund.getSkuId() : "";
        Long shopId = shopRefund.getShopId();
        Long merchantId = shopRefund.getMerchantId() != null ? shopRefund.getMerchantId() : 0L;
        int type = shopRefund.getType() != null ? shopRefund.getType() : 11;
        int status = PlatformRefundStatusMapper.ensureStandardStatus(shopRefund.getStatus());
        int hasProcessing = status == 1 ? 9 : 0;
        int hasGoodReturn = (type == 10 || type == 20) ? 1 : 0;
        int qty = shopRefund.getCount() != null && shopRefund.getCount() > 0 ? shopRefund.getCount()
                : (shopRefund.getSellCount() != null && shopRefund.getSellCount() > 0 ? shopRefund.getSellCount() : 1);
        String subOrderNum = StringUtils.hasText(shopRefund.getSubOrderId()) ? shopRefund.getSubOrderId() : null;

        Double orderAmountYuan = BigDecimal.valueOf(shopRefund.getOrderAmount() != null ? shopRefund.getOrderAmount() : 0)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP).doubleValue();
        Double refundFeeYuan = BigDecimal.valueOf(shopRefund.getRefundAmount() != null ? shopRefund.getRefundAmount() : 0)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP).doubleValue();

        String statusCode = StringUtils.hasText(shopRefund.getStatusCode())
                ? shopRefund.getStatusCode() : PlatformRefundStatusMapper.codeOrUnknown(status);
        String statusName = StringUtils.hasText(shopRefund.getStatusName())
                ? shopRefund.getStatusName() : PlatformRefundStatusMapper.standardLabel(status);

        LambdaQueryWrapper<ORefund> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ORefund::getRefundNum, afterId);
        if (shopId != null) wrapper.eq(ORefund::getShopId, shopId);
        if (skuId.isEmpty()) {
            wrapper.and(w -> w.eq(ORefund::getSkuId, "").or().isNull(ORefund::getSkuId));
        } else {
            wrapper.eq(ORefund::getSkuId, skuId);
        }
        wrapper.orderByAsc(ORefund::getId).last("LIMIT 1");
        List<ORefund> oRefunds = mapper.selectList(wrapper);

        Long erpGoodsId = 0L;
        Long erpGoodsSkuId = 0L;
        if (StringUtils.hasText(skuId)) {
            var mapping = shopGoodsSkuService.selectByPlatformSkuId(skuId, shopId);
            if (mapping != null) {
                erpGoodsId = mapping.getErpGoodsId();
                erpGoodsSkuId = mapping.getErpGoodsSkuId();
            }
        }

        if (oRefunds == null || oRefunds.isEmpty()) {
            ORefund insert = new ORefund();
            insert.setShopId(shopId);
            insert.setShopType(shopRefund.getShopType());
            insert.setMerchantId(merchantId);
            insert.setRefundNum(afterId);
            insert.setOrderNum(orderNum != null ? orderNum : "");
            insert.setOrderItemNum(subOrderNum);
            insert.setRefundType(type);
            insert.setHasGoodReturn(hasGoodReturn);
            insert.setOrderAmount(orderAmountYuan);
            insert.setRefundFee(refundFeeYuan);
            insert.setRefundReason(shopRefund.getReason());
            insert.setSkuId(skuId);
            insert.setGoodsId(erpGoodsId);
            insert.setGoodsSkuId(erpGoodsSkuId);
            insert.setSkuNum(shopRefund.getOuterId());
            insert.setGoodsName(shopRefund.getGoodsName());
            insert.setGoodsImage(shopRefund.getGoodsImage());
            insert.setGoodsSku("");
            insert.setQuantity(qty);
            insert.setShippingStatus(shopRefund.getOrderShipStatus() != null ? shopRefund.getOrderShipStatus() : 0);
            insert.setPlatformStatus(statusCode);
            insert.setPlatformStatusText(statusName);
            insert.setReturnLogisticsCompany(shopRefund.getReturnDeliveryName());
            insert.setReturnLogisticsCode(shopRefund.getReturnWaybillId());
            insert.setStatus(status);
            insert.setErpPushStatus(0);
            insert.setErpStatus(0);
            insert.setHasProcessing(hasProcessing);
            if (shopRefund.getRemark() != null) {
                insert.setRemark(shopRefund.getRemark());
            }
            applyExchangeOnInsert(insert, shopRefund, shopId);
            insert.setCreateTime(LocalDateTime.now());
            insert.setCreateBy("REFUND_MESSAGE");
            insert.setUpdateTime(LocalDateTime.now());
            insert.setUpdateBy("REFUND_MESSAGE");
            mapper.insert(insert);
            log.info("售后汇聚新增成功 afterId={} shopId={} oRefundId={}", afterId, shopId, insert.getId());
        } else {
            ORefund existing = oRefunds.get(0);
            ORefund update = new ORefund();
            update.setId(existing.getId());
            update.setShopId(shopId);
            if (shopRefund.getShopType() != null) update.setShopType(shopRefund.getShopType());
            update.setMerchantId(merchantId);
            if (orderNum != null) update.setOrderNum(orderNum);
            if (subOrderNum != null) update.setOrderItemNum(subOrderNum);
            update.setRefundType(type);
            update.setHasGoodReturn(hasGoodReturn);
            update.setOrderAmount(orderAmountYuan);
            update.setRefundFee(refundFeeYuan);
            if (shopRefund.getReason() != null) update.setRefundReason(shopRefund.getReason());
            update.setSkuId(skuId);
            update.setGoodsId(erpGoodsId);
            update.setGoodsSkuId(erpGoodsSkuId);
            if (shopRefund.getOuterId() != null) update.setSkuNum(shopRefund.getOuterId());
            if (shopRefund.getGoodsName() != null) update.setGoodsName(shopRefund.getGoodsName());
            if (shopRefund.getGoodsImage() != null) update.setGoodsImage(shopRefund.getGoodsImage());
            update.setQuantity(qty);
            update.setShippingStatus(shopRefund.getOrderShipStatus() != null ? shopRefund.getOrderShipStatus() : 0);
            update.setPlatformStatus(statusCode);
            update.setPlatformStatusText(statusName);
            update.setReturnLogisticsCompany(shopRefund.getReturnDeliveryName());
            update.setReturnLogisticsCode(shopRefund.getReturnWaybillId());
            update.setStatus(status);
            // hasProcessing：1=已处理绝不覆盖；9/0 可流转（关闭→9，重开/处理中→0）
            if (!Integer.valueOf(1).equals(existing.getHasProcessing())) {
                update.setHasProcessing(hasProcessing);
            }
            if (shopRefund.getRemark() != null) {
                update.setRemark(shopRefund.getRemark());
            }
            applyExchangeOnUpdate(update, existing, shopRefund, shopId);
            update.setUpdateTime(LocalDateTime.now());
            update.setUpdateBy("REFUND_MESSAGE");
            mapper.updateById(update);
            log.info("售后汇聚更新成功 afterId={} shopId={} oRefundId={}", afterId, shopId, existing.getId());
        }

        // 统一收敛子单/发货子项/主单/发货单状态（关闭回退 1、部分退不关主单、足额全退才置 CLOSED=13）
        orderRefundConverger.reconcileOrder(shopId, orderNum);
        return ResultVo.success(shopRefundId);
    }

    private void applyExchangeOnInsert(ORefund target, ShopRefund shopRefund, Long shopId) {
        if (StringUtils.hasText(shopRefund.getExchangeSkuId())) {
            target.setExchangeSkuId(shopRefund.getExchangeSkuId());
            target.setExchangeGoodsName(shopRefund.getExchangeGoodsName());
            target.setExchangeGoodsPrice(shopRefund.getExchangeGoodsPrice());
            target.setExchangeGoodsNum(shopRefund.getExchangeGoodsNum());
            var exchangeMapping = shopGoodsSkuService.selectByPlatformSkuId(shopRefund.getExchangeSkuId(), shopId);
            target.setExchangeErpGoodsSkuId(exchangeMapping != null && exchangeMapping.getErpGoodsSkuId() != null
                    ? exchangeMapping.getErpGoodsSkuId() : 0L);
        } else {
            target.setExchangeErpGoodsSkuId(0L);
        }
        target.setExchangeErpOrderId(0L);
    }

    private void applyExchangeOnUpdate(ORefund update, ORefund existing, ShopRefund shopRefund, Long shopId) {
        if (!StringUtils.hasText(shopRefund.getExchangeSkuId())) {
            return;
        }
        if (!shopRefund.getExchangeSkuId().equals(existing.getExchangeSkuId())) {
            update.setExchangeSkuId(shopRefund.getExchangeSkuId());
            update.setExchangeGoodsName(shopRefund.getExchangeGoodsName());
            update.setExchangeGoodsPrice(shopRefund.getExchangeGoodsPrice());
            update.setExchangeGoodsNum(shopRefund.getExchangeGoodsNum());
            var exchangeMapping = shopGoodsSkuService.selectByPlatformSkuId(shopRefund.getExchangeSkuId(), shopId);
            update.setExchangeErpGoodsSkuId(exchangeMapping != null && exchangeMapping.getErpGoodsSkuId() != null
                    ? exchangeMapping.getErpGoodsSkuId() : 0L);
        } else if (existing.getExchangeErpGoodsSkuId() == null || existing.getExchangeErpGoodsSkuId() <= 0) {
            var exchangeMapping = shopGoodsSkuService.selectByPlatformSkuId(shopRefund.getExchangeSkuId(), shopId);
            update.setExchangeErpGoodsSkuId(exchangeMapping != null && exchangeMapping.getErpGoodsSkuId() != null
                    ? exchangeMapping.getErpGoodsSkuId() : 0L);
        }
    }
}
