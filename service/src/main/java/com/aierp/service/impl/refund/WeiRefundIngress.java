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
public class WeiRefundIngress {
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

    public ResultVo<Integer> weiRefundMessage(String refundId,JSONObject refundDetail) {
        log.info("WEI退款消息处理" + refundId);
//        JSONObject jsonObject = weiApiService.getRefundDetail(refundId);
//        if (jsonObject.getInteger("code") != 200 || jsonObject.getJSONObject("data") == null) {
//            log.info("=====wei refund message===没有找到退款单");
//            return ResultVo.error(404, "没有找到退款单");
//        }
//
//        JSONObject refundDetail = jsonObject.getJSONObject("data");
//        log.info("=====wei refund message===退款单:" + JSONObject.toJSONString(refundDetail));
        String orderNum = refundDetail.getString("orderId");
        Long shopId = refundDetail.getLong("shopId");
        String platformSkuId = refundDetail.getString("skuId");
        String platformStatus = refundDetail.getString("status");
        String platformStatusText = "";
        String type = refundDetail.getString("type");

        /**
         * 状态（10001待审核 10002等待买家退货 10003等待平台审核 10004待买家处理 10005等待卖家处理 10006等待卖家发货 14000拒绝退款 10011退款关闭 10010退款完成 10020售后成功 10021售后失败 10090退款中 10091换货成功 10092换货失败 10093维修关闭 10094维修成功 ）
         *
         * 新状态：售后状态 0：售后申请 1：售后关闭，2：售后处理中，3：退款中，4： 售后成功
         */
        Integer refundStatus = 0;
        Integer hasProcessing=0;//是否处理0未处理1已处理9无需处理

        Integer refundType = null;
        Integer hasGoodReturn = 0;
        if(platformStatus.equals("USER_CANCELD")||platformStatus.equals("RETURN_CLOSED")||platformStatus.equals("MERCHANT_REFUND_RETRY_FAIL")||platformStatus.equals("MERCHANT_FAIL")){
            //RETURN_CLOSED	退货退款关闭
            //USER_CANCELD	用户取消申请
            //MERCHANT_REFUND_RETRY_FAIL	商家打款失败，客服关闭售后
            //MERCHANT_FAIL	售后关闭
//            refundStatus =10011;
            refundStatus = 1;
            hasProcessing = 9;
            if (platformStatus.equals("USER_CANCELD")) platformStatusText="用户取消申请";
            else if (platformStatus.equals("RETURN_CLOSED")) platformStatusText="退货退款关闭";
            else if (platformStatus.equals("MERCHANT_REFUND_RETRY_FAIL")) platformStatusText="商家打款失败，客服关闭售后";
            else if (platformStatus.equals("MERCHANT_FAIL")) platformStatusText="售后关闭";

        } else if (platformStatus.equals("MERCHANT_REFUND_SUCCESS")||platformStatus.equals("MERCHANT_RETURN_SUCCESS")) {
            //MERCHANT_REFUND_SUCCESS	退款完成
            //MERCHANT_RETURN_SUCCESS	退货退款完成
//            refundStatus =10010;
            refundStatus = 4;
            if (platformStatus.equals("MERCHANT_REFUND_SUCCESS")) platformStatusText="退款完成";
            else if (platformStatus.equals("MERCHANT_RETURN_SUCCESS")) platformStatusText="退货退款完成";

        } else if (platformStatus.equals("MERCHANT_EXCHANGE_SUCCESS")) {
            //MERCHANT_EXCHANGE_SUCCESS	换货完成
//            refundStatus =10091;
            refundStatus = 4;
            platformStatusText="换货完成";
        }else if (platformStatus.equals("MERCHANT_REJECT_RETURN")||platformStatus.equals("MERCHANT_REJECT_REFUND")||platformStatus.equals("MERCHANT_OVERDUE_REFUND")||platformStatus.equals("MERCHANT_REJECT_EXCHANGE")||platformStatus.equals("MERCHANT_REJECT_RESHIP")) {
            //MERCHANT_REJECT_REFUND	商家拒绝退款
            //MERCHANT_REJECT_RETURN	商家拒绝退货退款
            //MERCHANT_OVERDUE_REFUND	商家逾期未退款
            //MERCHANT_REJECT_EXCHANGE	商家拒绝换货
            //MERCHANT_REJECT_RESHIP	商家拒绝发货
//            refundStatus =14000;
            refundStatus = 2;
            if (platformStatus.equals("MERCHANT_REJECT_REFUND")) platformStatusText="商家拒绝退款";
            else if (platformStatus.equals("MERCHANT_REJECT_RETURN")) platformStatusText="商家拒绝退货退款";
            else if (platformStatus.equals("MERCHANT_OVERDUE_REFUND")) platformStatusText="商家逾期未退款";
            else if (platformStatus.equals("MERCHANT_REJECT_EXCHANGE")) platformStatusText="商家拒绝换货";
            else if (platformStatus.equals("MERCHANT_REJECT_RESHIP")) platformStatusText="商家拒绝发货";

        }else if (platformStatus.equals("USER_WAIT_RETURN")) {
            //USER_WAIT_RETURN	待买家退货
//            refundStatus =10002;
            refundStatus = 2;
            platformStatusText="待买家退货";
        }else if (platformStatus.equals("USER_WAIT_RECEIPT")||platformStatus.equals("USER_WAIT_CONFIRM")||platformStatus.equals("USER_WAIT_CONFIRM_UPDATE")||platformStatus.equals("USER_WAIT_HANDLE_MERCHANT_AFTER_SALE")) {
            //USER_WAIT_RECEIPT	待用户收货
            //USER_WAIT_CONFIRM	待用户确认
            //USER_WAIT_CONFIRM_UPDATE	待用户处理商家协商
            //USER_WAIT_HANDLE_MERCHANT_AFTER_SALE	待用户处理商家代发起的售后申请
//            refundStatus =10004;
            refundStatus = 2;
            if (platformStatus.equals("USER_WAIT_RECEIPT")) platformStatusText="待用户收货";
            else if (platformStatus.equals("USER_WAIT_CONFIRM")) platformStatusText="待用户确认";
            else if (platformStatus.equals("USER_WAIT_CONFIRM_UPDATE")) platformStatusText="待用户处理商家协商";
            else if (platformStatus.equals("USER_WAIT_HANDLE_MERCHANT_AFTER_SALE")) platformStatusText="待用户处理商家代发起的售后申请";

        }else if (platformStatus.equals("MERCHANT_PROCESSING")||platformStatus.equals("MERCHANT_WAIT_RECEIPT")||platformStatus.equals("WAIT_PACKAGE_INTERCEPT")) {
            //MERCHANT_PROCESSING	商家受理中
            //MERCHANT_WAIT_RECEIPT	待商家收货
            //WAIT_PACKAGE_INTERCEPT	物流线上拦截中
            refundStatus = 2;
//            refundStatus =10005;
            if (platformStatus.equals("MERCHANT_PROCESSING")) platformStatusText="商家受理中";
            else if (platformStatus.equals("MERCHANT_WAIT_RECEIPT")) platformStatusText="待商家收货";
            else if (platformStatus.equals("WAIT_PACKAGE_INTERCEPT")) platformStatusText="物流线上拦截中";

        }else if (platformStatus.equals("PLATFORM_REFUNDING")||platformStatus.equals("PLATFORM_REFUND_FAIL")) {

            //PLATFORM_REFUNDING	平台退款中
            //PLATFORM_REFUND_FAIL	平台退款失败

            refundStatus = 2;
//            refundStatus = 10090;
            if (platformStatus.equals("PLATFORM_REFUNDING")) platformStatusText = "平台退款中";
            else if (platformStatus.equals("PLATFORM_REFUND_FAIL")) platformStatusText = "平台退款失败";
        }
        //类型(1-售前退款 10-退货 20-换货 30-维修 40-大家电安装 50-大家电移机 60-大家电增值服务 70-上门维修 90-优鲜赔 80-补发商品 100-试用收回 11-仅退款)
        if (type.equals("REFUND")){
            refundType = 11;
            hasGoodReturn =0;
        }else if (type.equals("RETURN")){
            refundType = 10;
            hasGoodReturn =1;
        } else if (type.equals("EXCHANGE")) {
            refundType = 20;
            hasGoodReturn =1;
        }
        List<ORefund> oRefunds = mapper.selectList(new LambdaQueryWrapper<ORefund>().eq(ORefund::getRefundNum, refundId));
        if (oRefunds == null || oRefunds.isEmpty()) {
            // 新增
            ORefund insert = new ORefund();
            insert.setRefundNum(refundId);
            insert.setRefundType(refundType);
            insert.setHasGoodReturn(hasGoodReturn);
            insert.setShopId(refundDetail.getLong("shopId"));
            insert.setShopType(EnumShopType.WEI.getIndex());
            insert.setMerchantId(refundDetail.getLong("merchantId"));
            insert.setOrderNum(refundDetail.getString("orderId"));
            insert.setSkuId(refundDetail.getString("skuId"));

            List<OOrderItem> oOrderItems = orderItemMapper.selectList(
                    new LambdaQueryWrapper<OOrderItem>()
                            .eq(OOrderItem::getOrderNum, insert.getOrderNum())
                            .eq(OOrderItem::getSkuId, insert.getSkuId())
            );
            insert.setOrderItemNum(oOrderItems.isEmpty()?insert.getOrderNum()+"-"+insert.getSkuId():oOrderItems.get(0).getSubOrderNum());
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
//            insert.setSkuNum(refundDetail.getString("outSkuId"));
            insert.setGoodsName(refundDetail.getString("title"));
            insert.setGoodsSku(refundDetail.getString("skuAttrs"));
            insert.setGoodsImage(refundDetail.getString("img"));
            insert.setQuantity(refundDetail.getInteger("count"));
            insert.setPlatformStatus(platformStatus);
            insert.setPlatformStatusText(platformStatusText);
            insert.setShippingStatus(refundDetail.getInteger("shippingStatus"));
            insert.setStatus(refundStatus);
            insert.setHasProcessing(hasProcessing);
            insert.setErpStatus(0);
            insert.setRefundFee(refundDetail.getDouble("refundAmount")/100);
            insert.setRefundReason(refundDetail.getString("reasonText"));
            insert.setRemark("");
//            insert.setContactperson(taoRefund.getCustomerName());
//            insert.setMobile(taoRefund.getCustomerTel());
//            insert.setAddress(taoRefund.getPickwareAddress());

            insert.setCreateTime(LocalDateTime.now());
            insert.setCreateBy("REFUND_MESSAGE");
            mapper.insert(insert);

            //更新子订单状态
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
            update.setGoodsName(refundDetail.getString("title"));
            update.setGoodsSku(refundDetail.getString("skuAttrs"));
            update.setGoodsImage(refundDetail.getString("img"));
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
        List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, orderNum).eq(OOrder::getShopId, shopId).eq(OOrder::getShopType, EnumShopType.WEI.getIndex()));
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
        log.info("==========wei退款同步成功=======");
        return ResultVo.success();
    }
}