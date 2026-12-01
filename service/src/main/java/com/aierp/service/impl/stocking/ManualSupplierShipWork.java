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
public class ManualSupplierShipWork {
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

    public ResultVo<Integer> supplierShipOrderManualLogistics(SupplierShipConfirmRequest bo, String operator) {
        if(bo.getOrderId()==null) return ResultVo.error("缺少参数：shipOrderId");
        if(!StringUtils.hasText(bo.getLogisticsCompany()) || !StringUtils.hasText(bo.getLogisticsCode()))
            return ResultVo.error("缺少参数：快递信息");

        OOrderStocking shipOrder = shipOrderMapper.selectById(bo.getOrderId());
        if (shipOrder == null) return ResultVo.error("找不到数据");
        if(shipOrder.getSendStatus().intValue() !=1) return ResultVo.error("已发货或已取消不能再发货");

        // 更新供应商订单状态
        OOrderStocking oOrderStocking = new OOrderStocking();
        oOrderStocking.setSendStatus(EnumShipStatus.ALL.getIndex());
        oOrderStocking.setOrderStatus(EnumOOrderStatus.SHIPPED.getIndex());
        oOrderStocking.setShipMode(0);//发货方式：0手动发货  1电子面单发货
        oOrderStocking.setWaybillCompany(bo.getLogisticsCompany());
        oOrderStocking.setWaybillCode(bo.getLogisticsCode());
        oOrderStocking.setShippingTime(bo.getShipTime()!=null?bo.getShipTime(): LocalDateTime.now());
        oOrderStocking.setShippingCompany(bo.getLogisticsCompany());
        oOrderStocking.setShippingNumber(bo.getLogisticsCode());
        oOrderStocking.setUpdateTime(LocalDateTime.now());
        oOrderStocking.setUpdateBy("供应商发货确认");
        oOrderStocking.setId(shipOrder.getId());
        shipOrderMapper.updateById(oOrderStocking);

        // 子订单
        List<OOrderStockingItem> shipOrderItemList = shipOrderItemService.list(
                new LambdaQueryWrapper<OOrderStockingItem>()
                        .eq(OOrderStockingItem::getShipOrderId, bo.getOrderId()));
        if(!shipOrderItemList.isEmpty()){
            for (OOrderStockingItem item:shipOrderItemList) {
                OOrderStockingItem shipOrderItem=new OOrderStockingItem();
                shipOrderItem.setSendStatus(EnumShipStatus.ALL.getIndex());
                shipOrderItem.setUpdateTime(LocalDateTime.now());
                shipOrderItem.setUpdateBy("供应商发货确认");
                shipOrderItem.setId(item.getId());
                shipOrderItemService.updateById(shipOrderItem);
            }
        }
        log.info("============供应商发货确认成功===================");

        return ResultVo.success();
    }
}