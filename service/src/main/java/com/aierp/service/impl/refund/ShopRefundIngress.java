package com.aierp.service.impl.refund;

import com.aierp.common.*;
import com.aierp.enums.EnumOOrderStatus;
import com.aierp.enums.EnumShipType;
import com.aierp.mapper.*;
import com.aierp.model.entity.*;
import com.aierp.model.request.SaleOrderAfterAddRequest;
import com.aierp.model.entity.ErpSupplier;
import com.aierp.model.bo.RefundProcessingBo;
import com.aierp.model.bo.RefundSearchBo;
import com.aierp.service.ORefundService;
import com.aierp.service.ShopGoodsSkuService;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.util.DateUtils;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.aierp.enums.EnumShopType;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.util.StringUtils;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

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

    public ResultVo<Long> shopRefundMessage(Long shopRefundId) {
//        log.info("============处理店铺售后通知=============");
        ShopRefund shopRefund = shopRefundMapper.selectById(shopRefundId);
        String orderNum = shopRefund.getOrderId();
        Long shopId = shopRefund.getShopId();
        if(shopRefund!=null){
            // 售后状态转换
            Integer hasProcessing = 0;//是否处理0未处理1已处理9无需处理
            //售后状态 0：售后申请 1：售后关闭，2：售后处理中，3：退款中，4： 售后成功
            if(shopRefund.getStatus().intValue()==1){
                hasProcessing = 9;
            }
            // 数据库唯一索引检查
            String refundNum = shopRefund.getAfterId();
            String skuId = shopRefund.getSkuId();
//            Long shopId = shopRefund.getShopId();

            // 使用 SELECT FOR UPDATE 锁定记录
            List<ORefund> oRefunds = mapper.selectList(new LambdaQueryWrapper<ORefund>()
                    .eq(ORefund::getRefundNum, refundNum)
                    .eq(ORefund::getSkuId, skuId)
                    .eq(ORefund::getShopId, shopId)
                    .last("FOR UPDATE") // 行级锁
            );

//            List<ORefund> oRefunds = mapper.selectList(new LambdaQueryWrapper<ORefund>()
//                    .eq(ORefund::getRefundNum, shopRefund.getAfterId())
//                            .eq(ORefund::getSkuId, shopRefund.getSkuId())
//                    .eq(ORefund::getShopId, shopRefund.getShopId())
//            );
//            log.info("=====售后消息：AfterId:{}，SkuId:{}",shopRefund.getAfterId(),shopRefund.getSkuId());
//            log.info("=====售后消息：{}",JSONObject.toJSONString(shopRefund));
//            log.info("=======售后消息，查找到售后库：{}",JSONObject.toJSONString(oRefunds));
            if (oRefunds == null || oRefunds.isEmpty()) {
                // 新增
                ORefund insert = new ORefund();
                insert.setShopId(shopRefund.getShopId());
                insert.setShopType(shopRefund.getShopType());
                insert.setMerchantId(shopRefund.getMerchantId());
                insert.setRefundNum(shopRefund.getAfterId());
                insert.setOrderNum(shopRefund.getOrderId());
                insert.setOrderItemNum(shopRefund.getSubOrderId());
                insert.setRefundType(shopRefund.getType());
                //售后类型。(1-售前退款(取消订单) 10-退货 20-换货 30-维修 40-上门服务 80-补发商品 90-补款 91-返现 11-仅退款)
                if (shopRefund.getType().intValue() == 20 || shopRefund.getType().intValue() == 10) {
                    insert.setHasGoodReturn(1);
                } else {
                    insert.setHasGoodReturn(0);
                }
                Double a = shopRefund.getOrderAmount().doubleValue() / 100;
                insert.setOrderAmount(a);
                BigDecimal refundAmount = new BigDecimal(shopRefund.getRefundAmount()).divide(new BigDecimal(100));
                insert.setRefundFee(refundAmount.doubleValue());
                insert.setRefundReason(shopRefund.getReason());
                insert.setRemark(shopRefund.getRemark());
                insert.setSkuId(shopRefund.getSkuId());
                // 查找skuId绑定的商品库关系
                var shopGoodsSkuMapping = shopGoodsSkuService.selectByPlatformSkuId(shopRefund.getSkuId(), shopRefund.getShopId());
                if (shopGoodsSkuMapping != null) {
                    insert.setGoodsId(shopGoodsSkuMapping.getErpGoodsId());
                    insert.setGoodsSkuId(shopGoodsSkuMapping.getErpGoodsSkuId());
                } else {
                    insert.setGoodsId(0L);
                    insert.setGoodsSkuId(0L);
                }
                insert.setSkuNum(shopRefund.getOuterId());
                insert.setGoodsName(shopRefund.getGoodsName());
                insert.setGoodsImage(shopRefund.getGoodsImage());
                insert.setGoodsSku("");
                insert.setQuantity(shopRefund.getCount());
                insert.setShippingStatus(shopRefund.getOrderShipStatus());
                insert.setPlatformStatus(shopRefund.getStatusCode());
                insert.setPlatformStatusText(shopRefund.getStatusName());
                insert.setReturnLogisticsCompany(shopRefund.getReturnDeliveryName());
                insert.setReturnLogisticsCode(shopRefund.getReturnWaybillId());
                //状态（
                // 10001待审核 10002等待买家退货 10003等待平台审核 10004待买家处理 10005等待卖家处理 10006等待卖家发货
                // 14000拒绝退款 10011退款关闭 10010退款完成 10020售后成功 10021售后失败
                // 10090退款中 10091换货成功 10092换货失败 10093维修关闭 10094维修成功 ）

                // 售后状态 0：售后申请 1：售后关闭，2：售后处理中，3：退款中，4： 售后成功

                insert.setStatus(shopRefund.getStatus());
                insert.setErpPushStatus(0);
                insert.setErpStatus(0);
                insert.setHasProcessing(hasProcessing);
                insert.setRemark("");
                if(StringUtils.hasText(shopRefund.getExchangeSkuId())){
                    insert.setExchangeSkuId(shopRefund.getExchangeSkuId());
                    insert.setExchangeGoodsName(shopRefund.getExchangeGoodsName());
                    insert.setExchangeGoodsPrice(shopRefund.getExchangeGoodsPrice());
                    insert.setExchangeGoodsNum(shopRefund.getExchangeGoodsNum());
                    // 查找要换货的商品库sku
                    var exchangeSkuMapping = shopGoodsSkuService.selectByPlatformSkuId(shopRefund.getExchangeSkuId(), shopRefund.getShopId());
                    if (exchangeSkuMapping != null) {
                        insert.setExchangeErpGoodsSkuId(exchangeSkuMapping.getErpGoodsSkuId());
                    } else {
                        insert.setExchangeErpGoodsSkuId(0L);
                    }
                }else{
                    insert.setExchangeErpGoodsSkuId(0L);
                }
                insert.setExchangeErpOrderId(0L);
                insert.setCreateTime(LocalDateTime.now());
                insert.setCreateBy("REFUND_MESSAGE");
                mapper.insert(insert);

                //更新子订单状态
                List<OOrderItem> oOrderItems = orderItemMapper.selectList(
                        new LambdaQueryWrapper<OOrderItem>()
                                .eq(OOrderItem::getSubOrderNum, insert.getOrderItemNum())
                );
                if(oOrderItems!=null && oOrderItems.size()>0){
                    for (OOrderItem oOrderItem : oOrderItems) {
                        // 更新订单库子订单状态
                        OOrderItem itemUpdate = new OOrderItem();
                        itemUpdate.setRefundStatus(2);
                        itemUpdate.setUpdateBy("退款消息");
                        itemUpdate.setUpdateTime(LocalDateTime.now());
                        itemUpdate.setId(oOrderItem.getId());
                        orderItemMapper.updateById(itemUpdate);
                        // 更新发货子订单状态
                        List<OOrderStockingItem> oOrderStockingItems = orderStockingItemMapper.selectList(new LambdaQueryWrapper<OOrderStockingItem>().eq(OOrderStockingItem::getOOrderItemId, oOrderItem.getId()));
                        if(oOrderStockingItems!=null && oOrderStockingItems.size()>0){
                            for (OOrderStockingItem oOrderStockingItem : oOrderStockingItems) {
                                OOrderStockingItem stockingItem = new OOrderStockingItem();
                                stockingItem.setId(oOrderStockingItem.getId());
                                stockingItem.setRefundStatus(2);
                                stockingItem.setUpdateTime(LocalDateTime.now());
                                stockingItem.setUpdateBy("退款消息");
                                orderStockingItemMapper.updateById(stockingItem);
                            }
                        }
                    }
                }
                log.info("=====售后消息，新增成功");
            } else {
                // 修改
                ORefund update = new ORefund();
                update.setId(oRefunds.get(0).getId());
                update.setRefundType(shopRefund.getType());
                //售后类型。(1-售前退款(取消订单) 10-退货 20-换货 30-维修 40-上门服务 80-补发商品 90-补款 91-返现 11-仅退款)
                if (shopRefund.getType().intValue() == 20 || shopRefund.getType().intValue() == 10) {
                    update.setHasGoodReturn(1);
                } else {
                    update.setHasGoodReturn(0);
                }
                // 查找skuId绑定的商品库关系
                var shopGoodsSkuMapping = shopGoodsSkuService.selectByPlatformSkuId(shopRefund.getSkuId(), shopRefund.getShopId());
                if (shopGoodsSkuMapping != null) {
                    update.setGoodsId(shopGoodsSkuMapping.getErpGoodsId());
                    update.setGoodsSkuId(shopGoodsSkuMapping.getErpGoodsSkuId());
                } else {
                    update.setGoodsId(0L);
                    update.setGoodsSkuId(0L);
                }
                update.setShippingStatus(shopRefund.getOrderShipStatus());
                update.setStatus(shopRefund.getStatus());
                if(oRefunds.get(0).getHasProcessing().intValue()==0) {
                    update.setHasProcessing(hasProcessing);
                }
                update.setPlatformStatus(shopRefund.getStatusCode());
                update.setPlatformStatusText(shopRefund.getStatusName());
                update.setReturnLogisticsCompany(shopRefund.getReturnDeliveryName());
                update.setReturnLogisticsCode(shopRefund.getReturnWaybillId());
                BigDecimal refundAmount = new BigDecimal(shopRefund.getRefundAmount()).divide(new BigDecimal(100));
                update.setRefundFee(refundAmount.doubleValue());
                update.setRemark(shopRefund.getRemark());
                update.setRefundReason(shopRefund.getReason());
                update.setUpdateTime(LocalDateTime.now());
                update.setUpdateBy("REFUND_MESSAGE");
                if(StringUtils.hasText(shopRefund.getExchangeSkuId())) {
                    if(shopRefund.getExchangeSkuId().equals(oRefunds.get(0).getExchangeSkuId())) {
                        // 换货数据没有改变
                        if (oRefunds.get(0).getExchangeErpGoodsSkuId() == null || oRefunds.get(0).getExchangeErpGoodsSkuId().longValue() <= 0) {
                            if (StringUtils.hasText(shopRefund.getExchangeSkuId())) {
                                // 查找要换货的商品库sku
                                var exchangeSkuMapping = shopGoodsSkuService.selectByPlatformSkuId(shopRefund.getExchangeSkuId(), shopRefund.getShopId());
                                if (exchangeSkuMapping != null) {
                                    update.setExchangeErpGoodsSkuId(exchangeSkuMapping.getErpGoodsSkuId());
                                } else {
                                    update.setExchangeErpGoodsSkuId(0L);
                                }
                            } else {
                                update.setExchangeErpGoodsSkuId(0L);
                            }
                        }
                    }else{
                        // 换货数据变了
                        update.setExchangeSkuId(shopRefund.getExchangeSkuId());
                        update.setExchangeGoodsName(shopRefund.getExchangeGoodsName());
                        update.setExchangeGoodsPrice(shopRefund.getExchangeGoodsPrice());
                        update.setExchangeGoodsNum(shopRefund.getExchangeGoodsNum());
                        // 查找要换货的商品库sku
                        var exchangeSkuMapping = shopGoodsSkuService.selectByPlatformSkuId(shopRefund.getExchangeSkuId(), shopRefund.getShopId());

                        if (exchangeSkuMapping != null) {
                            update.setExchangeErpGoodsSkuId(exchangeSkuMapping.getErpGoodsSkuId());
                        } else {
                            update.setExchangeErpGoodsSkuId(0L);
                        }
                    }
                }
                mapper.updateById(update);
                log.info("======售后消息，新增成功");
            }

            // 更新主订单状态
            List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, orderNum).eq(OOrder::getShopId, shopId));
            if(oOrders!=null && oOrders.size()>0){
                for (OOrder oOrder : oOrders) {
                    // 查询子订单是否全部退款
                    List<OOrderItem> oOrderItems = orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>()
                            .eq(OOrderItem::getOrderId, oOrder.getId())
                            .eq(OOrderItem::getRefundStatus, 1)
                    );
                    // 找出没有退款的子订单，如果没有，那么把主订单直接更新成取消状态
                    if (oOrderItems == null || oOrderItems.isEmpty()) {
                        OOrder orderUpdate = new OOrder();
                        orderUpdate.setId(oOrder.getId());
                        orderUpdate.setOrderStatus(11);
                        orderUpdate.setCancelReason("子订单全部退款");
                        orderUpdate.setUpdateBy("子订单全部退款");
                        orderUpdate.setUpdateTime(LocalDateTime.now());
                        orderMapper.updateById(orderUpdate);
                    }

                    // 查找发货订单
                    List<OOrderStocking> oOrderStockings = orderStockingMapper.selectList(new LambdaQueryWrapper<OOrderStocking>().eq(OOrderStocking::getOOrderId, oOrder.getId()));
                    if(oOrderStockings!=null && oOrderStockings.size()>0){
                        for (OOrderStocking oOrderStocking : oOrderStockings) {
                            // 查找发货子订单是否全部退款
                            List<OOrderStockingItem> shipOrderItemList = orderStockingItemMapper.selectList(
                                    new LambdaQueryWrapper<OOrderStockingItem>()
                                            .eq(OOrderStockingItem::getShipOrderId, oOrderStocking.getId())
                                            .eq(OOrderStockingItem::getRefundStatus, 1)
                            );
                            // 找出没有退款的子订单，如果没有，那么把主订单直接更新成取消状态
                            if (shipOrderItemList == null || shipOrderItemList.isEmpty()) {
                                OOrderStocking updateShip = new OOrderStocking();
                                updateShip.setId(oOrderStocking.getId());
                                updateShip.setOrderStatus(11);
                                updateShip.setUpdateBy("子订单全部退款");
                                updateShip.setUpdateTime(LocalDateTime.now());
                                orderStockingMapper.updateById(updateShip);
                            }
                        }
                    }
                }
            }
            log.info("==========shopOrder退款同步成功=======");

        }else{
            log.error("店铺售后不存在");
        }
        return ResultVo.success();
    }
}