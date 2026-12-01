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
public class TaoRefundIngress {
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

    public ResultVo<Integer> taoRefundMessage(String refundId,JSONObject refundDetail) {
        log.info("TAO退款消息处理" + refundId);
//        log.info("=====tao refund message===消息处理" + refundId);
//        JSONObject jsonObject = taoApiService.getRefundDetail(Long.parseLong(refundId));
//        if(jsonObject.getInteger("code")!=200 || jsonObject.getJSONObject("data") ==null){
//            log.info("=====tao refund message===没有找到退款单");
//            return ResultVo.error(404,"没有找到退款单");
//        }
//
//        JSONObject refundDetail = jsonObject.getJSONObject("data");
//        log.info("=====tao refund message===退款单:"+JSONObject.toJSONString(refundDetail));
//        List<TaoRefund> refundList = taoRefundMapper.selectList(new LambdaQueryWrapper<TaoRefund>().eq(TaoRefund::getRefundId, refundId));
//        if (refundList == null || refundList.size() == 0) {
//            // 没有找到订单信息
//            log.info("没有找到TAO售后单："+refundId);
//            return ResultVo.error(ResultVoEnum.NotFound, "没有找到TAO售后单：" + refundId);
//        }
//        TaoRefund taoRefund = refundList.get(0);
//        List<TaoOrderItem> taoOrderItems = taoOrderItemMapper.selectList(new LambdaQueryWrapper<TaoOrderItem>().eq(TaoOrderItem::getOid, taoRefund.getOid()));
//        if(taoOrderItems == null || taoOrderItems.size()==0) {
//            log.info("没有找到TAO子订单："+taoRefund.getOid());
//            return ResultVo.error(ResultVoEnum.NotFound, "没有找到TAO子订单：" + taoRefund.getOid());
//        }
        // 查询ERP订单
//        OOrder order = null;
//        OOrderItem orderItem = null;
//        List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, taoRefund.getTid()).eq(OOrder::getShopId, taoRefund.getShopId()));
//        if(oOrders!=null && oOrders.size()>0){
//            order = oOrders.get(0);
//            List<OOrderItem> oOrderItems = orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>().eq(OOrderItem::getOrderId, oOrders.get(0).getId()).eq(OOrderItem::getSubOrderNum, taoRefund.getOid()));
//            if(oOrderItems!=null && oOrderItems.size()>0){
//                orderItem = oOrderItems.get(0);
//            }else{
//                log.info("没有找到TAO子订单erp信息："+taoRefund.getOid());
//                return ResultVo.error(ResultVoEnum.NotFound,"没有找到TAO子订单erp信息："+taoRefund.getOid());
//            }
//        }else{
//            log.info("没有找到TAO订单erp信息："+taoRefund.getOid());
//            return ResultVo.error(ResultVoEnum.NotFound,"没有找到TAO订单erp信息："+taoRefund.getTid());
//        }
        String orderNum = refundDetail.getString("tid");
        Long shopId = refundDetail.getLong("shopId");
        String platformSkuId = refundDetail.getString("skuId");
        List<ORefund> oRefunds = mapper.selectList(new LambdaQueryWrapper<ORefund>().eq(ORefund::getRefundNum, refundId));
        /**
         * 状态（10001待审核 10002等待买家退货 10003等待平台审核 10004待买家处理 10005等待卖家处理 10006等待卖家发货 14000拒绝退款 10011退款关闭 10010退款完成 10020售后成功 10021售后失败 10090退款中 10091换货成功 10092换货失败 10093维修关闭 10094维修成功 ）
         *
         * 新状态：售后状态 0：售后申请 1：售后关闭，2：售后处理中，3：退款中，4： 售后成功
         */
        Integer refundStatus = 0;
        Integer hasProcessing=0;//是否处理0未处理1已处理9无需处理
        String platformStatus = refundDetail.getString("status");
        String platformStatusText = "";
        //退款状态。WAIT_SELLER_AGREE(买家已经申请退款，等待卖家同意) WAIT_BUYER_RETURN_GOODS(卖家已经同意退款，等待买家退货) WAIT_SELLER_CONFIRM_GOODS(买家已经退货，等待卖家确认收货)
        // SELLER_REFUSE_BUYER(卖家拒绝退款) CLOSED(退款关闭) SUCCESS(退款成功)
        if(refundDetail.getString("status").equals("WAIT_SELLER_AGREE")){
            // 10001-待审核
//            status = 10001;
            refundStatus = 0;
            platformStatusText = "买家已经申请退款，等待卖家同意";
        }else if(refundDetail.getString("status").equals("WAIT_BUYER_RETURN_GOODS")){
            // 10002-等待买家退货(待客户反馈)
//            status = 10002;
            refundStatus = 2;
            platformStatusText="卖家已经同意退款，等待买家退货";
        }else if(refundDetail.getString("status").equals("WAIT_SELLER_CONFIRM_GOODS")){
            // 10005-等待卖家确认收货(待收货)
//            status = 10005;
            refundStatus = 2;
            platformStatusText = "买家已经退货，等待卖家确认收货";
        }else if(refundDetail.getString("status").equals("SELLER_REFUSE_BUYER")){
            // 14000-卖家拒绝退款
//            status = 14000;
            refundStatus = 2;
            platformStatusText ="卖家拒绝退款";
        }else if(refundDetail.getString("status").equals("CLOSED")){
            // 10011-退款关闭（取消）
//            status = 10011;
            refundStatus = 1;
            hasProcessing = 9;
            platformStatusText ="退款关闭";
        }else if(refundDetail.getString("status").equals("SUCCESS")){
            // 10010-退款成功（完成）
//            status = 10010;
            refundStatus = 4;
            platformStatusText = "退款成功";
        }
        if (oRefunds == null || oRefunds.isEmpty()) {
            log.info("TAO退款消息处理=======新增：{}",refundId);
            // 新增
            ORefund insert = new ORefund();
            insert.setRefundNum(refundId);
            // (1-售前退款 10-退货 20-换货 30-维修 40-大家电安装 50-大家电移机 60-大家电增值服务 70-上门维修 90-优鲜赔 80-补发商品 100-试用收回 11-仅退款)
            Integer refundType = null;
            // REFUND(仅退款),REFUND_AND_RETURN(退货退款),TMALL_EXCHANGE(天猫换货),TAOBAO_EXCHANGE(淘宝换货),REPAIR(维修),RESHIPPING(补寄),OTHERS(其他)
            if (refundDetail.getString("disputeType").equals("REFUND")) {
                refundType = 11;
            } else if (refundDetail.getString("disputeType").equals("REFUND_AND_RETURN")) {
                refundType = 10;
            } else if (refundDetail.getString("disputeType").equals("TMALL_EXCHANGE") || refundDetail.getString("disputeType").equals("TAOBAO_EXCHANGE")) {
                refundType = 20;
            } else if (refundDetail.getString("disputeType").equals("REPAIR")) {
                refundType = 30;
            } else if (refundDetail.getString("disputeType").equals("RESHIPPING")) {
                refundType = 80;
            } else if (refundDetail.getString("disputeType").equals("OTHERS")) {
                refundType = 0;
            }
            insert.setRefundType(refundType);
            insert.setHasGoodReturn(refundDetail.getInteger("hasGoodReturn"));
            insert.setShopId(refundDetail.getLong("shopId"));
            insert.setShopType(EnumShopType.TAO.getIndex());
            insert.setMerchantId(refundDetail.getLong("merchantId"));
            insert.setOrderNum(refundDetail.getString("tid"));
            insert.setOrderItemNum(refundDetail.getString("oid"));
            insert.setSkuId(refundDetail.getString("skuId"));
            // 查找skuId绑定的商品库关系
            var shopGoodsSkuMapping = shopGoodsSkuService.selectByPlatformSkuId(platformSkuId, shopId);
            if (shopGoodsSkuMapping != null) {
                insert.setGoodsId(shopGoodsSkuMapping.getErpGoodsId());
                insert.setGoodsSkuId(shopGoodsSkuMapping.getErpGoodsSkuId());
            } else {
                insert.setGoodsId(0L);
                insert.setGoodsSkuId(0L);
            }
//            insert.setGoodsId(refundDetail.getLong("erpGoodsId"));
//            insert.setGoodsSkuId(refundDetail.getLong("erpGoodsSkuId"));
            insert.setSkuNum(refundDetail.getString("outerId"));
            insert.setGoodsName(refundDetail.getString("title"));
            insert.setGoodsSku(refundDetail.getString("sku"));
//            insert.setGoodsImage(refundDetail.getString("oGoodsSkuId"));
            insert.setQuantity(refundDetail.getInteger("num"));
            insert.setShippingStatus(refundDetail.getInteger("shippingStatus"));
            insert.setStatus(refundStatus);
            insert.setHasProcessing(hasProcessing);
            insert.setPlatformStatus(platformStatus);
            insert.setPlatformStatusText(platformStatusText);
            insert.setErpStatus(0);
            insert.setRefundFee(refundDetail.getDouble("refundFee"));
            insert.setOrderAmount(refundDetail.getDouble("totalFee"));
            insert.setRefundReason(refundDetail.getString("reason"));
            insert.setRemark(refundDetail.getString("desc1"));
//            insert.setContactperson(taoRefund.getCustomerName());
//            insert.setMobile(taoRefund.getCustomerTel());
//            insert.setAddress(taoRefund.getPickwareAddress());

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
        } else {
            log.info("TAO退款消息处理=======修改：{}",refundId);
            // 修改
            ORefund update = new ORefund();
            update.setId(oRefunds.get(0).getId());
            update.setHasGoodReturn(refundDetail.getInteger("hasGoodReturn"));
//            Integer status= null;
//            //退款状态。WAIT_SELLER_AGREE(买家已经申请退款，等待卖家同意) WAIT_BUYER_RETURN_GOODS(卖家已经同意退款，等待买家退货) WAIT_SELLER_CONFIRM_GOODS(买家已经退货，等待卖家确认收货)
//            // SELLER_REFUSE_BUYER(卖家拒绝退款) CLOSED(退款关闭) SUCCESS(退款成功)
//            if(taoRefund.getStatus().equals("WAIT_SELLER_AGREE")){
//                // 10001-待审核
//                status = 10001;
//            }else if(taoRefund.getStatus().equals("WAIT_BUYER_RETURN_GOODS")){
//                // 10002-等待买家退货(待客户反馈)
//                status = 10002;
//            }else if(taoRefund.getStatus().equals("WAIT_SELLER_CONFIRM_GOODS")){
//                // 10005-等待卖家确认收货(待收货)
//                status = 10005;
//            }else if(taoRefund.getStatus().equals("SELLER_REFUSE_BUYER")){
//                // 14000-卖家拒绝退款
//                status = 14000;
//            }else if(taoRefund.getStatus().equals("CLOSED")){
//                // 10011-退款关闭（取消）
//                status = 10011;
//            }else if(taoRefund.getStatus().equals("SUCCESS")){
//                // 10010-退款成功（完成）
//                status = 10010;
//            }
            update.setOrderNum(refundDetail.getString("tid"));
            update.setOrderItemNum(refundDetail.getString("oid"));
            update.setSkuId(refundDetail.getString("skuId"));

            // 查找skuId绑定的商品库关系
            var shopGoodsSkuMapping = shopGoodsSkuService.selectByPlatformSkuId(platformSkuId, shopId);
            if (shopGoodsSkuMapping != null) {
                update.setGoodsId(shopGoodsSkuMapping.getErpGoodsId());
                update.setGoodsSkuId(shopGoodsSkuMapping.getErpGoodsSkuId());
            } else {
                update.setGoodsId(0L);
                update.setGoodsSkuId(0L);
            }
//            update.setGoodsId(refundDetail.getLong("erpGoodsId"));
//            update.setGoodsSkuId(refundDetail.getLong("erpGoodsSkuId"));
            update.setSkuNum(refundDetail.getString("outerId"));
            update.setRefundFee(refundDetail.getDouble("refundFee"));
            update.setOrderAmount(refundDetail.getDouble("totalFee"));
            update.setShippingStatus(refundDetail.getInteger("shippingStatus"));
            update.setStatus(refundStatus);
            if(oRefunds.get(0).getHasProcessing().intValue() ==0) update.setHasProcessing(hasProcessing);
            update.setPlatformStatus(platformStatus);
            update.setPlatformStatusText(platformStatusText);
            update.setUpdateTime(LocalDateTime.now());
            update.setUpdateBy("REFUND_MESSAGE");
            mapper.updateById(update);
        }
        // 更新主订单状态
        List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, orderNum).eq(OOrder::getShopId, shopId).eq(OOrder::getShopType, EnumShopType.TAO.getIndex()));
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
        log.info("==========tao退款同步成功=======");
        return ResultVo.success();
    }
}