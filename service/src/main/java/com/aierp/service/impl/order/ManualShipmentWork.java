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
public class ManualShipmentWork {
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

    public ResultVo<Long> localManualShipmentOrder(ErpOrderShipBo shipBo, String createBy) {
        if (!StringUtils.hasText(shipBo.getId()) || shipBo.getId().equals("0")) return ResultVo.error("缺少参数：id");
        if (shipBo.getWarehouseId() == null || shipBo.getWarehouseId() == 0) return ResultVo.error("缺少参数：warehouseId");
        if (!StringUtils.hasText(shipBo.getShippingCompany())) return ResultVo.error("请选择快递公司");
        if (!StringUtils.hasText(shipBo.getShippingNumber())) return ResultVo.error("请填写物流单号");

        OOrder erpOrder = orderMapper.selectById(shipBo.getId());
        if (erpOrder == null) {
            return ResultVo.error("找不到订单数据");
        } else if (erpOrder.getOrderStatus().intValue() != 1) {
            return ResultVo.error("订单状态不对，不允许发货");
        }
        if (erpOrder.getShipStatus() != 0) {
            return ResultVo.error("订单已发货，不允许手动发货");
        }
        // 查询仓库
        var warehouse = warehouseMapper.selectById(shipBo.getWarehouseId());
        if (warehouse == null) return ResultVo.error("找不到仓库信息，无法发货");
        else if(warehouse.getType()==null||warehouse.getType()!=1) return ResultVo.error("这里仅处理本地仓发货，仓库不是本地仓");

        ErpLogisticsCompany erpLogisticsCompany = erpLogisticsCompanyMapper.selectById(shipBo.getShippingCompany());
        if (erpLogisticsCompany == null) return ResultVo.error("快递公司选择错误");

        // 自己发货的list
        List<OOrderItem> oOrderItems = orderItemMapper.selectList(
                new LambdaQueryWrapper<OOrderItem>()
                        .eq(OOrderItem::getOrderId, erpOrder.getId())
                        .eq(OOrderItem::getShipStatus, 0)//发货状态（0未发货1以推送到供应商或已推送到云仓2已发货）
                        .eq(OOrderItem::getShipType, EnumShipType.LOCAL.getIndex())//发货类型（0仓库发货；1供应商代发2云仓发货）
        );
        if (oOrderItems == null || oOrderItems.isEmpty()) return ResultVo.error("订单 item 数据错误，无法发货！");
        String subOrderNums = oOrderItems.stream()
                .map(OOrderItem::getSubOrderNum)
                .collect(Collectors.joining(","));

        // 添加到备货单
        OOrderStocking stocking = new OOrderStocking();
        stocking.setShopType(erpOrder.getShopType());
        stocking.setType(EnumShipType.LOCAL.getIndex());//类型：
        stocking.setShipperId(0L);//0自己发货
        stocking.setShipMode(0);
        stocking.setOOrderId(Long.parseLong(erpOrder.getId()));
        stocking.setOrderNum(erpOrder.getOrderNum());
        stocking.setOrderTime(erpOrder.getOrderTime());
        stocking.setSendStatus(2);//发货状态1：待发货，2：已发货，3已推送
        stocking.setRemark(erpOrder.getRemark());
        stocking.setBuyerMemo(erpOrder.getBuyerMemo());
        stocking.setSellerMemo(erpOrder.getSellerMemo());
        stocking.setShippingTime(LocalDateTime.now());
        stocking.setShippingCompany(erpLogisticsCompany.getName());
        stocking.setShippingNumber(shipBo.getShippingNumber());
        stocking.setOrderStatus(erpOrder.getOrderStatus());
        stocking.setWaybillStatus(0);//取号状态0未取号1已取号
        stocking.setStockingStatus(0);//状态0待备货1备货中2备货完成
        stocking.setCreateTime(LocalDateTime.now());
        stocking.setCreateBy("本地手动发货");
        stocking.setProvince(erpOrder.getProvince());
        stocking.setCity(erpOrder.getCity());
        stocking.setTown(erpOrder.getTown());
        stocking.setAddress(erpOrder.getAddress());
        stocking.setReceiverName(erpOrder.getReceiverName());
        stocking.setReceiverMobile(erpOrder.getReceiverMobile());

        // 谁发货，备货单就是谁的
        stocking.setMerchantId(warehouse.getMerchantId());
        stocking.setShopId(warehouse.getShopId());
        stocking.setWarehouseType(warehouse.getWarehouseType());
        stocking.setWarehouseId(warehouse.getId());//发货仓库ID(自有仓库或外部云仓id)
        stocking.setWarehouseName(warehouse.getWarehouseName());//发货仓库名
        orderStockingMapper.insert(stocking);

        // 添加发货记录
//        OShipment erpShipment = new OShipment();
//        erpShipment.setShopId(erpOrder.getShopId());
//        erpShipment.setShopType(erpOrder.getShopType());
//        erpShipment.setType(EnumShipType.LOCAL.getIndex());
//        erpShipment.setShipMode(0);
//        erpShipment.setMerchantId(erpOrder.getMerchantId());
//        erpShipment.setOrderNums(erpOrder.getOrderNum());
//        erpShipment.setSubOrderNums(subOrderNums);
//        erpShipment.setShippingType(1);//发货类型（1订单发货2商品补发3商品换货）
//        erpShipment.setReceiverName(erpOrder.getReceiverName());
//        erpShipment.setReceiverMobile(erpOrder.getReceiverMobile());
//        erpShipment.setProvince(erpOrder.getProvince());
//        erpShipment.setCity(erpOrder.getCity());
//        erpShipment.setTown(erpOrder.getTown());
//        erpShipment.setAddress(erpOrder.getAddress());
//        erpShipment.setLogisticsCompany(erpLogisticsCompany.getName());
//        erpShipment.setLogisticsCompanyCode(erpLogisticsCompany.getCode());
//        erpShipment.setWaybillCode(shipBo.getShippingNumber());
////        erpShipment.setShipFee(shipBo.getShippingCost());
//        erpShipment.setShippingTime(LocalDateTime.now());
//        erpShipment.setShippingOperator(shipBo.getShippingMan());
//        erpShipment.setShippingStatus(1);//物流状态（1运输中2已完成）
//
//        erpShipment.setPackageHeight(shipBo.getHeight());
//        erpShipment.setPackageWeight(shipBo.getWeight());
//        erpShipment.setPackageLength(shipBo.getLength());
//        erpShipment.setPackageWidth(shipBo.getWidth());
//        erpShipment.setPackageOperator(shipBo.getShippingMan());
//        erpShipment.setPackageTime(LocalDateTime.now());
//        erpShipment.setPackages(JSONObject.toJSONString(oOrderItems));
//        erpShipment.setRemark(shipBo.getRemark());
//        erpShipment.setCreateBy(createBy);
//        erpShipment.setCreateTime(LocalDateTime.now());
//        erpShipment.setShipperId(0L);//总部自己发货
//        shipmentMapper.insert(erpShipment);


        for (OOrderItem orderItem : oOrderItems) {
            // 添加备货清单item
            OOrderStockingItem listItem = new OOrderStockingItem();
            // 谁发货 备货单就是谁的
            listItem.setMerchantId(stocking.getMerchantId());
            listItem.setWarehouseId(stocking.getWarehouseId());
            listItem.setWarehouseName(stocking.getWarehouseName());
            listItem.setWarehouseType(stocking.getWarehouseType());

            listItem.setShipOrderId(stocking.getId());
            listItem.setOrderNum(orderItem.getOrderNum());
            listItem.setSubOrderNum(orderItem.getSubOrderNum());
            listItem.setOOrderId(Long.parseLong(erpOrder.getId()));
            listItem.setOOrderItemId(Long.parseLong(orderItem.getId()));
            listItem.setSupplierId(0L);
            listItem.setProductId(orderItem.getProductId());
            listItem.setSkuId(orderItem.getSkuId());
            listItem.setGoodsId(orderItem.getGoodsId());
            listItem.setGoodsSkuId(orderItem.getGoodsSkuId());
            listItem.setGoodsName(orderItem.getGoodsTitle());
            listItem.setGoodsImg(orderItem.getGoodsImg());
            listItem.setGoodsNum(orderItem.getGoodsNum());
            listItem.setSkuName(orderItem.getGoodsSpec());
            listItem.setSkuCode(orderItem.getSkuNum());
            listItem.setBarcode(orderItem.getBarcode());
            listItem.setQuantity(orderItem.getQuantity());
            listItem.setUnshippedQuantity(orderItem.getQuantity());
            listItem.setSendStatus(EnumShipStatus.NOT.getIndex());//发货状态 0：待发货 1：部分发货，2：全部发货
            listItem.setRefundStatus(1);
            listItem.setWaybillStatus(0);//取号状态0未取号1已取号
            listItem.setStockingStatus(0);//状态0待备货1备货中2备货完成
            listItem.setOrderTime(erpOrder.getOrderTime());
            listItem.setCreateBy("本地手动发货");
            listItem.setCreateTime(LocalDateTime.now());
            orderStockingItemMapper.insert(listItem);
//            // 添加发货明细
//            OShipmentItem erpShipmentItem = new OShipmentItem();
//            erpShipmentItem.setShippingId(erpShipment.getId());
//            erpShipmentItem.setOrderId(orderItem.getOrderId());
//            erpShipmentItem.setOrderNum(orderItem.getOrderNum());
//            erpShipmentItem.setOrderItemId(orderItem.getId());
//            erpShipmentItem.setSubOrderNum(orderItem.getSubOrderNum());
//            shipmentItemMapper.insert(erpShipmentItem);

            // 更新订单item发货状态
            OOrderItem orderItemUpdate = new OOrderItem();
            orderItemUpdate.setId(orderItem.getId());
            orderItemUpdate.setUpdateBy("本地手动发货");
            orderItemUpdate.setUpdateTime(LocalDateTime.now());
            orderItemUpdate.setShipStatus(2);//发货状态（0未发货1以推送到供应商或已推送到云仓2已发货）
            orderItemUpdate.setShipType(EnumShipType.LOCAL.getIndex());//发货类型
            orderItemUpdate.setWaybillCode(shipBo.getShippingNumber());
            orderItemUpdate.setWaybillCompany(erpLogisticsCompany.getName());
            orderItemMapper.updateById(orderItemUpdate);

            // 更新店铺子订单
            if( erpOrder.getShopType().intValue() == EnumShopType.ERP_ORDER.getIndex()){
                // 更新子订单
                ErpSalesOrderItem erpSalesOrderItemUpdate = new ErpSalesOrderItem();
                erpSalesOrderItemUpdate.setOrderStatus(2);
                erpSalesOrderItemUpdate.setShipStatus(2);
                erpSalesOrderItemUpdate.setUpdateTime(LocalDateTime.now());
                erpSalesOrderItemUpdate.setUpdateBy("本地手动发货");
                erpSalesOrderItemMapper.update(erpSalesOrderItemUpdate,new LambdaQueryWrapper<ErpSalesOrderItem>().eq(ErpSalesOrderItem::getSubOrderNum, orderItem.getSubOrderNum()));
            }
            //else if(erpOrder.getShopType().intValue() == EnumShopType.TANG_LANG.getIndex() || erpOrder.getShopType().intValue() == EnumShopType.OFFLINE.getIndex()){
            else{
                ShopOrderItem shopOrderItemUpdate = new ShopOrderItem();
                shopOrderItemUpdate.setOrderStatus(2);
                shopOrderItemUpdate.setShipStatus(2);
                shopOrderItemUpdate.setLogisticsCode(shipBo.getShippingNumber());
                shopOrderItemUpdate.setLogisticsCompany(erpLogisticsCompany.getName());
                shopOrderItemUpdate.setUpdateBy("本地手动发货");
                shopOrderItemUpdate.setUpdateOn(LocalDateTime.now());
                shopOrderItemMapper.update(shopOrderItemUpdate,new LambdaQueryWrapper<ShopOrderItem>().eq(ShopOrderItem::getSubOrderId, orderItem.getSubOrderNum()));
            }
        }


        // 更新状态、发货方式
        OOrder update = new OOrder();
        update.setId(erpOrder.getId());
        update.setShipStatus(EnumShipStatus.ALL.getIndex());
        update.setOrderStatus(2);
        update.setWaybillCode(shipBo.getShippingNumber());
        update.setWaybillCompany(erpLogisticsCompany.getName());
        update.setUpdateTime(LocalDateTime.now());
        update.setUpdateBy("本地手动发货");
        orderMapper.updateById(update);

        // 更新店铺订单
        if( erpOrder.getShopType().intValue() == EnumShopType.ERP_ORDER.getIndex()){
            // 销售订单
            List<ErpSalesOrder> erpSalesOrders = erpSalesOrderMapper.selectList(
                    new LambdaQueryWrapper<ErpSalesOrder>()
//                    .eq(OfflineOrder::getShopId, erpOrder.getShopId())
                            .eq(ErpSalesOrder::getOrderNum, erpOrder.getOrderNum()));
            if(!erpSalesOrders.isEmpty()){
                for(var off : erpSalesOrders) {
                    if (off.getOrderStatus() == 1) {
                        log.info("========ERP销售订单待发货状态=====更新发货状态=====");
                        ErpSalesOrder erpSalesOrderUpdate = new ErpSalesOrder();
                        erpSalesOrderUpdate.setId(off.getId());
                        erpSalesOrderUpdate.setOrderStatus(2);
                        erpSalesOrderUpdate.setUpdateBy("本地手动发货");
                        erpSalesOrderUpdate.setUpdateTime(LocalDateTime.now());
                        erpSalesOrderUpdate.setShipType(0);
                        erpSalesOrderUpdate.setShippingTime(LocalDateTime.now());
                        erpSalesOrderUpdate.setShippingNumber(shipBo.getShippingNumber());
                        erpSalesOrderUpdate.setShippingCompany(erpLogisticsCompany.getName());
                        erpSalesOrderMapper.updateById(erpSalesOrderUpdate);

//                        // 更新子订单
//                        OfflineOrderItem orderItemUpdate = new OfflineOrderItem();
//                        orderItemUpdate.setOrderStatus(2);
//                        orderItemUpdate.setUpdateTime(LocalDateTime.now());
//                        orderItemUpdate.setUpdateBy("手动发货");
//                        offlineOrderItemMapper.update(orderItemUpdate,new LambdaQueryWrapper<OfflineOrderItem>().eq(OfflineOrderItem::getOrderId, offlineOrderUpdate.getId()));
                    }else{
                        log.info("==========ERP销售订单不是待发货状态==========不更新");
                    }
                }
            }
        }
//        else  if(erpOrder.getShopType().intValue() == EnumShopType.TANG_LANG.getIndex() || erpOrder.getShopType().intValue() == EnumShopType.OFFLINE.getIndex()){
        else{
            // 之前的螳螂系统的发货订单保存在shopOrder，现在是所有店铺订单都保存到shopOrder，所以发货都更新shopOrder表
            List<ShopOrder> shopOrders = shopOrderService.list(new LambdaQueryWrapper<ShopOrder>()
                    .eq(ShopOrder::getShopType, erpOrder.getShopType())
                    .eq(ShopOrder::getShopId, erpOrder.getShopId())
                    .eq(ShopOrder::getOrderId, erpOrder.getOrderNum()));

            if(!shopOrders.isEmpty()){
                for(var sh:shopOrders){
                    ShopOrder shopOrderUpdate = new ShopOrder();
                    shopOrderUpdate.setErpShipTime(LocalDateTime.now());
                    shopOrderUpdate.setErpShipStatus(1);
                    if(sh.getOrderStatus() == 1){
                        shopOrderUpdate.setOrderStatus(2);
                    }
                    shopOrderUpdate.setErpShipCompany(erpLogisticsCompany.getName());
                    shopOrderUpdate.setErpShipCode(shipBo.getShippingNumber());
                    shopOrderUpdate.setUpdateOn(LocalDateTime.now());
                    shopOrderUpdate.setId(sh.getId());
                    shopOrderService.updateById(shopOrderUpdate);
                }
            }
        }

        return ResultVo.success(stocking.getId());
    }
}