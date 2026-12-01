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
public class DouRefundIngress {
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

    public ResultVo<Integer> douRefundMessage(String refundId,JSONObject refundDetail) {
        log.info("DOU退款消息处理" + refundId);
//        JSONObject jsonObject = douApiService.getRefundDetail(refundId);
//        if(jsonObject.getInteger("code")!=200 || jsonObject.getJSONObject("data") ==null){
//            log.info("=====dou refund message===没有找到退款单");
//            return ResultVo.error(404,"没有找到退款单");
//        }
//
//        JSONObject refundDetail = jsonObject.getJSONObject("data");
//        log.info("=====dou refund message===退款单:"+JSONObject.toJSONString(refundDetail));

//        List<DouRefund> refundList = douRefundMapper.selectList(new LambdaQueryWrapper<DouRefund>().eq(DouRefund::getAftersaleId, refundId));
//        if (refundList == null || refundList.size() == 0) {
//            // 没有找到订单信息
//            log.info("没有找到DOU售后单："+refundId);
//            return ResultVo.error(ResultVoEnum.NotFound, "没有找到DOU售后单：" + refundId);
//        }
//        DouRefund originRefund = refundList.get(0);

        // 查询ERP订单
//        OOrder order = null;
//        OOrderItem orderItem = null;
//        List<OOrder> oOrders = orderMapper.selectList(
//                new LambdaQueryWrapper<OOrder>()
//                        .eq(OOrder::getOrderNum, originRefund.getRelatedId())
//                        .eq(OOrder::getShopId, originRefund.getShopId()));
//
//        if(oOrders!=null && oOrders.size()>0){
//            order = oOrders.get(0);
//            List<OOrderItem> oOrderItems = orderItemMapper.selectList(
//                    new LambdaQueryWrapper<OOrderItem>()
//                            .eq(OOrderItem::getOrderId, oOrders.get(0).getId())
//                            .eq(OOrderItem::getSubOrderNum, originRefund.getOrderSkuOrderId())
//            );
//            if(oOrderItems!=null && oOrderItems.size()>0){
//                orderItem = oOrderItems.get(0);
//            }else{
//                log.info("没有找到DOU子订单erp信息："+ originRefund.getAftersaleId());
//                return ResultVo.error(ResultVoEnum.NotFound,"没有找到DOU子订单erp信息："+originRefund.getAftersaleId());
//            }
//        }else{
//            log.info("没有找到DOU订单erp信息："+originRefund.getAftersaleId());
//            return ResultVo.error(ResultVoEnum.NotFound,"没有找到DOU订单erp信息："+originRefund.getAftersaleId());
//        }
        String orderNum = refundDetail.getString("relatedId");
        Long shopId = refundDetail.getLong("shopId");
        String platformSkuId = refundDetail.getString("skuId");
        //退款状态O_Refund
        // 状态（10001待审核 10002等待买家退货 10003等待平台审核 10004待买家处理 10005等待卖家处理 10006等待卖家发货 14000拒绝退款 10011退款关闭 10010退款完成 10020售后成功 10021售后失败 10090退款中 10091换货成功 10092换货失败 10093维修关闭 10094维修成功 ）
        Integer platformStatus = refundDetail.getInteger("aftersaleStatus");
        String platformStatusText = "";

        /**
         * 状态（10001待审核 10002等待买家退货 10003等待平台审核 10004待买家处理 10005等待卖家处理 10006等待卖家发货 14000拒绝退款 10011退款关闭 10010退款完成 10020售后成功 10021售后失败 10090退款中 10091换货成功 10092换货失败 10093维修关闭 10094维修成功 ）
         *
         * 新状态：售后状态 0：售后申请 1：售后关闭，2：售后处理中，3：退款中，4： 售后成功
         */
        Integer refundStatus = 0;
        Integer hasProcessing=0;//是否处理0未处理1已处理9无需处理

        //DOU退款状态。3-换货待买家收货；6-待商家同意；7-待买家退货；8-待商家发货；11-待商家二次同意；12-售后成功；14-换货成功；27-商家一次拒绝；28-售后失败；29-商家二次拒绝；

        if(platformStatus==3){
            // 10004待买家处理
//            status = 10004;
            refundStatus = 2;
            platformStatusText = "换货待买家收货";
        }else if(platformStatus==6||platformStatus==11){
            // 10005等待卖家处理
//            status = 10005;
            refundStatus = 2;
            if(platformStatus == 6) platformStatusText="待商家同意";
            if(platformStatus == 11) platformStatusText="待商家二次同意";
        }else if(platformStatus==7){
            // 10002等待买家退货
//            status = 10002;
            refundStatus = 2;
            platformStatusText = "待买家退货";
        }else if(platformStatus==8){
            // 10006等待卖家发货
//            status = 10006;
            refundStatus = 2;
            platformStatusText = "待商家发货";
        }else if(platformStatus==12){
            // 10020售后成功
//            status = 10020;
            refundStatus = 4;
            platformStatusText  = "售后成功";
        }else if(platformStatus==14){
            // 10091换货成功
//            status = 10091;
            refundStatus = 4;
            platformStatusText = "换货成功";
        }else if(platformStatus==28){
            // 10021售后失败
//            status = 10021;
            refundStatus = 2;
            platformStatusText="售后失败";
        }else if(platformStatus==27||platformStatus==29){
            // 14000拒绝退款
//            status = 14000;
            refundStatus = 2;
            if(platformStatus==27) platformStatusText="商家一次拒绝";
            if(platformStatus==29) platformStatusText="商家二次拒绝";
        }
        // O_Refund(类型(1-售前退款 10-退货 20-换货 30-维修 40-大家电安装 50-大家电移机 60-大家电增值服务 70-上门维修 90-优鲜赔 80-补发商品 100-试用收回 11-仅退款))
        Integer refundType = null;
        Integer hasGoodReturn = 0;
        // dou_refund售后类型；0-退货退款；1-已发货仅退款；2-未发货仅退款；3-换货；6-价保；7-补寄；8-维修
        if (refundDetail.getInteger("aftersaleType")==0) {
            refundType = 10;
            if(refundDetail.getInteger("gotPkg")==1) {
                hasGoodReturn = 1;
            }
        } else if (refundDetail.getInteger("aftersaleType")==1) {
            refundType = 11;
            if(refundDetail.getInteger("gotPkg")==1) {
                hasGoodReturn = 1;
            }
        } else if (refundDetail.getInteger("aftersaleType")==2) {
            refundType = 1;
        } else if (refundDetail.getInteger("aftersaleType")==3) {
            refundType = 20;
            hasGoodReturn = 1;
        } else if (refundDetail.getInteger("aftersaleType")==7) {
            refundType = 80;
        } else if (refundDetail.getInteger("aftersaleType")==8) {
            refundType = 30;
        }else if (refundDetail.getInteger("aftersaleType")==6) {
            refundType = 0;
        }
        List<ORefund> oRefunds = mapper.selectList(new LambdaQueryWrapper<ORefund>().eq(ORefund::getRefundNum, refundId));
        if (oRefunds == null || oRefunds.isEmpty()) {
            // 新增
            ORefund insert = new ORefund();
            insert.setRefundNum(refundId);
            insert.setRefundType(refundType);
            insert.setHasGoodReturn(hasGoodReturn);
            insert.setShopId(refundDetail.getLong("shopId"));
            insert.setShopType(EnumShopType.DOU.getIndex());
            insert.setMerchantId(refundDetail.getLong("merchantId"));
            insert.setOrderNum(refundDetail.getString("relatedId"));
            insert.setOrderItemNum(refundDetail.getString("orderSkuOrderId"));
            insert.setSkuId(refundDetail.getString("skuId"));

//            insert.setGoodsId(refundDetail.getLong("erpGoodsId"));
//            insert.setGoodsSkuId(refundDetail.getLong("erpGoodsSkuId"));
            // 查找skuId绑定的商品库关系
            var shopGoodsSkuMapping = shopGoodsSkuService.selectByPlatformSkuId(platformSkuId, shopId);
            if (shopGoodsSkuMapping != null) {
                insert.setGoodsId(shopGoodsSkuMapping.getErpGoodsId());
                insert.setGoodsSkuId(shopGoodsSkuMapping.getErpGoodsSkuId());
            } else {
                insert.setGoodsId(0L);
                insert.setGoodsSkuId(0L);
            }
            insert.setSkuNum(refundDetail.getString("outSkuId"));
            insert.setGoodsName(refundDetail.getString("orderProductName"));
            insert.setGoodsSku(refundDetail.getString("orderSkuSpec"));
            insert.setGoodsImage(refundDetail.getString("orderProductImage"));
            insert.setQuantity(refundDetail.getInteger("aftersaleNum"));
            insert.setErpStatus(0);
            insert.setShippingStatus(refundDetail.getInteger("shippingStatus"));
            insert.setStatus(refundStatus);
            insert.setHasProcessing(hasProcessing);
            insert.setPlatformStatus(platformStatus+"");
            insert.setPlatformStatusText(platformStatusText);
            insert.setRefundFee(refundDetail.getDouble("refundAmount")/100);
            insert.setRefundReason("");
            insert.setRemark("");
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
            // 修改
            ORefund update = new ORefund();
            update.setId(oRefunds.get(0).getId());
            update.setRefundType(refundType);
            update.setHasGoodReturn(hasGoodReturn);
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
            update.setShippingStatus(refundDetail.getInteger("shippingStatus"));
            update.setStatus(refundStatus);
            if(oRefunds.get(0).getHasProcessing().intValue() ==0) update.setHasProcessing(hasProcessing);
            update.setPlatformStatus(platformStatus+"");
            update.setPlatformStatusText(platformStatusText);
            update.setUpdateTime(LocalDateTime.now());
            update.setUpdateBy("REFUND_MESSAGE");
            mapper.updateById(update);
        }
        // 更新主订单状态
        List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, orderNum).eq(OOrder::getShopId, shopId).eq(OOrder::getShopType, EnumShopType.DOU.getIndex()));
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
        log.info("==========dou退款同步成功=======");
        return ResultVo.success();
    }
}