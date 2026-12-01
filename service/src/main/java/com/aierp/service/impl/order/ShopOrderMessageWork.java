package com.aierp.service.impl.order;

import com.aierp.common.DateHelper;
import com.aierp.enums.*;
import com.aierp.mapper.*;
import com.aierp.model.entity.ErpLogisticsCompany;
import com.aierp.model.entity.*;
import com.aierp.model.bo.ErpOrderShipBo;
import com.aierp.model.bo.PushToCloudWarehouseOrderBo;
import com.aierp.model.vo.OrderDiscountVo;
import com.aierp.model.vo.SalesDailyVo;
import com.aierp.model.vo.WaitShipReportVo;
import com.aierp.service.msg.ErpOrderMessageService;
import com.aierp.service.OOrderService;
import com.aierp.service.ShopGoodsSkuService;
import com.aierp.service.ShopOrderService;
import com.aierp.request.OrderSearchRequest;
import com.aierp.sse.SseService;
import com.aierp.common.utils.DateUtils;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.util.StringUtils;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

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

    public ResultVo<Long> shopOrderMessage(Long shopOrderId) {
        ShopOrder shopOrder = shopOrderService.getById(shopOrderId);
        if(shopOrder!=null){
            log.info("=============统一shopOrder{}-{}订单消息========",shopOrder.getId(),shopOrder.getShopType());
            Long shopId = shopOrder.getShopId();
            List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>()
                    .eq(OOrder::getOrderNum, shopOrder.getOrderId()).eq(OOrder::getShopId,shopId));

            if (oOrders == null || oOrders.isEmpty()) {
                log.info("=========统一shopOrder订单消息========不存在，新增==========");
                // 新增订单
                OOrder insert = new OOrder();
                insert.setOrderMode(shopOrder.getOrderMode());
                insert.setOrderNum(shopOrder.getOrderId());
                insert.setShopType(shopOrder.getShopType());
                insert.setShopId(shopId);
                insert.setMerchantId(shopOrder.getMerchantId());
                insert.setBuyerMemo(shopOrder.getBuyerMemo());
                insert.setSellerMemo(shopOrder.getSellerMemo());
//            insert.setRefundStatus(refundStatus);
                insert.setOrderStatus(shopOrder.getOrderStatus());
                insert.setPlatformStatusCode(shopOrder.getPlatformOrderStatus());
                insert.setPlatformStatusDesc(shopOrder.getPlatformOrderStatusText());
                insert.setGoodsAmount(shopOrder.getGoodsAmount().doubleValue() / 100);
                insert.setPostFee(shopOrder.getFreight().doubleValue() / 100);
                insert.setAmount(shopOrder.getOrderAmount().doubleValue() / 100);
                insert.setChangeAmount(shopOrder.getChangePrice()!=null?shopOrder.getChangePrice().doubleValue()/100:0.0);
                insert.setPayment(shopOrder.getPaymentAmount().doubleValue() / 100);
                insert.setPlatformDiscount(shopOrder.getPlatformDiscount().doubleValue() / 100);
                insert.setSellerDiscount(shopOrder.getSellerDiscount().doubleValue() / 100);
                insert.setMerchantAmount(insert.getAmount());
                insert.setReceiverName(shopOrder.getReceiverName());
                insert.setReceiverMobile(shopOrder.getReceiverPhone());
                insert.setAddress(shopOrder.getAddress());
                insert.setProvince(shopOrder.getProvince());
                insert.setCity(shopOrder.getCity());
                insert.setTown(shopOrder.getCounty());
//                long time =shopOrder.getOrderTime() * 1000;
                DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
                try {
//                    if (shopOrder.getShopType() == EnumShopType.TANG_LANG.getIndex()) {
                        long timestamp = shopOrder.getOrderTime();
                        // 将时间戳转换为 LocalDateTime
                        LocalDateTime localDateTime = Instant.ofEpochSecond(timestamp)
                                .atZone(ZoneId.of("Asia/Shanghai"))
                                .toLocalDateTime();
                        insert.setOrderTime(localDateTime);
                        LocalDateTime updateTime = Instant.ofEpochSecond(shopOrder.getUpdateTime())
                                .atZone(ZoneId.of("Asia/Shanghai"))
                                .toLocalDateTime();
                        insert.setOrderModifiedTime(updateTime.format(formatter));
//                    } else {
//                        long timestamp = shopOrder.getOrderTime();
//                        // 将时间戳转换为 LocalDateTime
//                        LocalDateTime localDateTime = Instant.ofEpochMilli(timestamp)
//                                .atZone(ZoneId.of("Asia/Shanghai"))
//                                .toLocalDateTime();
//                        insert.setOrderTime(localDateTime);
//                        LocalDateTime updateTime = Instant.ofEpochMilli(shopOrder.getUpdateTime())
//                                .atZone(ZoneId.of("Asia/Shanghai"))
//                                .toLocalDateTime();
//                        insert.setOrderModifiedTime(updateTime.format(formatter));
//                    }
                    insert.setOrderFinishTime(shopOrder.getFinishTime());
                }catch (Exception e){
                    log.error("订单时间转换错误："+e.getMessage());
                    insert.setOrderTime(LocalDateTime.now());
                }

//                insert.setOrderTime(new Date(shopOrder.getOrderTime()));
//            insert.setShipType(0);
                insert.setCreateTime(LocalDateTime.now());
                insert.setCreateBy("ORDER_MESSAGE");
                insert.setOrderFinishTime(shopOrder.getFinishTime());
                insert.setSalesmanId(shopOrder.getFinderId());
                insert.setSalesmanName(shopOrder.getLiveId());
                orderMapper.insert(insert);
                // 发送新订单消息
                sseService.broadcastNewOrderMessage(EnumShopType.getByIndex(insert.getShopType()),insert.getOrderNum());
                // 插入orderItem
                addShopOrderItem(insert, shopOrder);

            }else{
                log.info("=========统一shopOrder订单消息========已存在，更新==========");
                OOrder update = new OOrder();
                update.setOrderNum(shopOrder.getOrderId());
                update.setShopType(shopOrder.getShopType());
                update.setShopId(shopId);
                update.setMerchantId(shopOrder.getMerchantId());
                update.setId(oOrders.get(0).getId());
                update.setGoodsAmount(shopOrder.getGoodsAmount().doubleValue() / 100);
                update.setPostFee(shopOrder.getFreight().doubleValue() / 100);
                update.setAmount(shopOrder.getOrderAmount().doubleValue() / 100);
                update.setPayment(shopOrder.getPaymentAmount().doubleValue() / 100);
                update.setPlatformDiscount(shopOrder.getPlatformDiscount().doubleValue() / 100);
                update.setSellerDiscount(shopOrder.getSellerDiscount().doubleValue() / 100);
                update.setMerchantAmount(update.getAmount());
                update.setBuyerMemo(shopOrder.getBuyerMemo());
                update.setSellerMemo(shopOrder.getSellerMemo());
                DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
                try {
//                    if (shopOrder.getShopType() == EnumShopType.TANG_LANG.getIndex()) {
                        long timestamp = shopOrder.getOrderTime();
                        // 将时间戳转换为 LocalDateTime
                        LocalDateTime localDateTime = Instant.ofEpochSecond(timestamp)
                                .atZone(ZoneId.of("Asia/Shanghai"))
                                .toLocalDateTime();
                        update.setOrderTime(localDateTime);
                        LocalDateTime updateTime = Instant.ofEpochSecond(shopOrder.getUpdateTime())
                                .atZone(ZoneId.of("Asia/Shanghai"))
                                .toLocalDateTime();
                        update.setOrderModifiedTime(updateTime.format(formatter));
//                    } else {
//                        long timestamp = shopOrder.getOrderTime();
//                        // 将时间戳转换为 LocalDateTime
//                        LocalDateTime localDateTime = Instant.ofEpochMilli(timestamp)
//                                .atZone(ZoneId.of("Asia/Shanghai"))
//                                .toLocalDateTime();
//                        update.setOrderTime(localDateTime);
//                        LocalDateTime updateTime = Instant.ofEpochMilli(shopOrder.getUpdateTime())
//                                .atZone(ZoneId.of("Asia/Shanghai"))
//                                .toLocalDateTime();
//                        update.setOrderModifiedTime(updateTime.format(formatter));
//                    }
                    update.setOrderFinishTime(shopOrder.getFinishTime());
                }catch (Exception e){
                    log.error("订单时间转换错误："+e.getMessage());
                }
                update.setOrderStatus(shopOrder.getOrderStatus());
                update.setPlatformStatusCode(shopOrder.getPlatformOrderStatus());
                update.setPlatformStatusDesc(shopOrder.getPlatformOrderStatusText());
                update.setReceiverName(shopOrder.getReceiverName());
                update.setReceiverMobile(shopOrder.getReceiverPhone());
                update.setAddress(shopOrder.getAddress());
                update.setProvince(shopOrder.getProvince());
                update.setCity(shopOrder.getCity());
                update.setTown(shopOrder.getCounty());
                update.setOrderFinishTime(shopOrder.getFinishTime());
                orderMapper.updateById(update);

                // 更新发货订单状态
                List<OOrderStocking> oOrderStockings = shipOrderMapper.selectList(new LambdaQueryWrapper<OOrderStocking>().eq(OOrderStocking::getOOrderId, update.getId()));
                if(oOrderStockings!=null && oOrderStockings.size()>0) {
                    for (OOrderStocking oOrderStocking : oOrderStockings) {
                        OOrderStocking stockingUpdate = new OOrderStocking();
                        stockingUpdate.setId(oOrderStocking.getId());
                        stockingUpdate.setOrderStatus(update.getOrderStatus());
                        stockingUpdate.setUpdateBy("通知更新订单状态");
                        stockingUpdate.setUpdateTime(LocalDateTime.now());
                        shipOrderMapper.updateById(stockingUpdate);
                    }
                }

                // 插入orderItem
                addShopOrderItem(update, shopOrder);
            }
            return ResultVo.success();
        }else {
            log.error("=====没有找到shopOrder数据===");
            return ResultVo.error("数据不存在");
        }
    }

    private void addShopOrderItem(OOrder oOrder,ShopOrder shopOrder) {
        List<ShopOrderItem> shopOrderItemList = shopOrderService.queryOrderItemList(shopOrder.getId());
        Long shipOrderId = 0L;//如果发货订单Id=0就是不存在
        if (shopOrderItemList != null && shopOrderItemList.size() > 0) {
            for (int i = 0; i < shopOrderItemList.size(); i++) {
                ShopOrderItem itemObject = shopOrderItemList.get(i);

                OOrderItem orderItem = new OOrderItem();
                orderItem.setOrderId(oOrder.getId());
                orderItem.setShopId(oOrder.getShopId());
                orderItem.setShopType(oOrder.getShopType());
                orderItem.setMerchantId(oOrder.getMerchantId());
                orderItem.setOrderTime(oOrder.getOrderTime());
                orderItem.setOrderNum(oOrder.getOrderNum());
                orderItem.setSubOrderNum(itemObject.getSubOrderId());
                orderItem.setSkuNum(itemObject.getSkuCode());
                if (StringUtils.isEmpty(orderItem.getSkuNum())) {
                    orderItem.setSkuNum(itemObject.getOuterSkuId());
                }
                orderItem.setSkuId(itemObject.getSkuId());
                if(StringUtils.isEmpty(orderItem.getSubOrderNum())) {
                    orderItem.setSubOrderNum(oOrder.getOrderNum()+"-"+orderItem.getSkuId());
                }
                orderItem.setBarcode(itemObject.getBarcode());
                orderItem.setProductId(itemObject.getProductId());
                orderItem.setGoodsId(itemObject.getErpGoodsId());
                orderItem.setGoodsSkuId(itemObject.getErpGoodsSkuId());
                orderItem.setGoodsImg(itemObject.getImg());

//                if(org.springframework.util.StringUtils.hasText(item.getSpec())) {
//                    orderItem.setGoodsSpec(item.getSpec().length()>500?item.getSpec().substring(0,499):item.getSpec());
//                }
                orderItem.setGoodsTitle(itemObject.getTitle());
                orderItem.setGoodsSpec(itemObject.getSkuName());
                orderItem.setGoodsPrice(itemObject.getSalePrice().doubleValue() / 100);
                orderItem.setItemAmount(itemObject.getItemAmount().doubleValue() / 100);
                orderItem.setPayment(itemObject.getRealPrice().doubleValue() / 100);
                orderItem.setQuantity(itemObject.getQuantity());
//                orderItem.setOrderStatus(oOrder.getOrderStatus());
                orderItem.setRefundStatus(itemObject.getRefundStatus());
                orderItem.setRefundCount(0);
                orderItem.setCreateTime(LocalDateTime.now());
                orderItem.setCreateBy("ORDER_MESSAGE");

                // 查找item是否存在
                List<OOrderItem> oOrderItems = orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>()
                        .eq(OOrderItem::getOrderId, orderItem.getOrderId())
                        .eq(OOrderItem::getShopId, itemObject.getShopId())
                        .eq(OOrderItem::getSubOrderNum, itemObject.getSubOrderId())
                );
//                List<OOrderItem> oOrderItems = new ArrayList<>();
//                if(itemObject.getErpGoodsSkuId()!=null&&itemObject.getErpGoodsSkuId()>0){
//                    oOrderItems = orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>()
//                            .eq(OOrderItem::getOrderId, orderItem.getOrderId())
//                            .eq(OOrderItem::getShopId,itemObject.getShopId())
//                            .eq(OOrderItem::getGoodsSkuId,itemObject.getErpGoodsSkuId())
//                    );
//                }else{
//                    oOrderItems = orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>()
//                            .eq(OOrderItem::getOrderId, orderItem.getOrderId())
//                            .eq(OOrderItem::getShopId,itemObject.getShopId())
//                            .eq(StringUtils.hasText(itemObject.getProductId())&&!itemObject.getProductId().equals("0"),OOrderItem::getProductId,itemObject.getProductId())
//                            .eq(StringUtils.hasText(itemObject.getSkuId())&&!itemObject.getSkuId().equals("0"),OOrderItem::getSkuId, orderItem.getSkuId())
//                    );
//                }

                if (itemObject.getErpGoodsSkuId() == null || itemObject.getErpGoodsSkuId() <= 0) {
                    // 查找skuId绑定的商品库关系
                    var shopGoodsSkuMapping = shopGoodsSkuMappingService.selectByPlatformSkuId(itemObject.getSkuId(), itemObject.getShopId());
                    if (shopGoodsSkuMapping != null) {
                        orderItem.setGoodsId(shopGoodsSkuMapping.getErpGoodsId());
                        orderItem.setGoodsSkuId(shopGoodsSkuMapping.getErpGoodsSkuId());
                    } else {
                        orderItem.setGoodsId(0L);
                        orderItem.setGoodsSkuId(0L);
                    }
                }

                if (oOrderItems.isEmpty()) {
                    // 新增
                    orderItem.setCreateTime(LocalDateTime.now());
                    orderItem.setCreateBy("ORDER_MESSAGE");
                    orderItemMapper.insert(orderItem);
                } else {
                    //修改
                    orderItem.setId(oOrderItems.get(0).getId());
                    if (orderItem.getGoodsSkuId() == 0) {
                        orderItem.setGoodsId(null);
                        orderItem.setGoodsSkuId(null);
                    }
                    orderItem.setUpdateTime(LocalDateTime.now());
                    orderItem.setUpdateBy("ORDER_MESSAGE");
                    orderItemMapper.updateById(orderItem);
                    // 更新发货子表状态
                    List<OOrderStockingItem> oOrderStockingItems = shipOrderItemMapper.selectList(new LambdaQueryWrapper<OOrderStockingItem>().eq(OOrderStockingItem::getOOrderItemId, orderItem.getId()));
                    if (oOrderStockingItems != null && oOrderStockingItems.size() > 0) {
                        shipOrderId = oOrderStockingItems.get(0).getShipOrderId();
                        // 存在数据，就是有发货订单
                        for (OOrderStockingItem oOrderStockingItem : oOrderStockingItems) {
                            OOrderStockingItem updateShip = new OOrderStockingItem();
                            updateShip.setId(oOrderStockingItem.getId());
                            updateShip.setRefundStatus(orderItem.getRefundStatus());
                            updateShip.setUpdateBy("通知修改订单状态");
                            updateShip.setUpdateTime(LocalDateTime.now());
                            shipOrderItemMapper.updateById(updateShip);
                        }
                    }
                }

                //更新发货表
//                if(orderItem.getRefundStatus()>1){
//                    List<OSupplierShipOrderItem> shipOrderItemList = shipOrderItemMapper.selectList(
//                            new LambdaQueryWrapper<OSupplierShipOrderItem>()
//                                    .eq(OSupplierShipOrderItem::getOrderNum, orderItem.getOrderNum())
////                                    .eq(OSupplierShipOrderItem::getProductId, orderItem.getProductId())
//                                    .eq(OSupplierShipOrderItem::getSkuId, orderItem.getSkuId())
//                    );
//                    if(shipOrderItemList!=null && shipOrderItemList.size()>0) {
//                        OSupplierShipOrderItem updateShip = new OSupplierShipOrderItem();
//                        updateShip.setId(shipOrderItemList.get(0).getId());
//                        updateShip.setRefundStatus(orderItem.getRefundStatus());
//                        shipOrderItemMapper.updateById(updateShip);
//                        // 如果全部退款了，那么就更新主表
//                        List<OSupplierShipOrderItem> supplierShipOrderItemList = shipOrderItemMapper.selectList(new LambdaQueryWrapper<OSupplierShipOrderItem>()
//                                .eq(OSupplierShipOrderItem::getOrderNum, orderItem.getOrderNum())
//                                .eq(OSupplierShipOrderItem::getSupplierId, shipOrderItemList.get(0).getSupplierId())
//                                .eq(OSupplierShipOrderItem::getRefundStatus, 1)
//                        );
//                        if(supplierShipOrderItemList==null||supplierShipOrderItemList.size()==0){
//                            // 更新主表
//                            OSupplierShipOrder shipOrder = new OSupplierShipOrder();
//                            shipOrder.setId(shipOrderItemList.get(0).getShipOrderId());
//                            shipOrder.setRefundStatus(orderItem.getRefundStatus());
//                            shipOrderMapper.updateById(shipOrder);
//                        }
//
//                    }
//                }
            }
            // 更新发货订单状态
            List<OOrderStockingItem> shipOrderItemList = shipOrderItemMapper.selectList(
                    new LambdaQueryWrapper<OOrderStockingItem>()
                            .eq(OOrderStockingItem::getShipOrderId, shipOrderId)
                            .eq(OOrderStockingItem::getRefundStatus, 1)
            );
            // 找出没有退款的子订单，如果没有，那么把主订单直接更新成取消状态
            if (shipOrderItemList == null || shipOrderItemList.isEmpty()) {
                OOrderStocking updateShip = new OOrderStocking();
                updateShip.setId(shipOrderId);
                updateShip.setOrderStatus(EnumOOrderStatus.CLOSED.getIndex());
                updateShip.setUpdateBy("子订单全部退款");
                updateShip.setUpdateTime(LocalDateTime.now());
                shipOrderMapper.updateById(updateShip);
            }

            // 更新主订单状态（如果全部退款的话，就更新成订单取消状态）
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

            log.info("===========同步shopOrder====成功");
        } else {
            log.error("===========同步shopOrder====没有找到shopOrderItem");
        }
    }
}