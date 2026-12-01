package com.aierp.service.impl;

import com.aierp.common.DateHelper;
import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import com.aierp.mapper.*;
import com.aierp.model.entity.*;
import com.aierp.model.request.PurchaseOrderStockInBo;
import com.aierp.model.request.SearchRequest;
import com.aierp.service.ErpPurchaseOrderShipService;

import com.aierp.common.utils.DateUtils;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;


import java.time.LocalDateTime;
import java.util.List;

/**
* @author qilip
* @description 针对表【scm_purchase_order_ship(采购订单物流表)】的数据库操作Service实现
* @createDate 2024-10-20 17:18:53
*/
@AllArgsConstructor
@Service
public class ErpPurchaseOrderShipServiceImpl extends ServiceImpl<ErpPurchaseOrderShipMapper, ErpPurchaseOrderShip>
    implements ErpPurchaseOrderShipService {
    private final ErpPurchaseOrderShipMapper shipMapper;
    private final ErpPurchaseOrderMapper orderMapper;
    private final ErpPurchaseOrderItemMapper orderItemMapper;
    private final ErpWarehouseMapper warehouseMapper;
    private final OGoodsInventoryMapper inventoryMapper;
    private final com.aierp.service.foundation.StockLedgerService stockLedger;


    @Override
    public PageResult<ErpPurchaseOrderShip> queryPageList(SearchRequest bo, PageQuery pageQuery) {
        if(org.springframework.util.StringUtils.hasText(bo.getStartTime())){

            boolean b = DateHelper.isValidDate(bo.getStartTime());
            if(!b){
//                bo.setStartTime(bo.getStartTime()+" 00:00:00");
                bo.setStartTime("");
            }
        }
        if(org.springframework.util.StringUtils.hasText(bo.getEndTime())){
            boolean b =DateHelper.isValidDate(bo.getEndTime());
            if(!b){
//                bo.setEndTime(bo.getEndTime()+" 23:59:59");
                bo.setEndTime("");
            }
        }else{
            bo.setEndTime(bo.getShipTime());
        }

        LambdaQueryWrapper<ErpPurchaseOrderShip> queryWrapper = new LambdaQueryWrapper<ErpPurchaseOrderShip>()
                .eq(bo.getMerchantId()!=null, ErpPurchaseOrderShip::getMerchantId,bo.getMerchantId())
                .eq(bo.getShopId()!=null, ErpPurchaseOrderShip::getShopId,bo.getShopId())
                .eq(bo.getSupplierId()!=null, ErpPurchaseOrderShip::getSupplierId,bo.getSupplierId())
                .eq(org.springframework.util.StringUtils.hasText(bo.getOrderNum()), ErpPurchaseOrderShip::getOrderNum,bo.getOrderNum())
                .eq(bo.getOrderStatus()!=null, ErpPurchaseOrderShip::getStatus,bo.getOrderStatus())
                .ge(org.springframework.util.StringUtils.hasText(bo.getStartTime()), ErpPurchaseOrderShip::getShipTime,bo.getStartTime()+" 00:00:00")
                .le(org.springframework.util.StringUtils.hasText(bo.getEndTime()), ErpPurchaseOrderShip::getShipTime,bo.getEndTime()+" 23:59:59")
                ;
        if(org.springframework.util.StringUtils.hasText(bo.getShipTime())){
            boolean b = DateHelper.isValidDate(bo.getShipTime());
            if(b){
                queryWrapper.ge( ErpPurchaseOrderShip::getShipTime,bo.getShipTime()+" 00:00:00")
                        .le( ErpPurchaseOrderShip::getShipTime,bo.getShipTime()+" 23:59:59");
            }
        }

        Page<ErpPurchaseOrderShip> pages = shipMapper.selectPage(pageQuery.build(), queryWrapper);

        return PageResult.build(pages);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int updateScmPurchaseOrderShip(ErpPurchaseOrderShip erpPurchaseOrderShip)
    {
        ErpPurchaseOrderShip ship = shipMapper.selectById(erpPurchaseOrderShip.getId());
        if(ship== null) return -1;
        stockLedger.requireLegacyPurchase(ship.getOrderId());
        if(ship.getStatus()!=0)return -2;
        // 更新采购单状态
        ErpPurchaseOrder order = new ErpPurchaseOrder();
        order.setId(erpPurchaseOrderShip.getOrderId());
        order.setStatus(2);
        order.setReceivedTime(erpPurchaseOrderShip.getReceiptTime());
        order.setUpdateTime(DateUtils.getNowDate());
        order.setUpdateBy(erpPurchaseOrderShip.getUpdateBy());
        orderMapper.updateById(order);
        //更新
        ErpPurchaseOrderShip update = new ErpPurchaseOrderShip();
        update.setId(ship.getId());
        update.setUpdateTime(DateUtils.getNowDate());
        update.setUpdateBy(erpPurchaseOrderShip.getUpdateBy());
        update.setStatus(1);
        update.setRemark(erpPurchaseOrderShip.getRemark());
        update.setReceiptTime(erpPurchaseOrderShip.getReceiptTime());
//        update.setReceiptTime(DateUtils.getNowDate());
        update.setId(erpPurchaseOrderShip.getId());
        return shipMapper.updateById(update);
    }

    @Transactional
    @Override
    public ResultVo<Long> createStockInEntry(PurchaseOrderStockInBo bo,Long userId,String userName) {
        if(bo.getId()==null) return ResultVo.error("缺少参数：ID");
        if(bo.getWarehouseId()==null) return ResultVo.error("缺少参数：warehouseId");
        ErpPurchaseOrderShip ship = shipMapper.selectById(bo.getId());
        if (ship == null) return ResultVo.error("采购物流不存在");
        stockLedger.requireLegacyPurchase(ship.getOrderId());
        if (ship.getStatus() != null && ship.getStatus().intValue() == 2) return ResultVo.error("已处理过了请勿重复操作");
        ErpWarehouse warehouse = warehouseMapper.selectById(bo.getWarehouseId());
        if (warehouse == null) return ResultVo.error("仓库不存在");
        ErpPurchaseOrder purchaseOrder = orderMapper.selectById(ship.getOrderId());
        if (purchaseOrder == null) return ResultVo.error("采购单不存在");
        List<ErpPurchaseOrderItem> purchaseOrderItems = orderItemMapper.selectList(
                new LambdaQueryWrapper<ErpPurchaseOrderItem>().eq(ErpPurchaseOrderItem::getOrderId, ship.getOrderId()));
        if(purchaseOrderItems.isEmpty()){
            return ResultVo.error("没有找打采购明细");
        }
        int claimed = shipMapper.update(null, new LambdaUpdateWrapper<ErpPurchaseOrderShip>()
                .eq(ErpPurchaseOrderShip::getId, ship.getId())
                .and(w -> w.isNull(ErpPurchaseOrderShip::getStatus).or().ne(ErpPurchaseOrderShip::getStatus, 2))
                .set(ErpPurchaseOrderShip::getStatus, 2)
                .set(ErpPurchaseOrderShip::getUpdateTime, DateUtils.getNowDate())
                .set(ErpPurchaseOrderShip::getStockInTime, DateUtils.getNowDate())
                .set(ErpPurchaseOrderShip::getReceiptTime, bo.getReceiptTime())
                .set(ErpPurchaseOrderShip::getRemark, bo.getRemark())
                .set(ErpPurchaseOrderShip::getUpdateBy, bo.getCreateBy())
                .set(ErpPurchaseOrderShip::getWarehouseId, warehouse.getId())
                .set(ErpPurchaseOrderShip::getWarehouseType, warehouse.getWarehouseType())
                .set(ErpPurchaseOrderShip::getWarehouseName, warehouse.getWarehouseName()));
        if (claimed == 0) return ResultVo.error("已处理过了请勿重复操作");

        for (ErpPurchaseOrderItem item : purchaseOrderItems) {
            if (item.getIsDelete() != null && item.getIsDelete() == 1) continue;
            long qty = item.getQuantity() == null ? 0 : item.getQuantity();
            if (qty <= 0) continue;
            if (item.getSpecId() == null) return ResultVo.error("采购明细缺少规格，不能入库");
            OGoodsInventory inventory = receiveInventory(purchaseOrder, item, warehouse.getId(), userName);
            stockLedger.move(inventory.getId(), qty, 0, null,
                    "purchase-receipt:" + ship.getId() + ":" + item.getId(),
                    "PURCHASE_RECEIPT", userName, "采购入库");
            ErpPurchaseOrderItem received = new ErpPurchaseOrderItem();
            received.setId(item.getId());
            received.setInqty(qty);
            orderItemMapper.updateById(received);
        }

        ErpPurchaseOrder order = new ErpPurchaseOrder();
        order.setId(ship.getOrderId());
        order.setStatus(3);
        order.setReceivedTime(bo.getReceiptTime());
        order.setWarehouseId(warehouse.getId());
        order.setWarehouseType(warehouse.getWarehouseType());
        order.setWarehouseName(warehouse.getWarehouseName());
        order.setStockInTime(DateUtils.getNowDate());
        order.setUpdateTime(DateUtils.getNowDate());
        order.setUpdateBy("生成入库单");
        orderMapper.updateById(order);

        return ResultVo.success(ship.getId());
    }

    private OGoodsInventory receiveInventory(ErpPurchaseOrder order, ErpPurchaseOrderItem item, Long warehouseId, String userName) {
        Long shopId = item.getShopId() != null ? item.getShopId() : (order.getShopId() == null ? 0L : order.getShopId());
        Long merchantId = item.getMerchantId() != null ? item.getMerchantId() : order.getMerchantId();
        OGoodsInventory inventory = inventoryMapper.selectOne(new LambdaQueryWrapper<OGoodsInventory>()
                .eq(OGoodsInventory::getSkuId, item.getSpecId())
                .eq(merchantId != null, OGoodsInventory::getMerchantId, merchantId)
                .eq(OGoodsInventory::getWarehouseId, warehouseId)
                .eq(OGoodsInventory::getShopId, shopId)
                .eq(OGoodsInventory::getIsDelete, 0)
                .last("LIMIT 1"));
        if (inventory != null) return inventory;
        inventory = new OGoodsInventory();
        inventory.setGoodsId(item.getGoodsId());
        inventory.setGoodsNum(item.getGoodsNum());
        inventory.setSkuId(item.getSpecId());
        inventory.setSkuCode(item.getSpecNum());
        inventory.setGoodsName(item.getGoodsName());
        inventory.setQuantity(0);
        inventory.setLockedQuantity(0);
        inventory.setAvailableQuantity(0);
        inventory.setWarehouseId(warehouseId);
        inventory.setMerchantId(merchantId);
        inventory.setShopId(shopId);
        inventory.setStockStatus(1);
        inventory.setIsDelete(0);
        inventory.setCreateTime(LocalDateTime.now());
        inventory.setCreateBy(userName);
        inventoryMapper.insert(inventory);
        return inventory;
    }

    private String buildSkuName(ErpPurchaseOrderItem item) {
        String skuName = "";
        if (StringUtils.hasText(item.getColorValue())) {
            skuName += item.getColorValue();
        }
        if (StringUtils.hasText(item.getSizeValue())) {
            skuName += " " + item.getSizeValue();
        }
        if (StringUtils.hasText(item.getStyleValue())) {
            skuName += " " + item.getStyleValue();
        }
        return skuName;
    }
}




