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
public class CloudWarehousePushWork {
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

    public ResultVo<Long> pushOrderToCloudWarehouse(PushToCloudWarehouseOrderBo bo) {
        if (bo.getOrderId() == null || bo.getOrderId() <= 0)
            return ResultVo.error("缺少参数：orderId");
        if (bo.getWarehouseId() == null)
            return ResultVo.error("缺少参数：warehouseId");
        ErpWarehouse warehouse = warehouseMapper.selectById(bo.getWarehouseId());
        if (warehouse == null) return ResultVo.error("找不到仓库数据");

//        if(StringUtils.isEmpty(bo.getWarehouseType())) return ResultVo.error("仓库类型不能为空");
        if (warehouse.getType() != 2) return ResultVo.error("只允许推送给云仓类型的仓库");


        OOrder erpOrder = orderMapper.selectById(bo.getOrderId());
        if (erpOrder == null) {
            return ResultVo.error("找不到订单数据");
        } else if (erpOrder.getShipStatus() != 0) {
            return ResultVo.error("订单已经处理过了");
        } else if (erpOrder.getDistStatus() == 2) {
            return ResultVo.error("订单已经处理过了");
        }

        // update.setShipStatus(1);//发货状态（0未发货1以推送到供应商或已推送到云仓2已发货）
        //        update.setDistStatus(2);//发货分配状态（0未分配1部分分配2全部分配）
        if (bo.getItemList() == null || bo.getItemList().isEmpty()) return ResultVo.error("参数错误：缺少itemList");
        // 未处理的订单item
//        List<OOrderItem> oOrderItems = orderItemMapper.selectList(
//                new LambdaQueryWrapper<OOrderItem>()
//                        .eq(OOrderItem::getOrderId, erpOrder.getId())
//                        .eq(OOrderItem::getShipStatus, 0)//发货状态（0未发货1以推送到供应商或已推送到云仓2已发货）
//                        .eq(OOrderItem::getShipType, 0)//发货类型（0仓库发货；1供应商代发2云仓发货）
//        );
//        if (oOrderItems == null) return ResultVo.error("订单 item 数据错误，无法推送！");


        // 判断是否推送过
        List<OOrderStocking> oOrderStockings = new ArrayList<>();
        if (warehouse.getWarehouseType().equals(EnumWarehouseType.JDYC.getType())) {
            oOrderStockings = orderStockingMapper.selectList(new LambdaQueryWrapper<OOrderStocking>()
                    .eq(OOrderStocking::getOOrderId, erpOrder.getId())
                    .eq(StringUtils.hasText(bo.getShippingErpOrderCode()), OOrderStocking::getShippingErpOrderCode, bo.getShippingErpOrderCode())
                    .eq(StringUtils.hasText(bo.getShippingOrderCode()), OOrderStocking::getShippingOrderCode, bo.getShippingOrderCode())
                    .eq(OOrderStocking::getType, EnumShipType.JD_CLOUD_WAREHOUSE.getIndex())
                    .eq(OOrderStocking::getShipperId, bo.getWarehouseId())
            );
        } else if (warehouse.getWarehouseType().equals(EnumWarehouseType.JKYYC.getType())) {
            oOrderStockings = orderStockingMapper.selectList(new LambdaQueryWrapper<OOrderStocking>()
                    .eq(OOrderStocking::getOOrderId, erpOrder.getId())
                    .eq(StringUtils.hasText(bo.getShippingErpOrderCode()), OOrderStocking::getShippingErpOrderCode, bo.getShippingErpOrderCode())
                    .eq(StringUtils.hasText(bo.getShippingOrderCode()), OOrderStocking::getShippingOrderCode, bo.getShippingOrderCode())
                    .eq(OOrderStocking::getType, EnumShipType.JKY_CLOUD_WAREHOUSE.getIndex())
                    .eq(OOrderStocking::getShipperId, bo.getWarehouseId())
            );
        } else if (warehouse.getWarehouseType().equals(EnumWarehouseType.CLOUD.getType())) {
            oOrderStockings = orderStockingMapper.selectList(new LambdaQueryWrapper<OOrderStocking>()
                    .eq(OOrderStocking::getOOrderId, erpOrder.getId())
                    .eq(StringUtils.hasText(bo.getShippingErpOrderCode()), OOrderStocking::getShippingErpOrderCode, bo.getShippingErpOrderCode())
                    .eq(StringUtils.hasText(bo.getShippingOrderCode()), OOrderStocking::getShippingOrderCode, bo.getShippingOrderCode())
                    .eq(OOrderStocking::getType, EnumShipType.CLOUD_WAREHOUSE.getIndex())
                    .eq(OOrderStocking::getShipperId, bo.getWarehouseId())
            );
        }
        if (!oOrderStockings.isEmpty()) return ResultVo.error("订单处理数据已存在！请在已推送中处理！");
        Long shipOrderId = 0L;
        // 添加到发货单
        OOrderStocking stocking = new OOrderStocking();
        stocking.setShopId(erpOrder.getShopId());
        stocking.setShopType(erpOrder.getShopType());
        if (warehouse.getWarehouseType().equals(EnumWarehouseType.JDYC.getType())) {
            stocking.setType(EnumShipType.JD_CLOUD_WAREHOUSE.getIndex());
            stocking.setSendStatus(3);//发货状态1：待发货，2：已发货，3已推送
            if (bo.getPushStatus() != null && bo.getPushStatus().intValue() == 1) {
                stocking.setErpPushStatus(1);
                stocking.setErpPushResult("推送成功");
                if (StringUtils.hasText(bo.getShippingErpOrderCode())) {
                    stocking.setShippingErpOrderCode(bo.getShippingErpOrderCode());
                }
                if (StringUtils.hasText(bo.getShippingOrderCode())) {
                    stocking.setShippingOrderCode(bo.getShippingOrderCode());
                }
            } else {
                stocking.setErpPushStatus(0);
                stocking.setErpPushResult("等待接口推送");
            }
            stocking.setErpPushParam1(DateUtils.getCurrentDateTime());
        } else if (warehouse.getWarehouseType().equals(EnumWarehouseType.JKYYC.getType())) {
            stocking.setType(EnumShipType.JKY_CLOUD_WAREHOUSE.getIndex());
            stocking.setSendStatus(3);//发货状态1：待发货，2：已发货，3已推送
            if (bo.getPushStatus() != null && bo.getPushStatus().intValue() == 1) {
                stocking.setErpPushStatus(1);
                stocking.setErpPushResult("推送成功");
                if (StringUtils.hasText(bo.getShippingErpOrderCode())) {
                    stocking.setShippingErpOrderCode(bo.getShippingErpOrderCode());
                }
                if (StringUtils.hasText(bo.getShippingOrderCode())) {
                    stocking.setShippingOrderCode(bo.getShippingOrderCode());
                }
            } else {
                stocking.setErpPushStatus(0);
                stocking.setErpPushResult("等待接口推送");
            }
            stocking.setErpPushParam1(DateUtils.getCurrentDateTime());
        }
        else if(warehouse.getWarehouseType().equals(EnumWarehouseType.CLOUD.getType())){
            stocking.setType(EnumShipType.CLOUD_WAREHOUSE.getIndex());
            stocking.setSendStatus(0);//发货状态1：待发货，2：已发货，3已推送
            stocking.setErpPushStatus(1);
            stocking.setErpPushResult("SUCCESS");
            stocking.setErpPushParam1(DateUtils.getCurrentDateTime());
        }else{
            log.error("========云仓推送保存，不支持的云仓");
        }
        stocking.setShipperId(bo.getWarehouseId());//0自己发货
        stocking.setShipMode(0);
        stocking.setOOrderId(Long.parseLong(erpOrder.getId()));
        stocking.setOrderNum(erpOrder.getOrderNum());
        stocking.setOrderTime(erpOrder.getOrderTime());

        stocking.setRemark(erpOrder.getRemark());
        stocking.setBuyerMemo(erpOrder.getBuyerMemo());
        stocking.setSellerMemo(erpOrder.getSellerMemo());
        stocking.setOrderStatus(erpOrder.getOrderStatus());
        stocking.setWaybillStatus(0);//取号状态0未取号1已取号


        stocking.setPlatformNo(bo.getShopPlatformCode());
        stocking.setShopNo(bo.getShopNo());
        stocking.setStockingStatus(0);//状态0待备货1备货中2备货完成
        stocking.setCreateTime(LocalDateTime.now());
        stocking.setCreateBy("推送订单到云仓");

        stocking.setProvince(erpOrder.getProvince());
        stocking.setCity(erpOrder.getCity());
        stocking.setTown(erpOrder.getTown());
        stocking.setAddress(erpOrder.getAddress());
        stocking.setReceiverName(erpOrder.getReceiverName());
        stocking.setReceiverMobile(erpOrder.getReceiverMobile());

        stocking.setMerchantId(erpOrder.getMerchantId());
        stocking.setWarehouseType(warehouse.getWarehouseType());//发货仓库类型
        stocking.setWarehouseId(bo.getWarehouseId());//发货仓库ID(自有仓库或外部云仓id)
        stocking.setWarehouseName(warehouse.getWarehouseName());//发货仓库名
        stocking.setWarehouseNo(warehouse.getWarehouseNo());
        stocking.setShipperNo(bo.getShipperNo());
        orderStockingMapper.insert(stocking);
        shipOrderId = stocking.getId();
        for (var item : bo.getItemList()) {
            OOrderItem orderItem = orderItemMapper.selectById(item.getOrderItemId());
            if(orderItem==null) continue;
            // 添加备货清单item
            OOrderStockingItem listItem = new OOrderStockingItem();
            listItem.setMerchantId(erpOrder.getMerchantId());
            listItem.setShipOrderId(stocking.getId());
            listItem.setOrderNum(orderItem.getOrderNum());
            listItem.setSubOrderNum(orderItem.getSubOrderNum());
            listItem.setOOrderId(Long.parseLong(erpOrder.getId()));
            listItem.setOOrderItemId(Long.parseLong(orderItem.getId()));
            listItem.setSupplierId(stocking.getShipperId());
            listItem.setProductId(orderItem.getProductId());
            if(StringUtils.hasText(item.getPlatformSkuId())) {
                listItem.setSkuId(item.getPlatformSkuId());
            }else{
                listItem.setSkuId(orderItem.getSkuId());
            }

            // 如果是 CLOUD 云仓，查询商品是否存在 仓库商品表数据
            if(warehouse.getWarehouseType().equals(EnumWarehouseType.CLOUD.getType())) {
                Long goodsSkuId = 0L;
                Long goodsId = 0L;
                if (orderItem.getGoodsSkuId() != null && orderItem.getGoodsSkuId().longValue() > 0) {
                    goodsSkuId = orderItem.getGoodsSkuId();
                    goodsId = orderItem.getGoodsId();

                } else {
                    //判断第三方平台skuId是否绑定了商品库ID
                    var shopGoodsSkuMapping = shopGoodsSkuMappingService.selectByPlatformSkuId(orderItem.getSkuId(), orderItem.getShopId());
                    if (shopGoodsSkuMapping == null) {
                        TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
                        log.error("==映射关系中没有找到该商品====");
                        return ResultVo.error("映射关系中没有找到该商品");
                    } else {
                        goodsSkuId = shopGoodsSkuMapping.getErpGoodsSkuId();
                        goodsId = shopGoodsSkuMapping.getErpGoodsId();
                    }
                }
                listItem.setGoodsId(goodsId);
                listItem.setGoodsSkuId(goodsSkuId);
            }else{
                listItem.setGoodsId(orderItem.getGoodsId());
                listItem.setGoodsSkuId(orderItem.getGoodsSkuId());
            }
            listItem.setGoodsName(orderItem.getGoodsTitle());
            listItem.setGoodsImg(orderItem.getGoodsImg());
            listItem.setGoodsNum(orderItem.getGoodsNum());
            listItem.setSkuName(orderItem.getGoodsSpec());
            listItem.setSkuCode(orderItem.getSkuNum());
            listItem.setBarcode(orderItem.getBarcode());
            listItem.setQuantity(orderItem.getQuantity());
            listItem.setUnshippedQuantity(orderItem.getQuantity());
            listItem.setSendStatus(EnumShipStatus.NOT.getIndex());//发货状态 0：待发货 1：部分发货，2：全部发货，
            listItem.setRefundStatus(1);
            listItem.setWaybillStatus(0);//取号状态0未取号1已取号
            listItem.setStockingStatus(0);//状态0待备货1备货中2备货完成
            listItem.setOrderTime(erpOrder.getOrderTime());
            listItem.setCreateBy("手动发货");
            listItem.setCreateTime(LocalDateTime.now());
            orderStockingItemMapper.insert(listItem);

            // 更新订单item发货状态
            OOrderItem orderItemUpdate = new OOrderItem();
            orderItemUpdate.setId(orderItem.getId());
            orderItemUpdate.setUpdateBy("手动发货");
            orderItemUpdate.setUpdateTime(LocalDateTime.now());
            orderItemUpdate.setShipperId(warehouse.getId());//0自己，大于0发货供应商id或者云仓id
            orderItemUpdate.setShipperType(warehouse.getWarehouseType());
            orderItemUpdate.setShipperNo(warehouse.getWarehouseNo());
            orderItemUpdate.setShipperName(warehouse.getWarehouseName());
            orderItemUpdate.setShipStatus(1);//发货状态
            orderItemUpdate.setShipType(stocking.getType());//发货类型EnumShipType
            orderItemUpdate.setHasPushErp(1);
            orderItemMapper.updateById(orderItemUpdate);
        }

        if(erpOrder.getShopType()!=0) {
            // 添加店铺到仓库
            List<ErpWarehouseShop> erpWarehouseShops = erpWarehouseShopMapper.selectList(new LambdaQueryWrapper<ErpWarehouseShop>()
                    .eq(ErpWarehouseShop::getShopId, erpOrder.getShopId())
                    .eq(ErpWarehouseShop::getWarehouseId, warehouse.getId())
            );
            OShop oShop = oShopMapper.selectById(erpOrder.getShopId());
            if (oShop != null) {
                if (erpWarehouseShops.isEmpty()) {
                    // 没有    添加
                    ErpWarehouseShop warehouseShop = new ErpWarehouseShop();
                    warehouseShop.setWarehouseId(warehouse.getId());
                    warehouseShop.setShopId(erpOrder.getShopId());
                    warehouseShop.setShopType(erpOrder.getShopType());
                    warehouseShop.setOwnerType(1);
                    warehouseShop.setOwnerNo(erpOrder.getShopId().toString());
                    warehouseShop.setShopNo(erpOrder.getShopId().toString());
                    warehouseShop.setShopName(oShop.getName());
                    warehouseShop.setErpShopNo(oShop.getId().toString());
                    warehouseShop.setMerchantId(oShop.getMerchantId());
                    warehouseShop.setMerchantName(oShop.getMerchantName());
                    warehouseShop.setStatus("1");
                    warehouseShop.setShopContacts(oShop.getContact());
                    warehouseShop.setShopPhone(oShop.getPhone());
                    warehouseShop.setShopAddress(oShop.getAddress());
                    warehouseShop.setCreateTime(LocalDateTime.now());
                    erpWarehouseShopMapper.insert(warehouseShop);
                }
            }


        }
        //更新自己
//        OOrder update = new OOrder();
//        update.setId(erpOrder.getId());
////        update.setErpPushStatus(pushStatus);
////        update.setErpPushResult(pushResult);
////        update.setErpPushTime(LocalDateTime.now());
//
////        update.setShipStatus(1);//发货状态（0未发货1以推送到供应商或已推送到云仓2已发货）
//        update.setDistStatus(2);//发货分配状态（0未分配1部分分配2全部分配）
//        update.setUpdateTime(LocalDateTime.now());
//        update.setUpdateBy("推送到云仓");
//        orderMapper.updateById(update);
        // 更新订单库主表状态
        long count = orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>()
                .eq(OOrderItem::getOrderId, erpOrder.getId())
                .eq(OOrderItem::getRefundStatus, 1)
                .eq(OOrderItem::getShipStatus, 0)
        ).stream().count();
        if (count == 0) {
            // 表示全部分配了
            OOrder updateOrder = new OOrder();
            updateOrder.setId(erpOrder.getId());
            updateOrder.setDistStatus(2);//发货分配状态（0未分配1部分分配2全部分配）
            orderMapper.updateById(updateOrder);
        } else {
            // 表示部分分配了
            OOrder updateOrder = new OOrder();
            updateOrder.setId(erpOrder.getId());
            updateOrder.setDistStatus(1);//发货分配状态（0未分配1部分分配2全部分配）
            orderMapper.updateById(updateOrder);
        }

        return ResultVo.success(shipOrderId);
    }
}