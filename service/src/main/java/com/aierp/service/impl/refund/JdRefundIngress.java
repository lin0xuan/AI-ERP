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
public class JdRefundIngress {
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

    public ResultVo<Integer> jdRefundMessage(String serviceId,JSONObject refundDetail) {
        log.info("京东退款消息处理"+serviceId);
//        log.info("=====jd refund message===退款单:"+JSONObject.toJSONString(refundDetail));
        // 京东这条消息按单个 skuId 落一条售后。同一订单的其他商品会各自再来一条消息。
        /**
         * 状态（10001待审核 10002等待买家退货 10003等待平台审核 10004待买家处理 10005等待卖家处理 10006等待卖家发货 14000拒绝退款 10011退款关闭 10010退款完成 10020售后成功 10021售后失败 10090退款中 10091换货成功 10092换货失败 10093维修关闭 10094维修成功 ）
         *
         * 新状态：售后状态 0：售后申请 1：售后关闭，2：售后处理中，3：退款中，4： 售后成功
         */
        Integer refundStatus = 0;
        Integer hasProcessing=0;//是否处理0未处理1已处理9无需处理
//        Integer status = 0;
        String platformStatus = "";
        String platformStatusText = "";
        String orderNum = refundDetail.getString("orderId");
        Long shopId = refundDetail.getLong("shopId");
        String platformSkuId = refundDetail.getString("skuId");
        // 类型不同处理
        if(refundDetail.getInteger("customerExpect") == 1){
            // 售前退款，状态处理
            platformStatus = refundDetail.getInteger("refundStatus")+"";
            // refund_status
            //退款申请单状态
            // 0、未审核  10001
            // 1、审核通过 5、人工审核通过 10004待买家处理
            // 2、审核不通过 4、京东财务审核不通过 (14000)
            // 3、京东财务审核通过 6、京东拦截并退款 9、强制关单并退款 10010 退款完成
            // 11、用户撤销 18、协商关闭    10011-退款关闭（取消）

            // 7、青龙拦截成功 8、青龙拦截失败 10、物流待跟进(线下拦截) 27、京东承诺拦截 10005等待卖家处理
            // 16、拒收后退款 17、协商退货退款 10002等待买家退货
            //
            // 19、纠纷介入
            if(refundDetail.getInteger("refundStatus")  == 0){
                // 10001-待审核
                platformStatusText = "未审核";
//                status = 10001;
                refundStatus = 0;
            }
            else if(refundDetail.getInteger("refundStatus") == 1 || refundDetail.getInteger("refundStatus") == 5){
                //  10004待买家处理
                if(refundDetail.getInteger("refundStatus") == 1)
                    platformStatusText = "审核通过";
                else if(refundDetail.getInteger("refundStatus") == 5)
                    platformStatusText = "人工审核通过";
//                status = 10004;
                refundStatus = 2;
            }else if(refundDetail.getInteger("refundStatus") == 16 || refundDetail.getInteger("refundStatus") == 17 ){
                // 10002等待买家退货
//                status = 10002;
                refundStatus = 2;
                if(refundDetail.getInteger("refundStatus") == 16)
                    platformStatusText = "拒收后退款";
                else if(refundDetail.getInteger("refundStatus") == 17)
                    platformStatusText = "协商退货退款";
            }
            else if(refundDetail.getInteger("refundStatus") == 3 || refundDetail.getInteger("refundStatus") == 6 || refundDetail.getInteger("refundStatus") == 9){
                // 10010-退款成功（完成）
//                status = 10010;
                refundStatus = 4;
                if(refundDetail.getInteger("refundStatus") == 3)
                    platformStatusText = "京东财务审核通过";
                else if(refundDetail.getInteger("refundStatus") == 6)
                    platformStatusText = "京东拦截并退款";
                else if(refundDetail.getInteger("refundStatus") == 9)
                    platformStatusText = "强制关单并退款";
            }
            else if(refundDetail.getInteger("refundStatus") == 2 || refundDetail.getInteger("refundStatus") == 4){
                // 14000-卖家拒绝退款
//                status = 14000;
                refundStatus = 2;
                if(refundDetail.getInteger("refundStatus") == 2)
                    platformStatusText = "审核不通过";
                else if(refundDetail.getInteger("refundStatus") == 4)
                    platformStatusText = "京东财务审核不通过";
            }else if(refundDetail.getInteger("refundStatus") == 11 || refundDetail.getInteger("refundStatus") == 18){
                // 10011-退款关闭（取消）
//                status = 10011;
                refundStatus = 1;
                hasProcessing = 9;
                if(refundDetail.getInteger("refundStatus") == 11)
                    platformStatusText = "用户撤销";
                else if(refundDetail.getInteger("refundStatus") == 18)
                    platformStatusText = "协商关闭";
            }else if(refundDetail.getInteger("refundStatus") == 7 || refundDetail.getInteger("refundStatus") == 8|| refundDetail.getInteger("refundStatus") == 10 || refundDetail.getInteger("refundStatus") == 27){
                // 10005等待卖家处理
//                status = 10005;
                refundStatus = 2;
                if(refundDetail.getInteger("refundStatus") == 7)
                    platformStatusText = "青龙拦截成功";
                else if(refundDetail.getInteger("refundStatus") == 8)
                    platformStatusText = "青龙拦截失败";
                if(refundDetail.getInteger("refundStatus") == 10)
                    platformStatusText = "物流待跟进(线下拦截) ";
                else if(refundDetail.getInteger("refundStatus") == 27)
                    platformStatusText = "京东承诺拦截";
            }

        }else{
            //服务单状态（10000-待审核领取 10001-待审核 10002-待客户反馈 10004-审核关闭 10005-待收货 10006-待处理领取 10007-待处理
            // 10009-待用户确认 10010-完成 10011-取消 10012-客户已反馈 10013-待审核和待客户反馈 10041-提交退款申请 1100-待下发维修中心接单
            Integer status = refundDetail.getInteger("serviceStatus");
            platformStatus = status.toString();
            if(status == 10000){
                refundStatus = 0;
                platformStatusText = "待审核领取";
            }
            else if(status == 10001) {
                refundStatus = 0;
                platformStatusText = "待审核";
            }
            else if(status == 10002) {
                refundStatus = 2;
                platformStatusText = "待客户反馈";
            }
            else if(status == 10004) {
                refundStatus = 1;
                hasProcessing = 9;
                platformStatusText = "审核关闭";
            }
            else if(status == 10005) {
                refundStatus = 2;
                platformStatusText = "待收货";
            }
            else if(status == 10006){
                refundStatus = 2;
                platformStatusText = "待处理领取";
            }
            else if(status == 10007) {
                refundStatus = 2;
                platformStatusText = "待处理";
            }
            else if(status == 10009) {
                refundStatus = 2;
                platformStatusText = "待用户确认";
            }
            else if(status == 10010) {
                refundStatus = 4;
                platformStatusText = "完成";
            }
            else if(status == 10011){
                refundStatus = 1;
                hasProcessing = 9;
                platformStatusText = "取消";
            }
            else if(status == 10012){
                refundStatus = 2;
                platformStatusText = "客户已反馈";
            }
            else if(status == 10013) {
                refundStatus = 2;
                platformStatusText = "待审核和待客户反馈";
            }
            else if(status == 10041) {
                refundStatus = 0;
                platformStatusText = "提交退款申请";
            }
            else if(status == 1100){
                refundStatus = 2;
                platformStatusText = "待下发维修中心接单";
            }
            else if(status == 12000){
                refundStatus = 2;
                platformStatusText = "上门维修中";
            }
            else if(status == 14000){
                refundStatus = 2;
                platformStatusText = "上门检测中";
            }
            else if(status == 13000){
                refundStatus = 2;
                platformStatusText = "商家催收待处理";
            }
        }

        List<ORefund> oRefunds = mapper.selectList(new LambdaQueryWrapper<ORefund>()
                .eq(ORefund::getRefundNum, serviceId));
        if(oRefunds == null || oRefunds.isEmpty()) {
            // 新增
            ORefund insert = new ORefund();
            insert.setRefundNum(refundDetail.getString("serviceId"));
            insert.setRefundType(refundDetail.getInteger("customerExpect"));
            insert.setShopId(refundDetail.getLong("shopId"));
            insert.setShopType(EnumShopType.JD.getIndex());
            insert.setMerchantId(refundDetail.getLong("merchantId"));
            insert.setOrderNum(refundDetail.getString("orderId"));
            insert.setSkuId(refundDetail.getString("skuId"));
//            if(refundDetail.getInteger("customerExpect")==1) {
//                List<OOrderItem> oOrderItems = orderItemMapper.selectList(
//                        new LambdaQueryWrapper<OOrderItem>()
//                                .eq(OOrderItem::getOrderNum, insert.getOrderNum())
//                                .eq(OOrderItem::getSkuId, insert.getSkuId())
//                );
//                insert.setOrderItemNum(oOrderItems.isEmpty() ? insert.getOrderNum() : oOrderItems.get(0).getSubOrderNum());
//            }
            List<OOrderItem> oOrderItems = orderItemMapper.selectList(
                    new LambdaQueryWrapper<OOrderItem>()
                            .eq(OOrderItem::getOrderNum, insert.getOrderNum())
                            .eq(OOrderItem::getSkuId, insert.getSkuId())
            );
            insert.setOrderItemNum(oOrderItems.isEmpty() ? insert.getOrderNum()+"-"+insert.getSkuId() : oOrderItems.get(0).getSubOrderNum());
            ShopGoodsSku shopGoodsSku = shopGoodsSkuService.selectByPlatformSkuId(platformSkuId, shopId);

            // 查找skuId绑定的商品库关系
//            ShopGoodsSkuMapping shopGoodsSkuMapping = shopGoodsSkuMappingService.selectByPlatformSkuId(platformSkuId, shopId);
//            if (shopGoodsSkuMapping != null) {
            if (shopGoodsSku != null) {
                insert.setGoodsId(shopGoodsSku.getErpGoodsId());
                insert.setGoodsSkuId(shopGoodsSku.getErpGoodsSkuId());
            } else {
                insert.setGoodsId(0L);
                insert.setGoodsSkuId(0L);
            }

//            insert.setGoodsId(refundDetail.getLong("erpGoodsId"));
//            insert.setGoodsSkuId(refundDetail.getLong("erpGoodsSkuId"));
//            insert.setSkuNum(orderItem.getSkuNum());
            insert.setGoodsName(refundDetail.getString("wareName"));
//            insert.setGoodsSku(orderItem.getGoodsSpec());
//            insert.setGoodsImage(orderItem.getGoodsImg());
            insert.setQuantity(refundDetail.getInteger("serviceCount"));
//            insert.setContactperson(jdAfter.getCustomerName());
//            insert.setMobile(jdAfter.getCustomerTel());
//            insert.setAddress(jdAfter.getPickwareAddress());
            insert.setRefundFee(refundDetail.getDouble("applyRefundSum")!=null?refundDetail.getDouble("applyRefundSum")/100:0.0);
            if(refundDetail.getInteger("customerExpect") == 1){
                insert.setRefundReason(refundDetail.getString("refundReason"));
            }else {
                insert.setRefundReason(refundDetail.getString("questionDesc"));
            }
            insert.setShippingStatus(refundDetail.getInteger("shippingStatus"));
            insert.setStatus(refundStatus);
            insert.setHasProcessing(hasProcessing);
            insert.setPlatformStatus(platformStatus);
            insert.setPlatformStatusText(platformStatusText);
            insert.setErpStatus(0);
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

        }else{
            // 修改
            ORefund update = new ORefund();
            update.setId(oRefunds.get(0).getId());
            if(refundDetail.getInteger("customerExpect")==1) {
                List<OOrderItem> oOrderItems = orderItemMapper.selectList(
                        new LambdaQueryWrapper<OOrderItem>()
                                .eq(OOrderItem::getOrderNum, oRefunds.get(0).getOrderNum())
                                .eq(OOrderItem::getSkuId, oRefunds.get(0).getSkuId())
                );
                update.setOrderItemNum(oOrderItems.isEmpty() ? oRefunds.get(0).getOrderNum() : oOrderItems.get(0).getSubOrderNum());
            }
            update.setRefundFee(refundDetail.getDouble("applyRefundSum")!=null?refundDetail.getDouble("applyRefundSum")/100:0.0);
            // 类型不同处理
            if(refundDetail.getInteger("customerExpect") == 1){
                // 售前退款，状态处理
                update.setRefundReason(refundDetail.getString("refundReason"));
            }else{
                update.setRefundReason(refundDetail.getString("questionDesc"));
            }
            update.setStatus(refundStatus);
            if(oRefunds.get(0).getHasProcessing().intValue() ==0) update.setHasProcessing(hasProcessing);
            update.setShippingStatus(refundDetail.getInteger("shippingStatus"));
            update.setPlatformStatus(platformStatus);
            update.setPlatformStatusText(platformStatusText);
            // 查找skuId绑定的商品库关系
            ShopGoodsSku shopGoodsSku = shopGoodsSkuService.selectByPlatformSkuId(platformSkuId, shopId);
//            ShopGoodsSkuMapping shopGoodsSkuMapping = shopGoodsSkuMappingService.selectByPlatformSkuId(platformSkuId, shopId);
            if (shopGoodsSku != null) {
                update.setGoodsId(shopGoodsSku.getErpGoodsId());
                update.setGoodsSkuId(shopGoodsSku.getErpGoodsSkuId());
            } else {
                update.setGoodsId(0L);
                update.setGoodsSkuId(0L);
            }
            update.setUpdateTime(LocalDateTime.now());
            update.setUpdateBy("REFUND_MESSAGE");
            mapper.updateById(update);
        }

        // 更新主订单状态
        List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, orderNum).eq(OOrder::getShopId, shopId).eq(OOrder::getShopType, EnumShopType.JD.getIndex()));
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
        log.info("==========jd退款同步成功=======");
        return ResultVo.success();
    }
}