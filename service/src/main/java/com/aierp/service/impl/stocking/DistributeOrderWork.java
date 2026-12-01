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
public class DistributeOrderWork {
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

    public ResultVo<Long> distributeOrderToSupplierShip(Long orderId,Long supplierId) {
        OOrder oOrder1 = orderService.getById(orderId);
        if (oOrder1 == null) return ResultVo.error("订单不存在");
        else if (oOrder1.getOrderStatus().intValue() != 1) {
            return ResultVo.error("订单状态不能发货");
        }
        if (oOrder1.getDistStatus().intValue() == 2) return ResultVo.error("订单已全部分配");
        // 查询出未被分配的订单item
        List<OOrderItem> oOrderItems = orderItemService.list(new LambdaQueryWrapper<OOrderItem>()
                .eq(OOrderItem::getOrderId, oOrder1.getId())
                .eq(OOrderItem::getRefundStatus, 1)
                .eq(OOrderItem::getShipStatus, 0)
        );
        if (oOrderItems.isEmpty()) {
            log.error("没有找到需要分配的item");
            return ResultVo.error("没有需要分配的item");
        }

        ErpSupplier supplier = supplierService.getById(supplierId);
        if (supplier == null) return ResultVo.error("供应商不存在");
        else if(supplier.getIsShipper()!=1) return ResultVo.error("供应商不支持发货");
        else if (supplier.getWarehouseId()==null||supplier.getWarehouseId()<=0) return ResultVo.error("供应商未设置发货仓库");

        ErpWarehouse warehouse = erpWarehouseService.getById(supplier.getWarehouseId());
        if(warehouse==null) return ResultVo.error("仓库不存在");

        int fail = 0;
        int success = 0;
        int exist = 0;
        // 组合供应商发货的orderItem
        List<OOrderStockingItem> shipOrderItemAllList = new ArrayList<>();

        for (OOrderItem item : oOrderItems) {
            Long goodsId = item.getGoodsId();
            Long goodsSkuId = item.getGoodsSkuId();
            if (item.getGoodsSkuId() != null && item.getGoodsSkuId().longValue() > 0) {
                goodsSkuId = item.getGoodsSkuId();
                goodsId = item.getGoodsId();
            } else {
                return ResultVo.error("订单库商品明细没有找到商品库绑定关系");
            }

            // 供应商：先找到供应商商品SKU，再获取仓库商品ID
            Long warehouseGoodsId = null;
            ErpSupplierProductItem supplierProductItem = supplierProductItemMapper.selectOne(
                    new LambdaQueryWrapper<ErpSupplierProductItem>()
                            .eq(ErpSupplierProductItem::getSupplierId, supplierId)
                            .eq(ErpSupplierProductItem::getErpGoodsSkuId, goodsSkuId)
            );
            if (supplierProductItem == null || supplierProductItem.getWarehouseGoodsId() == null||supplierProductItem.getWarehouseGoodsId()==0) {
                log.error("订单商品在供应商中不存在，跳过发货：商品SKU ID={}, 供应商ID={}",
                        goodsSkuId, supplierId);
                // 更新订单item备注
                OOrderItem updateOrderItem = new OOrderItem();
                updateOrderItem.setId(item.getId());
                updateOrderItem.setUpdateTime(LocalDateTime.now());
                updateOrderItem.setUpdateBy("供应商商品不存在");
                updateOrderItem.setRemark("供应商商品不存在");
                orderItemService.updateById(updateOrderItem);
                fail++;
                return ResultVo.error("订单商品:"+goodsSkuId+"在供应商中不存在");
            }
            warehouseGoodsId = supplierProductItem.getWarehouseGoodsId();

            // 查出商品所对应的供应商(没有供应商的，不是供应商发货的，一律不分配)
            OOrderStockingItem shipOrderItem = new OOrderStockingItem();
            shipOrderItem.setMerchantId(item.getMerchantId());
            shipOrderItem.setOOrderId(Long.parseLong(item.getOrderId()));
            shipOrderItem.setOOrderItemId(Long.parseLong(item.getId()));
            shipOrderItem.setOrderTime(item.getOrderTime());
            shipOrderItem.setOrderNum(item.getOrderNum());
            shipOrderItem.setSubOrderNum(item.getSubOrderNum());
            shipOrderItem.setSupplierId(supplierId);
            shipOrderItem.setSkuId(item.getSkuId());
            shipOrderItem.setProductId(item.getProductId());
            shipOrderItem.setGoodsId(item.getGoodsId());
            shipOrderItem.setGoodsSkuId(item.getGoodsSkuId());
            shipOrderItem.setWarehouseGoodsId(warehouseGoodsId);
            shipOrderItem.setRefundStatus(item.getRefundStatus());
            shipOrderItem.setGoodsName(item.getGoodsTitle());
            shipOrderItem.setGoodsNum(item.getGoodsNum());
            shipOrderItem.setGoodsImg(item.getGoodsImg());
            shipOrderItem.setSkuName(item.getGoodsSpec());
            shipOrderItem.setSkuCode(item.getSkuNum());
            shipOrderItem.setBarcode(item.getBarcode());
            shipOrderItem.setSendStatus(EnumShipStatus.NOT.getIndex());
            shipOrderItem.setCreateTime(LocalDateTime.now());
            if (item.getRefundCount() == null) item.setRefundCount(0);
            shipOrderItem.setQuantity(item.getQuantity() - item.getRefundCount());
            shipOrderItem.setUnshippedQuantity(shipOrderItem.getQuantity());
            shipOrderItemAllList.add(shipOrderItem);
        }
        if (shipOrderItemAllList.isEmpty()) return ResultVo.error("没有找到分配供应商发货的数据");


        OOrderStocking shipOrder = new OOrderStocking();

        shipOrder.setMerchantId(oOrder1.getMerchantId());
        shipOrder.setOOrderId(Long.parseLong(oOrder1.getId()));
        shipOrder.setShipperId(supplier.getId());
        shipOrder.setWarehouseId(warehouse.getId());
        shipOrder.setWarehouseName(warehouse.getWarehouseName());
        shipOrder.setWarehouseType(warehouse.getWarehouseType());
        shipOrder.setWarehouseNo(warehouse.getWarehouseNo());
        shipOrder.setType(EnumShipType.SUPPLIER.getIndex());
        shipOrder.setShipMode(0);
        shipOrder.setOrderNum(oOrder1.getOrderNum());
        shipOrder.setOrderTime(oOrder1.getOrderTime());
        shipOrder.setShopType(oOrder1.getShopType());
        shipOrder.setShopId(oOrder1.getShopId());
        shipOrder.setRemark(oOrder1.getRemark());
        shipOrder.setBuyerMemo(oOrder1.getBuyerMemo());
        shipOrder.setSellerMemo(oOrder1.getSellerMemo());
        shipOrder.setSendStatus(1);
        shipOrder.setCreateTime(LocalDateTime.now());
        shipOrder.setProvince(oOrder1.getProvince());
        shipOrder.setCity(oOrder1.getCity());
        shipOrder.setTown(oOrder1.getTown());
        shipOrder.setAddress(oOrder1.getAddress());
        shipOrder.setReceiverName(oOrder1.getReceiverName());
        shipOrder.setReceiverMobile(oOrder1.getReceiverMobile());

        shipOrder.setOrderStatus(oOrder1.getOrderStatus());
        shipOrderMapper.insert(shipOrder);

        for (OOrderStockingItem item : shipOrderItemAllList) {
            item.setShipOrderId(shipOrder.getId());
            shipOrderItemService.save(item);
            OOrderItem up = new OOrderItem();
            up.setId(item.getOOrderItemId().toString());
            up.setShipType(EnumShipType.SUPPLIER.getIndex());
            up.setShipperType(EnumShipType.SUPPLIER.toString());
            up.setShipperName(supplier.getName());
            up.setShipperNo(supplier.getNumber());
            up.setShipperId(supplier.getId());
            up.setShipStatus(1);
            up.setUpdateTime(LocalDateTime.now());
            up.setUpdateBy("分配给供应商发货");
            orderItemService.updateById(up);
            success++;
        }


        // 查出没有被分配，并且没有退款的订单明细数量
        long count = orderItemService.list(new LambdaQueryWrapper<OOrderItem>()
                .eq(OOrderItem::getOrderId, oOrder1.getId())
                .eq(OOrderItem::getRefundStatus, 1)
                .eq(OOrderItem::getShipType, EnumShipType.LOCAL.getIndex())
        ).stream().count();
        if (count == 0) {
            // 表示全部分配了
            OOrder updateOrder = new OOrder();
            updateOrder.setId(oOrder1.getId());
            updateOrder.setDistStatus(2);
            orderService.updateById(updateOrder);
        } else {
            // 表示部分分配了
            OOrder updateOrder = new OOrder();
            updateOrder.setId(oOrder1.getId());
            updateOrder.setDistStatus(1);
            orderService.updateById(updateOrder);
        }


        return ResultVo.success();
    }
}