package com.aierp.service.impl.stocking;

import com.aierp.common.DateHelper;
import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import com.aierp.enums.*;
import com.aierp.mapper.*;
import com.aierp.model.bo.SupplierShipConfirmRequest;
import com.aierp.model.entity.*;
import com.aierp.model.bo.StockingOrderBo;
import com.aierp.model.bo.WarehouseManualShipOrderBo;
import com.aierp.model.vo.PushOrderToShipperResult;
import com.aierp.request.ShipRecordQueryRequest;
import com.aierp.request.SupplierShipOrderSearchRequest;
import com.aierp.service.*;
import com.aierp.common.utils.DateUtils;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.util.StringUtils;
import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class JdlDeliveryUpdateWork {
    private final OOrderItemService orderItemService;
    private final OOrderService orderService;
    private final OGoodsSkuService goodsSkuService;
    private final OGoodsService goodsService;
    private final OShopService shopService;
    private final ErpMerchantService merchantService;
    private final OOrderStockingMapper shipOrderMapper;
    private final OOrderStockingItemService shipOrderItemService;
    private final ErpSupplierService supplierService;
    private final ErpSalesOrderMapper erpSalesOrderMapper;
    private final ErpSalesOrderItemMapper erpSalesOrderItemMapper;
    private final ShopOrderService shopOrderService;
    private final ShopOrderItemMapper shopOrderItemMapper;
    private final ShopGoodsSkuService shopGoodsSkuMappingService;
    private final ErpWarehouseService erpWarehouseService;
    private final ErpSupplierCustomerMapper supplierCustomerMapper;
    private final ErpSupplierProductItemService supplierProductItemService;
    private final ErpSupplierProductItemMapper supplierProductItemMapper;

    public ResultVo<Long> updateJdlDeliveryOrderInfo(String deliveryOrderId, String logisticsCode, String logisticsName, String waybillCode) {
        log.info("=========更新京东云仓发货订单信息");

        LambdaQueryWrapper<OOrderStocking> qw = new LambdaQueryWrapper<OOrderStocking>()
                .eq(OOrderStocking::getShippingOrderCode, deliveryOrderId)
                .eq(OOrderStocking::getWarehouseType, EnumWarehouseType.JDYC.getType());

        List<OOrderStocking> oOrderStockings = shipOrderMapper.selectList(qw);
        if(oOrderStockings!=null && oOrderStockings.size()>0){
            for(OOrderStocking oOrderStocking:oOrderStockings){

                OOrderStocking update = new OOrderStocking();
                update.setId(oOrderStocking.getId());
                update.setShippingCompany(logisticsName);
                update.setShippingCompanyCode(logisticsCode);
                update.setShippingNumber(waybillCode);
                update.setShippingTime(LocalDateTime.now());
                update.setWaybillCode(waybillCode);
                update.setWaybillCompany(logisticsName);
                update.setWaybillStatus(1);
                update.setSendStatus(EnumShipStatus.ALL.getIndex());
                update.setOrderStatus(EnumOOrderStatus.SHIPPED.getIndex());
                update.setUpdateTime(LocalDateTime.now());
                update.setUpdateBy("京东云仓发货物流回传");
                shipOrderMapper.updateById(update);
                //查询发货item
                List<OOrderStockingItem> shipItem = shipOrderItemService.list(new LambdaQueryWrapper<OOrderStockingItem>().eq(OOrderStockingItem::getShipOrderId, oOrderStocking.getId()));
                if(shipItem!=null && shipItem.size()>0){
                    for(OOrderStockingItem oOrderStockingItem:shipItem){
                        // 更新发货item
                        OOrderStockingItem updateItem = new OOrderStockingItem();
                        updateItem.setId(oOrderStockingItem.getId());
                        updateItem.setSendStatus(EnumShipStatus.ALL.getIndex());
                        updateItem.setWaybillCode(waybillCode);
                        updateItem.setUpdateTime(LocalDateTime.now());
                        updateItem.setUpdateBy("京东云仓发货物流同步");
                        shipOrderItemService.updateById(updateItem);

                        // 更新orderItem发货状态
                        OOrderItem oOrderItem = new OOrderItem();
                        oOrderItem.setId(oOrderStockingItem.getOOrderItemId().toString());
                        oOrderItem.setShipStatus(EnumShipStatus.ALL.getIndex());//发货状态 0 待发货 1部分发货 2全部发货
                        oOrderItem.setWaybillCode(waybillCode);
                        oOrderItem.setWaybillCompany(logisticsName);
                        oOrderItem.setUpdateTime(LocalDateTime.now());
                        oOrderItem.setUpdateBy("京东云仓发货物流同步");
                        orderItemService.updateById(oOrderItem);

                        // 更新原始订单item状态
                        if(oOrderStocking.getShopType().intValue() == EnumShopType.ERP_ORDER.getIndex()){
                            // 更新销售订单item状态
                            ErpSalesOrderItem erpSalesOrderItem =new ErpSalesOrderItem();
                            erpSalesOrderItem.setOrderStatus(EnumOOrderStatus.SHIPPED.getIndex());
                            erpSalesOrderItem.setUpdateBy("京东云仓发货物流回传");
                            erpSalesOrderItem.setUpdateTime(LocalDateTime.now());
                            erpSalesOrderItemMapper.update(erpSalesOrderItem,new LambdaQueryWrapper<ErpSalesOrderItem>().eq(ErpSalesOrderItem::getSubOrderNum,oOrderStockingItem.getSubOrderNum()));
                        }else  if(oOrderStocking.getShopType().intValue() == EnumShopType.TANG_LANG.getIndex() || oOrderStocking.getShopType().intValue() == EnumShopType.OFFLINE.getIndex()){
                            ShopOrderItem shopOrderItem=new ShopOrderItem();
                            shopOrderItem.setOrderStatus(EnumOOrderStatus.SHIPPED.getIndex());
                            shopOrderItem.setUpdateOn(LocalDateTime.now());
                            shopOrderItem.setUpdateBy("京东云仓发货物流回传");
                            shopOrderItemMapper.update(shopOrderItem,new LambdaQueryWrapper<ShopOrderItem>().eq(ShopOrderItem::getSubOrderId,oOrderStockingItem.getSubOrderNum()));
                        }
                    }
                }
                // 更新订单状态o_order
                OOrder erpOrder = orderService.getById(oOrderStocking.getOOrderId());
                if(erpOrder!=null&&erpOrder.getOrderStatus().intValue()==1){
                    // 查询是否全部发货了
                    List<OOrderItem> oOrderItemList = orderItemService.list(new LambdaQueryWrapper<OOrderItem>()
                            .eq(OOrderItem::getOrderId, oOrderStocking.getOOrderId())
                            .lt(OOrderItem::getShipStatus, EnumShipStatus.ALL.getIndex()));//小于2

                    if(oOrderItemList!=null && oOrderItemList.size()>0){
                        // 部分发货
                        OOrder oOrder = new OOrder();
                        oOrder.setId(oOrderStocking.getOOrderId().toString());
                        oOrder.setShipStatus( EnumShipStatus.BU_FEN.getIndex());//发货状态 0 待发货 1部分发货 2全部发货
                        oOrder.setWaybillCode(waybillCode);
                        oOrder.setWaybillCompany(logisticsName);
                        oOrder.setOrderStatus(EnumOOrderStatus.SHIPPED_BF.getIndex());//订单状态0：新订单，1：待发货，2：已发货，3：已完成，11已取消；12退款中；21待付款；22锁定，29删除，31售后中，101部分发货
                        oOrder.setUpdateTime(LocalDateTime.now());
                        oOrder.setUpdateBy("京东云仓发货物流同步");
                        orderService.updateById(oOrder);

                        // 更新店铺订单（仅线下订单、螳螂订单）
                        // 更新店铺订单
                        if(erpOrder.getShopType().intValue() == EnumShopType.ERP_ORDER.getIndex()){
                            // 销售订单
                            List<ErpSalesOrder> erpSalesOrders = erpSalesOrderMapper.selectList(
                                    new LambdaQueryWrapper<ErpSalesOrder>()
//                                .eq(OfflineOrder::getShopId, erpOrder.getShopId())
                                            .eq(ErpSalesOrder::getOrderNum, erpOrder.getOrderNum()));
                            if(!erpSalesOrders.isEmpty()){
                                for(var off : erpSalesOrders) {
                                    log.info("========ERP销售订单待发货状态=====更新发货状态=====");
                                    ErpSalesOrder erpSalesOrderUpdate = new ErpSalesOrder();
                                    erpSalesOrderUpdate.setId(off.getId());
                                    if (off.getOrderStatus() == EnumOOrderStatus.WAIT_SHIP.getIndex() ) {
                                        erpSalesOrderUpdate.setOrderStatus(EnumShipStatus.BU_FEN.getIndex());
                                    }
                                    erpSalesOrderUpdate.setUpdateBy("仓库发货手动确认-部分发货");
                                    erpSalesOrderUpdate.setUpdateTime(LocalDateTime.now());
                                    erpSalesOrderUpdate.setShipType(oOrderStocking.getType());
                                    erpSalesOrderUpdate.setShippingTime(LocalDateTime.now());
                                    erpSalesOrderUpdate.setShippingNumber(waybillCode);
                                    erpSalesOrderUpdate.setShippingCompany(logisticsName);
                                    erpSalesOrderMapper.updateById(erpSalesOrderUpdate);
                                }
                            }
                        }else  if(erpOrder.getShopType().intValue() == EnumShopType.TANG_LANG.getIndex() || erpOrder.getShopType().intValue() == EnumShopType.OFFLINE.getIndex()){
                            // 螳螂系统的发货
                            List<ShopOrder> shopOrders = shopOrderService.list(new LambdaQueryWrapper<ShopOrder>()
                                    .eq(ShopOrder::getShopType, erpOrder.getShopType())
                                    .eq(ShopOrder::getShopId, erpOrder.getShopId())
                                    .eq(ShopOrder::getOrderId, erpOrder.getOrderNum()));

                            if(!shopOrders.isEmpty()){
                                for(var sh:shopOrders){
                                    log.info("========TANGLANG&OFFLINE订单状态更新=====");
                                    ShopOrder shopOrderUpdate = new ShopOrder();
                                    shopOrderUpdate.setErpShipTime(LocalDateTime.now());
                                    shopOrderUpdate.setErpShipStatus(EnumShipStatus.BU_FEN.getIndex());//发货状态 0 待发货 1 部分发货 2全部发货
                                    if (sh.getOrderStatus() == EnumOOrderStatus.WAIT_SHIP.getIndex()) {
                                        shopOrderUpdate.setOrderStatus(EnumShipStatus.BU_FEN.getIndex());
                                    }
                                    shopOrderUpdate.setErpShipTime(LocalDateTime.now());
                                    shopOrderUpdate.setErpShipCompany(logisticsName);
                                    shopOrderUpdate.setErpShipCode(waybillCode);
                                    shopOrderUpdate.setUpdateOn(LocalDateTime.now());
                                    shopOrderUpdate.setId(sh.getId());
                                    shopOrderService.updateById(shopOrderUpdate);
                                }
                            }
                        }
                    }else{
                        // 全部发货
                        OOrder oOrder = new OOrder();
                        oOrder.setId(oOrderStocking.getOOrderId().toString());
                        oOrder.setOrderStatus(EnumOOrderStatus.SHIPPED.getIndex());//订单状态0：新订单，1：待发货，2：已发货，3：已完成，11已取消；12退款中；21待付款；22锁定，29删除，31售后中，101部分发货
                        oOrder.setShipStatus(EnumShipStatus.ALL.getIndex());//发货状态 0 待发货 1部分发货 2全部发货
                        oOrder.setWaybillCode(waybillCode);
                        oOrder.setWaybillCompany(logisticsName);
                        oOrder.setUpdateTime(LocalDateTime.now());
                        oOrder.setUpdateBy("京东云仓发货物流同步");
                        orderService.updateById(oOrder);

                        // 更新店铺订单（仅线下订单、螳螂订单）
                        // 更新店铺订单
                        if(erpOrder.getShopType().intValue() == EnumShopType.ERP_ORDER.getIndex()){
                            // 销售订单
                            List<ErpSalesOrder> erpSalesOrders = erpSalesOrderMapper.selectList(
                                    new LambdaQueryWrapper<ErpSalesOrder>()
//                                .eq(OfflineOrder::getShopId, erpOrder.getShopId())
                                            .eq(ErpSalesOrder::getOrderNum, erpOrder.getOrderNum()));
                            if(!erpSalesOrders.isEmpty()){
                                for(var off : erpSalesOrders) {

                                    log.info("========ERP销售订单待发货状态=====更新发货状态=====");
                                    ErpSalesOrder erpSalesOrderUpdate = new ErpSalesOrder();
                                    erpSalesOrderUpdate.setId(off.getId());
                                    if (off.getOrderStatus() == EnumOOrderStatus.WAIT_SHIP.getIndex() || off.getOrderStatus() == EnumOOrderStatus.SHIPPED_BF.getIndex()) {
                                        erpSalesOrderUpdate.setOrderStatus(EnumOOrderStatus.SHIPPED.getIndex());
                                    }
                                    erpSalesOrderUpdate.setUpdateBy("仓库发货手动确认-全部发货完成");
                                    erpSalesOrderUpdate.setUpdateTime(LocalDateTime.now());
                                    erpSalesOrderUpdate.setShipType(oOrderStocking.getType());
                                    erpSalesOrderUpdate.setShippingTime(LocalDateTime.now());
                                    erpSalesOrderUpdate.setShippingNumber(waybillCode);
                                    erpSalesOrderUpdate.setShippingCompany(logisticsName);
                                    erpSalesOrderMapper.updateById(erpSalesOrderUpdate);

                                }
                            }
                        }else  if(erpOrder.getShopType().intValue() == EnumShopType.TANG_LANG.getIndex() || erpOrder.getShopType().intValue() == EnumShopType.OFFLINE.getIndex()){
                            // 螳螂系统的发货
                            List<ShopOrder> shopOrders = shopOrderService.list(new LambdaQueryWrapper<ShopOrder>()
                                    .eq(ShopOrder::getShopType, erpOrder.getShopType())
                                    .eq(ShopOrder::getShopId, erpOrder.getShopId())
                                    .eq(ShopOrder::getOrderId, erpOrder.getOrderNum()));

                            if(!shopOrders.isEmpty()){
                                for(var sh:shopOrders){
                                    log.info("========TANGLANG&OFFLINE订单状态更新=====");
                                    ShopOrder shopOrderUpdate = new ShopOrder();
                                    shopOrderUpdate.setErpShipTime(LocalDateTime.now());
                                    shopOrderUpdate.setErpShipStatus(EnumShipStatus.ALL.getIndex());//发货状态 0 待发货 1 部分发货 2全部发货
                                    if (sh.getOrderStatus() == EnumOOrderStatus.WAIT_SHIP.getIndex()||sh.getOrderStatus() == EnumOOrderStatus.SHIPPED_BF.getIndex()) {
                                        shopOrderUpdate.setOrderStatus(EnumOOrderStatus.SHIPPED.getIndex());
                                    }
                                    shopOrderUpdate.setErpShipTime(LocalDateTime.now());
                                    shopOrderUpdate.setErpShipCompany(logisticsName);
                                    shopOrderUpdate.setErpShipCode(waybillCode);
                                    shopOrderUpdate.setUpdateOn(LocalDateTime.now());
                                    shopOrderUpdate.setId(sh.getId());
                                    shopOrderService.updateById(shopOrderUpdate);
                                }
                            }
                        }
                    }
                }

                // 更新订单状态oms_shop_order
//                if(oOrderStocking.getShopType().intValue()==EnumShopType.TANG_LANG.getIndex()){
//                    // 螳螂系统，查找oms_shop_order表
//                    List<ShopOrder> shopOrders = shopOrderService.list(new LambdaQueryWrapper<ShopOrder>()
//                            .eq(ShopOrder::getOrderId, oOrderStocking.getOrderNum())
//                            .eq(ShopOrder::getShopId, oOrderStocking.getShopId())
//                            );
//
//                    if(shopOrders!=null && shopOrders.size()>0){
//                        for(ShopOrder shopOrder:shopOrders){
//                            if(shopOrder.getOrderStatus().intValue()==1){
//                                ShopOrder updateOrder = new ShopOrder();
//                                updateOrder.setId(shopOrder.getId());
//                                updateOrder.setOrderStatus(2);
//                                updateOrder.setErpShipStatus(1);//erp发货状态0未发货1已发货
//                                updateOrder.setErpShipTime(LocalDateTime.now());
//                                updateOrder.setErpShipCompany(logisticsName);
//                                updateOrder.setErpShipCode(waybillCode);
//                                shopOrderService.updateById(updateOrder);
//                            }
//                        }
//                    }
//                }else if(oOrderStocking.getShopType().intValue() == EnumShopType.ERP_ORDER.getIndex()){
//                    // 销售订单
//                    List<OfflineOrder> offlineOrders = offlineOrderMapper.selectList(
//                            new LambdaQueryWrapper<OfflineOrder>()
////                                .eq(OfflineOrder::getShopId, erpOrder.getShopId())
//                                    .eq(OfflineOrder::getOrderNum, oOrderStocking.getOrderNum())
//                    );
//                    if(!offlineOrders.isEmpty()){
//                        for(var off : offlineOrders){
//                            if (off.getOrderStatus() == 1) {
//                                log.info("========ERP销售订单待发货状态=====更新发货状态=====");
//                                OfflineOrder offlineOrderUpdate = new OfflineOrder();
//                                offlineOrderUpdate.setId(off.getId());
//                                offlineOrderUpdate.setOrderStatus(2);
//                                offlineOrderUpdate.setUpdateBy("京东云仓发货物流回传");
//                                offlineOrderUpdate.setUpdateTime(LocalDateTime.now());
//                                offlineOrderUpdate.setShipType(oOrderStocking.getType());
//                                offlineOrderUpdate.setShippingTime(LocalDateTime.now());
//                                offlineOrderUpdate.setShippingNumber(waybillCode);
//                                offlineOrderUpdate.setShippingCompany(logisticsName);
//                                offlineOrderMapper.updateById(offlineOrderUpdate);
//                            }else{
//                                log.info("==========ERP销售订单不是待发货状态==========不更新");
//                            }
//                        }
//                    }
//                }
            }
        }
        log.info("=========更新京东云仓发货订单信息=========SUCCESS");
        return ResultVo.success();
    }
}