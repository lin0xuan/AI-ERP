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
public class PddRefundIngress {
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

    public ResultVo<Integer> pddRefundMessage(String refundId,JSONObject refundDetail) {
        log.info("=====pdd refund message===消息处理" + refundId);
//        JSONObject jsonObject = pddApiService.getRefundDetail(Long.parseLong(refundId));
//        if(jsonObject.getInteger("code")!=200 || jsonObject.getJSONObject("data") ==null){
//            log.info("=====pdd refund message===没有找到退款单");
//            return ResultVo.error(404,"没有找到退款单");
//        }
//
//        JSONObject refundDetail = jsonObject.getJSONObject("data");
//        log.info("=====pdd refund message===退款单:"+JSONObject.toJSONString(refundDetail));

//        List<PddRefund> refundList = pddRefundMapper.selectList(new LambdaQueryWrapper<PddRefund>().eq(PddRefund::getId, refundId));
//        if (refundList == null || refundList.size() == 0) {
//            // 没有找到订单信息
//            log.info("没有找到PDD售后单："+refundId);
//            return ResultVo.error(ResultVoEnum.NotFound, "没有找到PDD售后单：" + refundId);
//        }
//        PddRefund originRefund = refundList.get(0);

        // 查询ERP订单
//        OOrder order = null;
//        OOrderItem orderItem = null;
//        List<OOrder> oOrders = orderMapper.selectList(
//                new LambdaQueryWrapper<OOrder>()
//                        .eq(OOrder::getOrderNum, originRefund.getOrderSn())
//                        .eq(OOrder::getShopId, originRefund.getShopId())
//        );
//
//        if(oOrders!=null && oOrders.size()>0){
//            order = oOrders.get(0);
//            List<OOrderItem> oOrderItems = orderItemMapper.selectList(
//                    new LambdaQueryWrapper<OOrderItem>()
//                            .eq(OOrderItem::getOrderNum, oOrders.get(0).getId())
//                            .eq(OOrderItem::getSkuId, originRefund.getSkuId())
//            );

//            if(oOrderItems!=null && oOrderItems.size()>0){
//                orderItem = oOrderItems.get(0);
//            }else{
//                log.info("没有找到PDD子订单erp信息："+originRefund.getOrderSn()+"===="+originRefund.getSkuId());
//                return ResultVo.error(ResultVoEnum.NotFound,"没有找到PDD子订单erp信息："+originRefund.getOrderSn()+"===="+originRefund.getSkuId());
//            }
//        }else{
//            log.info("没有找到PDD订单erp信息："+originRefund.getOrderSn());
//            return ResultVo.error(ResultVoEnum.NotFound,"没有找到PDD订单erp信息："+originRefund.getOrderSn());
//        }
        String orderNum = refundDetail.getString("orderSn");
        Long shopId = refundDetail.getLong("shopId");
        String platformSkuId = refundDetail.getString("skuId");
        /**
         * 状态（10001待审核 10002等待买家退货 10003等待平台审核 10004待买家处理 10005等待卖家处理 10006等待卖家发货 14000拒绝退款 10011退款关闭 10010退款完成 10020售后成功 10021售后失败 10090退款中 10091换货成功 10092换货失败 10093维修关闭 10094维修成功 ）
         *
         * 新状态：售后状态 0：售后申请 1：售后关闭，2：售后处理中，3：退款中，4： 售后成功
         */
        Integer refundStatus = 0;
        Integer hasProcessing=0;//是否处理0未处理1已处理9无需处理

        String platformStatus = refundDetail.getString("afterSalesStatus");
        String platformStatusText = "";
        //退款状态O_Refund
        // 状态（10001待审核 10002等待买家退货 10003等待平台审核 10004待买家处理 10005等待卖家处理 10006等待卖家发货 14000拒绝退款 10011退款关闭 10010退款完成 10090退款中 10091换货成功 10092换货失败 10093维修关闭 10094维修成功 ）

        // PDD 售后状态
        // (10001) 2：买家申请退款，待商家处理 3：退货退款，待商家处理
        // (10090) 4：商家同意退款，退款中 5：平台同意退款，退款中
        // (10004) 6：驳回退款，待买家处理
        // (10002) 7：已同意退货退款,待用户发货
        // (10003) 8：平台处理中
        // (10011) 9：平台拒绝退款，退款关闭
        // (10010) 10：退款成功
        // (10011) 11：买家撤销  12：买家逾期未处理，退款失败 13：买家逾期，超过有效期
        // (10005) 14：换货补寄待商家处理  21：待商家同意维修 33：待商家召回
        // (10004) 15：换货补寄待用户处理 18：换货补寄待用户确认完成  27：待用户确认收货 22：待用户确认发货  31：已同意拒收退款，待用户拒收
        // (10091) 16：换货补寄成功
        // (10092) 17：换货补寄失败
        // (10093) 24：维修关闭
        // (10094) 25：维修成功
        // (10006) 32：补寄待商家发货
        Integer afterSalesStatus = refundDetail.getInteger("afterSalesStatus");
        if(afterSalesStatus== 2 ||afterSalesStatus == 3){
            // 10001-待审核(待商家处理)
//            status = 10001;
            refundStatus = 0;
            if(afterSalesStatus == 2) platformStatusText = "买家申请退款，待商家处理";
            else if(afterSalesStatus == 3) platformStatusText = "退货退款，待商家处理";

        }else if(afterSalesStatus==4 ||afterSalesStatus== 5){
            // 10090退款中
//            status = 10090;
            refundStatus = 3;
            if(afterSalesStatus == 4) platformStatusText = "商家同意退款，退款中";
            else if(afterSalesStatus == 5) platformStatusText = "平台同意退款，退款中";

        }else if(afterSalesStatus == 6 ){
            // 10004 驳回退款，待买家处理
//            status = 10004;
            refundStatus = 2;
            platformStatusText = "驳回退款，待买家处理";
        }else if(afterSalesStatus == 7 ){
            // 10002等待买家退货
//            status = 10002;
            refundStatus = 2;
            platformStatusText = "已同意退货退款,待用户发货";
        }else if(afterSalesStatus == 8 ){
            // 10003等待平台审核
//            status = 10003;
            refundStatus = 2;
            platformStatusText = "平台处理中";
        }else if(afterSalesStatus == 9 ||afterSalesStatus == 11||afterSalesStatus == 12||afterSalesStatus == 13){
            // 10011退款关闭
//            status = 10011;
            refundStatus = 1;
            hasProcessing = 9;
            if(afterSalesStatus == 9) platformStatusText = "平台拒绝退款，退款关闭";
            else if(afterSalesStatus == 11) platformStatusText = "买家撤销";
            else if(afterSalesStatus == 12) platformStatusText = "买家逾期未处理，退款失败";
            else if(afterSalesStatus == 13) platformStatusText = "买家逾期，超过有效期";
        }else if(afterSalesStatus == 10 ){
            // 10010退款完成
//            status = 10010;
            refundStatus = 4;
            platformStatusText = "退款成功";
        }else if(afterSalesStatus == 14 ||afterSalesStatus == 21||afterSalesStatus== 33){
            // 10005等待卖家处理
//            status = 10005;
            refundStatus = 2;
            if(afterSalesStatus == 14) platformStatusText = "换货补寄待商家处理";
            else if(afterSalesStatus == 21) platformStatusText = "待商家同意维修";
            else if(afterSalesStatus == 33) platformStatusText = "待商家召回";
        }else if(afterSalesStatus == 15 ||afterSalesStatus== 18||afterSalesStatus == 22||afterSalesStatus == 27||afterSalesStatus == 31){
            // 10004待买家处理
//            status = 10004;
            refundStatus = 2;
            if(afterSalesStatus == 15) platformStatusText = "换货补寄待用户处理";
            else if(afterSalesStatus == 18) platformStatusText = "换货补寄待用户确认完成";
            else if(afterSalesStatus == 22) platformStatusText = "待用户确认发货";
            else if(afterSalesStatus == 27) platformStatusText = "待用户确认收货";
            else if(afterSalesStatus == 31) platformStatusText = "已同意拒收退款，待用户拒收";
        }else if(afterSalesStatus == 32 ){
            // 10006等待卖家发货
//            status = 10006;
            refundStatus = 2;
            platformStatusText = "补寄待商家发货";
        }else if(afterSalesStatus == 16 ){
            // 10091换货成功
//            status = 10091;
            refundStatus = 4;
            platformStatusText = "换货补寄成功";
        }else if(afterSalesStatus == 17 ){
            // 10092换货失败
//            status = 10092;
            refundStatus = 2;
            platformStatusText = "换货补寄失败";
        }else if(afterSalesStatus == 24 ){
            // 10093维修关闭
//            status = 10093;
            refundStatus = 1;
            hasProcessing = 9;
            platformStatusText = "维修关闭";
        }else if(afterSalesStatus == 25 ){
            // 10094维修成功
//            status = 10094;
            refundStatus = 4;
            platformStatusText = "维修成功";
        }
        // O_Refund (类型(1-售前退款 10-退货 20-换货 30-维修 40-大家电安装 50-大家电移机 60-大家电增值服务 70-上门维修 90-优鲜赔 80-补发商品 100-试用收回 11-仅退款)
        Integer hasGoodReturn = 0;
        Integer refundType = null;
        // PDD 售后类型 售后类型 1-仅退款，2-退货退款，3-换货，4-补寄，5-维修
        if (refundDetail.getInteger("afterSalesType")==1) {
            refundType = 11;
        } else if (refundDetail.getInteger("afterSalesType")==2) {
            refundType = 10;
            hasGoodReturn = 1;
        } else if (refundDetail.getInteger("afterSalesType")==3) {
            refundType = 20;
            hasGoodReturn = 1;
        } else if (refundDetail.getInteger("afterSalesType")==5) {
            refundType = 30;

        } else if (refundDetail.getInteger("afterSalesType")==4) {
            refundType = 80;
        }
        List<ORefund> oRefunds = mapper.selectList(new LambdaQueryWrapper<ORefund>().eq(ORefund::getRefundNum, refundId));
        if (oRefunds == null || oRefunds.isEmpty()) {
            // 新增
            ORefund insert = new ORefund();
            insert.setRefundNum(refundId);

            insert.setRefundType(refundType);
            insert.setHasGoodReturn(hasGoodReturn);
            insert.setShopId(refundDetail.getLong("shopId"));
            insert.setShopType(EnumShopType.PDD.getIndex());
            insert.setMerchantId(refundDetail.getLong("merchantId"));
            insert.setOrderNum(refundDetail.getString("orderSn"));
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
            insert.setSkuNum(refundDetail.getString("outerId"));
            insert.setGoodsName(refundDetail.getString("goodsName"));
            insert.setGoodsSku(refundDetail.getString("goodsSpec"));
            insert.setGoodsImage(refundDetail.getString("goodsImage"));
            insert.setQuantity(refundDetail.getInteger("goodsNumber"));
            insert.setOrderAmount(refundDetail.getDouble("orderAmount"));
            insert.setReturnLogisticsCompany(refundDetail.getString("shippingName"));
            insert.setReturnLogisticsCode(refundDetail.getString("trackingNumber"));
            insert.setShippingStatus(refundDetail.getInteger("shippingStatus"));
            insert.setStatus(refundStatus);
            insert.setHasProcessing(hasProcessing);
            insert.setPlatformStatus(platformStatus);
            insert.setPlatformStatusText(platformStatusText);
            insert.setErpStatus(0);
            insert.setRefundFee(refundDetail.getDouble("refundAmount"));
            insert.setRefundReason(refundDetail.getString("afterSaleReason"));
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
            List<OOrderItem> oOrderItems = orderItemMapper.selectList(
                    new LambdaQueryWrapper<OOrderItem>()
                            .eq(OOrderItem::getOrderNum, oRefunds.get(0).getOrderNum())
                            .eq(OOrderItem::getSkuId, oRefunds.get(0).getSkuId())
            );

            update.setOrderItemNum(oOrderItems.isEmpty()?update.getOrderNum():oOrderItems.get(0).getSubOrderNum());
            // 查找skuId绑定的商品库关系
            var shopGoodsSkuMapping = shopGoodsSkuService.selectByPlatformSkuId(platformSkuId, shopId);
            if (shopGoodsSkuMapping != null) {
                update.setGoodsId(shopGoodsSkuMapping.getErpGoodsId());
                update.setGoodsSkuId(shopGoodsSkuMapping.getErpGoodsSkuId());
            } else {
                update.setGoodsId(0L);
                update.setGoodsSkuId(0L);
            }
            update.setSkuNum(refundDetail.getString("outerId"));
            update.setGoodsName(refundDetail.getString("goodsName"));
            update.setGoodsSku(refundDetail.getString("goodsSpec"));
            update.setGoodsImage(refundDetail.getString("goodsImage"));
            update.setQuantity(refundDetail.getInteger("goodsNumber"));
            update.setOrderAmount(refundDetail.getDouble("orderAmount"));
            update.setReturnLogisticsCompany(refundDetail.getString("shippingName"));
            update.setReturnLogisticsCode(refundDetail.getString("trackingNumber"));
            update.setShippingStatus(refundDetail.getInteger("shippingStatus"));
            update.setStatus(refundStatus);
            if(oRefunds.get(0).getHasProcessing().intValue() ==0) update.setHasProcessing(hasProcessing);
//            update.setGoodsId(refundDetail.getLong("erpGoodsId"));
//            update.setGoodsSkuId(refundDetail.getLong("erpGoodsSkuId"));
            update.setRefundType(refundType);
            update.setHasGoodReturn(hasGoodReturn);
            update.setPlatformStatus(platformStatus);
            update.setPlatformStatusText(platformStatusText);
            update.setUpdateTime(LocalDateTime.now());
            update.setUpdateBy("REFUND_MESSAGE");
            mapper.updateById(update);
        }
        // 更新主订单状态
        List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, orderNum).eq(OOrder::getShopId, shopId).eq(OOrder::getShopType, EnumShopType.PDD.getIndex()));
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
                    orderUpdate.setOrderStatus(EnumOOrderStatus.CLOSED.getIndex());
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
                            updateShip.setOrderStatus(EnumOOrderStatus.CLOSED.getIndex());
                            updateShip.setUpdateBy("子订单全部退款");
                            updateShip.setUpdateTime(LocalDateTime.now());
                            orderStockingMapper.updateById(updateShip);
                        }
                    }
                }
            }
        }
        log.info("==========pdd退款同步成功=======");
        return ResultVo.success();
    }
}