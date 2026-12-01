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
public class PushItemToSupplierWork {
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

    public ResultVo<PushOrderToShipperResult> pushOrderItemToSupplier(Long merchantId) {
        PushOrderToShipperResult result = new PushOrderToShipperResult();

        // 查出所有设置了供应商发货的orderId
        List<Long> orderIdList = orderItemService.selectOrderItemWaitPushSupplierOrderIdList(merchantId);


//        List<OOrderItem> oOrderItems = orderItemService.listByIds(Arrays.stream(orderItemIds).toList());
        if (orderIdList.isEmpty()) {
            log.error("没有找到待推送发货的订单idList");
            return ResultVo.error("没有找到待推送发货的订单idList");
        }

        int fail = 0;
        int success = 0;
        // 组合供应商发货的orderItem
//        List<OOrderStockingItem> shipOrderItemAllList = new ArrayList<>();

        for (Long orderId : orderIdList) {
            OOrder oOrder = orderService.getById(orderId);
            if (oOrder == null) {
                log.info("=======没有找到订单==========");
                fail++;
                continue;
            }
//            List<OOrderItem> orderItems = orderItemService.getOrderItemListByOrderId(orderId);
            List<OOrderItem> orderItems = orderItemService.list(new LambdaQueryWrapper<OOrderItem>()
                            .eq(OOrderItem::getOrderId, orderId)
                            .eq(OOrderItem::getRefundStatus, 1)
//                    .eq(OOrderItem::getShipType, EnumShipType.SUPPLIER.getIndex())
                            .eq(OOrderItem::getShipStatus, 1)
                            .gt(OOrderItem::getShipperId, 0)
                            .eq(OOrderItem::getHasPushErp, 0)//未推送的
                            .eq(OOrderItem::getShipType, EnumShipType.SUPPLIER.getIndex())//查询分配给供应商发货的订单
            );
            log.info("========查询到待推送发货的items:{}", JSONObject.toJSONString(orderItems));
            if (orderItems == null || orderItems.size() == 0) {
                log.info("========没有找到待推送发货的订单item========");
                fail++;
                continue;
            }


            // 级分组：按 shipperId
            Map<Long, List<OOrderItem>> groupedByShipperId = orderItems.stream()
                    .collect(Collectors.groupingBy(
                            OOrderItem::getShipperId  // 按 shipperId 分组
                    ));

            for (Map.Entry<Long, List<OOrderItem>> shipperMap : groupedByShipperId.entrySet()) {
                Long shipperId = shipperMap.getKey();
                List<OOrderItem> items = shipperMap.getValue();

                ErpSupplier supplier = supplierService.getById(shipperId);
                if (supplier == null) return ResultVo.error("供应商不存在");
                else if(supplier.getIsShipper()!=1) return ResultVo.error("供应商不支持发货");
                else if (supplier.getWarehouseId()==null||supplier.getWarehouseId()<=0) return ResultVo.error("供应商未设置发货仓库");

                ErpWarehouse warehouse = erpWarehouseService.getById(supplier.getWarehouseId());
                if(warehouse==null) return ResultVo.error("仓库不存在");

                // 新增发货订单
                OOrderStocking shipOrder = new OOrderStocking();
                shipOrder.setType(EnumShipType.SUPPLIER.getIndex());
                shipOrder.setMerchantId(oOrder.getMerchantId());
                shipOrder.setOOrderId(orderId);
                shipOrder.setOrderNum(oOrder.getOrderNum());
                shipOrder.setOrderTime(oOrder.getOrderTime());
                shipOrder.setShopType(oOrder.getShopType());
                shipOrder.setShopId(oOrder.getShopId());
                shipOrder.setShipMode(0);
                shipOrder.setRemark(oOrder.getRemark());
                shipOrder.setBuyerMemo(oOrder.getBuyerMemo());
                shipOrder.setSellerMemo(oOrder.getSellerMemo());
                shipOrder.setSendStatus(1);
                shipOrder.setCreateTime(LocalDateTime.now());
                shipOrder.setCreateBy("推送供应商发货");
                // 供应商是供应商，仓库id是仓库id

                shipOrder.setShipperId(supplier.getId());
                shipOrder.setWarehouseId(warehouse.getId());
                shipOrder.setWarehouseName(warehouse.getWarehouseName());
                shipOrder.setWarehouseType(warehouse.getWarehouseType());
                shipOrder.setWarehouseNo(warehouse.getWarehouseNo());

                shipOrder.setProvince(oOrder.getProvince());
                shipOrder.setCity(oOrder.getCity());
                shipOrder.setTown(oOrder.getTown());
                shipOrder.setOrderStatus(oOrder.getOrderStatus());
                shipOrder.setReceiverName(oOrder.getReceiverName());
                shipOrder.setReceiverMobile(oOrder.getReceiverMobile());
                shipOrder.setAddress(oOrder.getAddress());
                shipOrder.setOrderType(0);//订单类型0正常订单20换货订单80补发订单
                shipOrder.setErpPushStatus(1);
                shipOrderMapper.insert(shipOrder);

                // 自动创建供应商客户记录
                checkAndCreateSupplierCustomer(shipperId, oOrder);

                //有效插入的发货item
                int shipOrderItemSuccess = 0;

                for (OOrderItem item : items) {
                    Long goodsSkuId = 0L;
                    Long goodsId = 0L;
                    if (item.getGoodsSkuId() != null && item.getGoodsSkuId().longValue() > 0) {
                        goodsSkuId = item.getGoodsSkuId();
                        goodsId = item.getGoodsId();
                    } else {
                        TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
                        return ResultVo.error("订单库商品明细没有找到商品库绑定关系");
                    }
                    
                    // 供应商：先找到供应商商品SKU，再获取仓库商品ID
                    Long warehouseGoodsId = null;
                    ErpSupplierProductItem supplierProductItem = supplierProductItemMapper.selectOne(
                        new LambdaQueryWrapper<ErpSupplierProductItem>()
                            .eq(ErpSupplierProductItem::getSupplierId, shipperId)
                            .eq(ErpSupplierProductItem::getErpGoodsSkuId, goodsSkuId)
                    );
                    if (supplierProductItem == null || supplierProductItem.getWarehouseGoodsId() == null||supplierProductItem.getWarehouseGoodsId()==0) {
                        log.error("订单商品在供应商中不存在，跳过发货：商品SKU ID={}, 供应商ID={}", 
                                goodsSkuId, shipperId);
                        // 更新订单item备注
                        OOrderItem updateOrderItem = new OOrderItem();
                        updateOrderItem.setId(item.getId());
                        updateOrderItem.setUpdateTime(LocalDateTime.now());
                        updateOrderItem.setUpdateBy("供应商商品不存在");
                        updateOrderItem.setRemark("供应商商品不存在");
                        orderItemService.updateById(updateOrderItem);
                        fail++;
                        continue;
                    }
                    warehouseGoodsId = supplierProductItem.getWarehouseGoodsId();

                    // 添加供应商发货子订单
                    OOrderStockingItem shipOrderItem = new OOrderStockingItem();
                    shipOrderItem.setMerchantId(shipOrder.getMerchantId());
                    shipOrderItem.setOOrderId(shipOrder.getOOrderId());
                    shipOrderItem.setOOrderItemId(Long.parseLong(item.getId()));
                    shipOrderItem.setOrderTime(shipOrder.getOrderTime());
                    shipOrderItem.setOrderNum(shipOrder.getOrderNum());
                    shipOrderItem.setSubOrderNum(item.getSubOrderNum());
                    shipOrderItem.setSupplierId(shipperId);
                    shipOrderItem.setSkuId(item.getSkuId());
                    shipOrderItem.setProductId(item.getProductId());
                    shipOrderItem.setGoodsId(goodsId);
                    shipOrderItem.setGoodsSkuId(goodsSkuId);
                    shipOrderItem.setRefundStatus(item.getRefundStatus());
                    shipOrderItem.setGoodsName(item.getGoodsTitle());
                    shipOrderItem.setGoodsNum(item.getGoodsNum());
                    shipOrderItem.setGoodsImg(item.getGoodsImg());
                    shipOrderItem.setSkuName(item.getGoodsSpec());
                    shipOrderItem.setSkuCode(item.getSkuNum());
                    shipOrderItem.setBarcode(item.getBarcode());
                    shipOrderItem.setQuantity(item.getQuantity());
                    shipOrderItem.setUnshippedQuantity(item.getQuantity());
                    shipOrderItem.setSendStatus(EnumShipStatus.NOT.getIndex());
                    shipOrderItem.setCreateTime(LocalDateTime.now());
                    shipOrderItem.setCreateBy(shipOrder.getCreateBy());
                    shipOrderItem.setShipOrderId(shipOrder.getId());
                    shipOrderItem.setWarehouseGoodsId(warehouseGoodsId); // 设置仓库商品ID
                    shipOrderItemService.save(shipOrderItem);

                    // 更新OOrderItem
                    OOrderItem up = new OOrderItem();
                    up.setId(item.getId());
//                        up.setShipSupplier(shipOrder.getShipperId());
//                        up.setShipType(EnumShipType.SUPPLIER.getIndex());
//                        up.setShipStatus(1);// 发货状态 0 待发货 1已分配发货 2全部发货
                    up.setHasPushErp(1);//是否推送到ERP（是否推送到供应商发货）0未推送1已推送
                    up.setUpdateTime(LocalDateTime.now());
                    up.setUpdateBy(shipOrder.getUpdateBy());
                    orderItemService.updateById(up);
                    success++;
                    shipOrderItemSuccess++;
                }

                if (shipOrderItemSuccess == 0) {
                    // 如果没有插入成，那么回滚事务
                    TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
                }
            }
            // 更新订单库主表状态
            long count = orderItemService.list(new LambdaQueryWrapper<OOrderItem>()
                    .eq(OOrderItem::getOrderId, orderId)
                    .eq(OOrderItem::getRefundStatus, 1)
                    .eq(OOrderItem::getShipStatus, 0)
            ).stream().count();
            if (count == 0) {
                // 表示全部分配了
                OOrder updateOrder = new OOrder();
                updateOrder.setId(orderId.toString());
                updateOrder.setDistStatus(2);//发货分配状态（0未分配1部分分配2全部分配）
                orderService.updateById(updateOrder);
            } else {
                // 表示部分分配了
                OOrder updateOrder = new OOrder();
                updateOrder.setId(orderId.toString());
                updateOrder.setDistStatus(1);//发货分配状态（0未分配1部分分配2全部分配）
                orderService.updateById(updateOrder);
            }

        }
        log.info("推送供应商发货完成：success:{}  fail:{}", success, fail);
//        TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        result.setTotal(success + fail );
        result.setSuccess(success);
        result.setFail(fail);
        return ResultVo.success(result);
    }

    private void checkAndCreateSupplierCustomer(Long supplierId, OOrder oOrder) {
        try {
            // 检查客户是否已存在
            ErpSupplierCustomer existCustomer = supplierCustomerMapper.selectOne(
                    new LambdaQueryWrapper<ErpSupplierCustomer>()
                            .eq(ErpSupplierCustomer::getSupplierId, supplierId)
                            .eq(ErpSupplierCustomer::getShopId, oOrder.getShopId())
            );

            if (existCustomer == null) {
                // 客户不存在，创建新记录
                OShop shop = shopService.getById(oOrder.getShopId());
                ErpMerchant merchant =null;
                if(shop!=null) merchant = merchantService.getById(shop.getMerchantId());
                ErpSupplierCustomer customer = new ErpSupplierCustomer();
                customer.setSupplierId(supplierId);
                customer.setShopName(shop!=null?shop.getName():"");
                customer.setShopId(oOrder.getShopId());
                customer.setMerchantName(merchant!=null?merchant.getName():"");
                customer.setMerchantId(oOrder.getMerchantId());
                customer.setTotalOrders(1);
                customer.setTotalAmount(BigDecimal.ZERO);
                customer.setStatus(1); // 默认启用
                customer.setFirstOrderTime(LocalDateTime.now());
                customer.setLastOrderTime(LocalDateTime.now());
                customer.setCreateTime(LocalDateTime.now());
                supplierCustomerMapper.insert(customer);
                log.info("自动创建供应商客户记录成功: supplierId={}, shopId={}", supplierId, oOrder.getShopId());
            } else {
                // 客户已存在，更新统计信息
                existCustomer.setTotalOrders(existCustomer.getTotalOrders() + 1);
                existCustomer.setLastOrderTime(LocalDateTime.now());
                existCustomer.setUpdateTime(LocalDateTime.now());
                supplierCustomerMapper.updateById(existCustomer);
                log.info("更新供应商客户统计: supplierId={}, shopId={}, totalOrders={}",
                        supplierId, oOrder.getShopId(), existCustomer.getTotalOrders());
            }
        } catch (Exception e) {
            log.error("检查/创建供应商客户记录失败: supplierId={}, shopId={}, error={}",
                    supplierId, oOrder.getShopId(), e.getMessage());
            // 不影响主流程，仅记录日志
        }
    }
}