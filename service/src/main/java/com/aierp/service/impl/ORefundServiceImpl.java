package com.aierp.service.impl;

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
import com.aierp.service.impl.refund.JdRefundIngress;
import com.aierp.service.impl.refund.JdvcRefundIngress;
import com.aierp.service.impl.refund.TaoRefundIngress;
import com.aierp.service.impl.refund.PddRefundIngress;
import com.aierp.service.impl.refund.DouRefundIngress;
import com.aierp.service.impl.refund.WeiRefundIngress;
import com.aierp.service.impl.refund.ShopRefundIngress;

/**
* @author qilip
* @description 针对表【o_refund(退换货表)】的数据库操作Service实现
* @createDate 2024-03-10 16:23:12
*/
@Slf4j
@AllArgsConstructor
@Service
public class ORefundServiceImpl extends ServiceImpl<ORefundMapper, ORefund>
    implements ORefundService {
    private final ORefundMapper mapper;
    private final ORefundAfterSaleMapper afterSaleMapper;
    private final OOrderItemMapper orderItemMapper;
    private final OOrderMapper orderMapper;
    private final OOrderStockingMapper orderStockingMapper;
    private final OOrderStockingItemMapper orderStockingItemMapper;
    private final OGoodsSkuMapper goodsSkuMapper;
    private final ErpSalesOrderMapper erpSalesOrderMapper;
    private final ErpSalesOrderItemMapper erpSalesOrderItemMapper;
//    private final ShopGoodsSkuMappingService shopGoodsSkuMappingService;
    private final ShopGoodsSkuService shopGoodsSkuService;
    private final ShopGoodsMapper shopGoodsMapper;
    private final ErpWarehouseMapper erpWarehouseMapper;
    private final ErpSupplierMapper goodsSupplierMapper;
    private final ShopRefundMapper shopRefundMapper;
    private final JdRefundIngress jdRefundIngress;
    private final JdvcRefundIngress jdvcRefundIngress;
    private final TaoRefundIngress taoRefundIngress;
    private final PddRefundIngress pddRefundIngress;
    private final DouRefundIngress douRefundIngress;
    private final WeiRefundIngress weiRefundIngress;
    private final ShopRefundIngress shopRefundIngress;

//    private final PddApiService pddApiService;
//    private final TaoApiService taoApiService;
//    private final JdApiService jdApiService;
//    private final DouApiService douApiService;
//    private final WeiApiService weiApiService;

    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo<Integer> jdRefundMessage(String serviceId,JSONObject refundDetail) {
        return jdRefundIngress.jdRefundMessage(serviceId, refundDetail);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo<Integer> jdvcRefundMessage(String returnId,JSONObject refundDetail) {
        return jdvcRefundIngress.jdvcRefundMessage(returnId, refundDetail);
    }

    @Transactional
    @Override
    public ResultVo<Integer> taoRefundMessage(String refundId,JSONObject refundDetail) {
        return taoRefundIngress.taoRefundMessage(refundId, refundDetail);
    }

    @Transactional
    @Override
    public ResultVo<Integer> pddRefundMessage(String refundId,JSONObject refundDetail) {
        return pddRefundIngress.pddRefundMessage(refundId, refundDetail);
    }

    @Transactional
    @Override
    public ResultVo<Integer> douRefundMessage(String refundId,JSONObject refundDetail) {
        return douRefundIngress.douRefundMessage(refundId, refundDetail);
    }

    @Transactional
    @Override
    public ResultVo<Integer> weiRefundMessage(String refundId,JSONObject refundDetail) {
        return weiRefundIngress.weiRefundMessage(refundId, refundDetail);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo<Long> shopRefundMessage(Long shopRefundId) {
        return shopRefundIngress.shopRefundMessage(shopRefundId);
    }

    @Override
    public List<ORefund> selectList(ORefund refund) {
        List<ORefund> list = mapper.selectList(new LambdaQueryWrapper<>());
        return list;
    }

    @Override
    public PageResult<ORefund> queryPageList(RefundSearchBo bo, PageQuery pageQuery) {
        LambdaQueryWrapper<ORefund> queryWrapper = new LambdaQueryWrapper<ORefund>()
                .eq(StringUtils.hasText(bo.getRefundNum()),ORefund::getRefundNum,bo.getRefundNum())
                .eq(StringUtils.hasText(bo.getOrderNum()),ORefund::getOrderNum,bo.getOrderNum())
                .eq(bo.getRefundType()!=null,ORefund::getRefundType,bo.getRefundType())
                .eq(bo.getShopId()!=null,ORefund::getShopId,bo.getShopId())
                .eq(bo.getHasProcessing()!=null,ORefund::getHasProcessing,bo.getHasProcessing())
                .eq(bo.getErpPushStatus()!=null && bo.getErpPushStatus() == 0,ORefund::getErpPushStatus,0)
                .eq(bo.getErpPushStatus()!=null && bo.getErpPushStatus() == 200,ORefund::getErpPushStatus,200)
                .gt(bo.getErpPushStatus()!=null && bo.getErpPushStatus() == 500,ORefund::getErpPushStatus,200)
                ;
//        if(bo.getRefundType()== null){
////            LambdaQueryWrapper<ORefund> typeOr = new LambdaQueryWrapper<ORefund>();
////            typeOr.eq(ORefund::getRefundType,11);
////            typeOr.or().eq(ORefund::getRefundType,10);
////            typeOr.or().eq(ORefund::getRefundType,20);
//            queryWrapper.and(x->x.eq(ORefund::getRefundType,11)
//                    .or().eq(ORefund::getRefundType,20)
//                    .or().eq(ORefund::getRefundType,10)
//                    .or().eq(ORefund::getRefundType,30)
//                    .or().eq(ORefund::getRefundType,1)
//            );
//        }

        Page<ORefund> pages = mapper.selectPage(pageQuery.build(), queryWrapper);
        return PageResult.build(pages);
    }

    @Override
    public PageResult<ORefund> queryPageWaitPushErpList(PageQuery pageQuery) {
        LambdaQueryWrapper<ORefund> queryWrapper = new LambdaQueryWrapper<ORefund>()
                .and(x->x.eq(ORefund::getRefundType,11).or().eq(ORefund::getRefundType,20).or().eq(ORefund::getRefundType,10)
                );


        Page<ORefund> pages = mapper.selectPage(pageQuery.build(), queryWrapper);
        return PageResult.build(pages);
    }

    @Override
    public ORefund selectById(Long id) {
        return mapper.selectById(id);
    }

    /**
     * 售后处理
     * @param processingBo
     * @return
     */
    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo<Long> refundProcessing(RefundProcessingBo processingBo, String createBy) {
        if (processingBo.getRefundId() == null) return ResultVo.error(500, "缺少参数refundId");
        if(processingBo.getType()==null) return ResultVo.error("缺少参数：type");
        ORefund refund = mapper.selectById(processingBo.getRefundId());
        if (refund == null) return ResultVo.error(500,"没有找到退款单");
        else if (refund.getHasProcessing() == 1) {
            return ResultVo.error(500,"已经处理过了");
        }

        if(processingBo.getType()==0){
            // 无需处理的，直接更新状态
            ORefund updateRefund = new ORefund();
            updateRefund.setId(refund.getId());
            updateRefund.setHasProcessing(9);
            updateRefund.setProcessType(processingBo.getType());
//            updateRefund.setStatus(10010);
            updateRefund.setStatus(4);
            updateRefund.setUpdateBy("管理员操作");
            updateRefund.setUpdateTime(LocalDateTime.now());
            mapper.updateById(updateRefund);
            return ResultVo.success();
        }

        // 查询相关订单
        Long erpOrderId = null;
        Long erpOrderItemId = null;
        List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, refund.getOrderNum()));
        if(oOrders==null||oOrders.isEmpty()){
            return ResultVo.error("没有找到订单数据");
        }
        erpOrderId = Long.parseLong(oOrders.get(0).getId());

        List<OOrderItem> oOrderItemList = orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>()
                .eq(OOrderItem::getOrderNum, refund.getOrderNum())
                .eq(OOrderItem::getSkuId, refund.getSkuId()));
        if(oOrderItemList==null||oOrderItemList.isEmpty()){
            return ResultVo.error("没有找到订单Item数据");
        }
        OOrderItem shipOrderItem = oOrderItemList.get(0);
        //判断是否发货
        if(shipOrderItem.getShipStatus().intValue() == 0){
            return ResultVo.error("订单未发货");
        }
        if(shipOrderItem.getShipperId()==null||shipOrderItem.getShipperId()==0){
            return ResultVo.error("没有找到发货人信息");
        }

        erpOrderItemId = Long.parseLong(oOrderItemList.get(0).getId());

        Long goodsId= 0L;
        Long goodsSkuId= 0L;


        if(refund.getGoodsSkuId()==null||refund.getGoodsSkuId()==0){
            // 如果没有goodsSkuId，那么使用平台skuid查询商品数据
            var shopGoodsSkuMapping = shopGoodsSkuService.selectByPlatformSkuId(refund.getSkuId(), refund.getShopId());

            if (shopGoodsSkuMapping == null) {
                TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
                log.error("==映射关系中没有找到售后商品===={}",refund.getSkuId());
                return ResultVo.error("映射关系中没有找到售后商品");
            } else {
                goodsSkuId = shopGoodsSkuMapping.getErpGoodsSkuId();
                goodsId = shopGoodsSkuMapping.getErpGoodsId();
            }
        }else{
            goodsSkuId = refund.getGoodsSkuId();
            goodsId = refund.getGoodsId();
        }
        // 换货数据
        Long exchangeErpGoodsSkuId = 0L;
        Long exchangeErpGoodsId = 0L;
        String exchangeGoodsName = "";
        String exchangeGoodsImg = "";
        String exchangeGoodsSkuName = "";
        String exchangeSkuCode = "";
        if(processingBo.getType().intValue()==20){
            // 如果是换货
            if(StringUtils.isEmpty(refund.getExchangeSkuId())){
                log.error("==换货处理没有找到换货sku:{}====",refund.getExchangeSkuId());
                return ResultVo.error("换货处理没有找到换货sku");
            }
//            if(refund.getExchangeErpGoodsSkuId()==null||refund.getExchangeErpGoodsSkuId().longValue()<=0){
//                log.error("==换货处理没有找到换货sku:{}====",refund.getExchangeSkuId());
//                return ResultVo.error("换货处理没有找到换货sku");
//            }
            if(refund.getExchangeErpGoodsSkuId()==null||refund.getExchangeErpGoodsSkuId()==0) {
                var exchangeSkuMapping = shopGoodsSkuService.selectByPlatformSkuId(refund.getExchangeSkuId(), refund.getShopId());
                if (exchangeSkuMapping == null) {
                    log.error("==映射关系中没有找到换货商品{}====",refund.getExchangeSkuId());
                    return ResultVo.error("映射关系中没有找到换货商品");
                }else{
                    exchangeErpGoodsSkuId = exchangeSkuMapping.getErpGoodsSkuId();
                }
            }else{
                exchangeErpGoodsSkuId = refund.getExchangeErpGoodsSkuId();
            }

            // 查询换货商品
            OGoodsSku exchangeSku = goodsSkuMapper.selectById(exchangeErpGoodsSkuId);
            if(exchangeSku==null){
                return ResultVo.error("商品库中找不到换货的商品");
            }else{
                exchangeErpGoodsId = Long.parseLong(exchangeSku.getGoodsId());
                exchangeGoodsName = exchangeSku.getGoodsName();
                exchangeGoodsImg = exchangeSku.getColorImage();
                exchangeGoodsSkuName = exchangeSku.getSkuName();
                exchangeSkuCode = exchangeSku.getSkuCode();
            }
        }



//        List<OGoodsSku> oGoodsSkus = goodsSkuMapper.selectList(new LambdaQueryWrapper<OGoodsSku>().eq(OGoodsSku::getSkuCode, refund.getSkuNum()));

        // 保存售后结果
        ORefundAfterSale afterSale = new ORefundAfterSale();
        afterSale.setRefundNum(refund.getRefundNum());
        afterSale.setRefundId(processingBo.getRefundId().toString());
        afterSale.setType(processingBo.getType());
        afterSale.setShopId(refund.getShopId());
        afterSale.setShopType(refund.getShopType());
        afterSale.setOrderNum(refund.getOrderNum());
        afterSale.setSubOrderNum(refund.getOrderItemNum());
        afterSale.setOOrderId(erpOrderId);
        afterSale.setOOrderItemId(erpOrderItemId);
        afterSale.setSkuId(refund.getSkuId());
        afterSale.setQuantity(refund.getQuantity().intValue());
        afterSale.setTitle(refund.getGoodsName());
        afterSale.setImg(refund.getGoodsImage());
        afterSale.setSkuInfo(refund.getGoodsSku());
        afterSale.setSkuCode(refund.getSkuNum());
        afterSale.setOGoodsId(goodsId);
        afterSale.setOGoodsSkuId(goodsSkuId);
        afterSale.setHasGoodsSend(processingBo.getHasGoodsSend());
        afterSale.setSendLogisticsCode(processingBo.getSendLogisticsCode());
        afterSale.setReturnLogisticsCode(processingBo.getReturnLogisticsCode());
        afterSale.setReceiverName(processingBo.getReceiverName());
        afterSale.setReceiverTel(processingBo.getReceiverTel());
        afterSale.setReceiverAddress(processingBo.getReceiverAddress());
        afterSale.setReissueLogisticsCode(processingBo.getReissueLogisticsCode());
        afterSale.setRemark(processingBo.getRemark());
        if(processingBo.getType()==10||processingBo.getType()==20||processingBo.getType()==80){
            // 换货 退货 补发
            afterSale.setStatus(0);
        }else{
            afterSale.setStatus(10);
        }
//        afterSale.setStatus(processingBo.getType() == 0?10:0);
        afterSale.setCreateTime(LocalDateTime.now());
        afterSale.setCreateBy(createBy);
        //发货信息
        afterSale.setSendShipType(shipOrderItem.getShipType());
        afterSale.setSendWarehouseId(shipOrderItem.getShipperId());
        // 查询仓库信息
        if(shipOrderItem.getShipType().intValue() == EnumShipType.JD_CLOUD_WAREHOUSE.getIndex()
                || shipOrderItem.getShipType().intValue() == EnumShipType.CLOUD_WAREHOUSE.getIndex()
                || shipOrderItem.getShipType().intValue() == EnumShipType.LOCAL.getIndex() ){
            log.info("===========仓库发货===分配给仓库处理=====");
            // 仓库发货
            ErpWarehouse erpWarehouse = erpWarehouseMapper.selectById(shipOrderItem.getShipperId());
            if(erpWarehouse!=null){
                afterSale.setSendWarehouseType(erpWarehouse.getWarehouseType());
                afterSale.setSendWarehouseName(erpWarehouse.getWarehouseName());
            }
            afterSale.setReturnType(0);//退回类型（0退回仓库；300退回供应商）
            afterSale.setReissueType(0);
        }else if(shipOrderItem.getShipType()== EnumShipType.SUPPLIER.getIndex() ){
            log.info("===========供应商发货===分配给供应商处理=====");
            // 供应商发货
            ErpSupplier erpSupplier = goodsSupplierMapper.selectById(shipOrderItem.getShipperId());
            if(erpSupplier !=null){
                afterSale.setSendWarehouseType("SUPPLIER");
                afterSale.setSendWarehouseName(erpSupplier.getName());
            }
            afterSale.setReturnType(300);//退回类型（0退回仓库；300退回供应商）
            afterSale.setReissueType(300);
        }else{
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("==订单发货类型错误，无法处理=");
            return ResultVo.error("订单发货类型错误，无法处理！");
        }
        afterSale.setMerchantId(refund.getMerchantId());
        afterSale.setReturnWarehouseId(shipOrderItem.getShipperId());
        afterSale.setExchangeSkuId(refund.getExchangeSkuId());
        afterSale.setExchangeErpGoodsId(exchangeErpGoodsId);
        afterSale.setExchangeErpGoodsSkuId(exchangeErpGoodsSkuId);
        afterSale.setExchangeGoodsName(exchangeGoodsName);
        afterSale.setExchangeGoodsSkuName(exchangeGoodsSkuName);
        afterSale.setExchangeGoodsSkuCode(exchangeSkuCode);
        afterSale.setExchangeGoodsNum(refund.getExchangeGoodsNum());
        afterSale.setExchangeGoodsImg(exchangeGoodsImg);
        afterSaleMapper.insert(afterSale);


        // 更新ORefund
        ORefund update = new ORefund();
        update.setId(refund.getId());
        update.setUpdateBy(createBy+"操作售后处理");
        update.setUpdateTime(LocalDateTime.now());
        update.setProcessType(processingBo.getType());
        update.setHasProcessing(1);
//        if(refund.getStatus()==10001){
//        update.setStatus(10010);
//        }
        update.setAfterSaleId(afterSale.getId());
        mapper.updateById(update);

        return ResultVo.success();
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo<Long> addSaleOrderAfter(SaleOrderAfterAddRequest addRequest) {
        ErpSalesOrderItem erpSalesOrderItem = erpSalesOrderItemMapper.selectById(addRequest.getOrderItemId());
        if(erpSalesOrderItem ==null) return ResultVo.error("订单item数据不存在");
        else if (erpSalesOrderItem.getRefundStatus()!=1) {
            return ResultVo.error("已申请售后，不能继续申请！");
        }else if (erpSalesOrderItem.getOrderStatus()==1) {
            return ResultVo.error("未发货子订单，不能申请售后，如需取消请到订单列表中取消！");
        }

        ErpSalesOrder erpSalesOrder = erpSalesOrderMapper.selectById(erpSalesOrderItem.getOrderId());
        if(erpSalesOrder ==null) return ResultVo.error("订单数据不存在");
        else if(erpSalesOrder.getOrderStatus().intValue()==1){
            // 未发货订单，不能售后
            return ResultVo.error("未发货订单不能售后，可以前去订单列表中取消！");
        }
        else if(erpSalesOrder.getOrderStatus().intValue()!=2&& erpSalesOrder.getOrderStatus().intValue()!=101){
            return ResultVo.error("订单状态不允许添加售后");
        }

        ORefund refund = new ORefund();
        refund.setRefundNum("SA"+ DateUtils.format(LocalDateTime.now(),"yyyyMMdd")+"-"+System.currentTimeMillis()/1000);
        //类型(1-售前退款 10-退货 20-换货 30-维修 40-大家电安装 50-大家电移机 60-大家电增值服务 70-上门维修 90-优鲜赔 80-补发商品 100-试用收回 11-仅退款)
        refund.setRefundType(addRequest.getType());
        refund.setShopId(0L);
        refund.setShopType(0);
        refund.setOrderAmount(erpSalesOrder.getAmount());
        refund.setRefundFee(addRequest.getRefundAmount());
        refund.setRefundReason(addRequest.getReasonType());
        refund.setOrderNum(erpSalesOrder.getOrderNum());
        refund.setOrderItemNum(erpSalesOrderItem.getSubOrderNum());
        refund.setSkuId(erpSalesOrderItem.getSkuId());
        refund.setSkuNum(erpSalesOrderItem.getSkuNum());
        refund.setGoodsId(erpSalesOrderItem.getGoodsId());
        refund.setGoodsSkuId(erpSalesOrderItem.getGoodsSkuId());
        refund.setHasGoodReturn(addRequest.getHasGoodReturn());
        refund.setGoodsName(erpSalesOrderItem.getGoodsTitle());
        refund.setGoodsImage(erpSalesOrderItem.getGoodsImg());
        refund.setGoodsSku(erpSalesOrderItem.getGoodsSpec());
        refund.setQuantity(erpSalesOrderItem.getQuantity());
        refund.setRemark(addRequest.getRemark());
        refund.setSendLogisticsCode(erpSalesOrder.getShippingNumber());
        refund.setSendLogisticsCompany(erpSalesOrder.getShippingCompany());
        refund.setHasProcessing(0);
        refund.setMerchantId(0L);
        refund.setErpStatus(0);
        refund.setStatus(10001);
        refund.setCreateTime(LocalDateTime.now());
        refund.setCreateBy("手动添加售后");
        mapper.insert(refund);
        // 更新自己的状态
        ErpSalesOrderItem itemUpdate = new ErpSalesOrderItem();
        itemUpdate.setId(addRequest.getOrderItemId());
        itemUpdate.setRefundCount(erpSalesOrderItem.getQuantity());
        itemUpdate.setRefundStatus(2);
        itemUpdate.setUpdateBy("手动添加售后");
        itemUpdate.setUpdateTime(LocalDateTime.now());
        erpSalesOrderItemMapper.updateById(itemUpdate);

        // 更新订单库
        OOrderItem orderItem = new OOrderItem();
        orderItem.setRefundStatus(2);
        orderItem.setRefundCount(erpSalesOrderItem.getQuantity());
        orderItem.setUpdateBy("手动添加售后");
        orderItem.setUpdateTime(LocalDateTime.now());
        orderItemMapper.update(orderItem,new LambdaQueryWrapper<OOrderItem>().eq(OOrderItem::getSubOrderNum, erpSalesOrderItem.getSubOrderNum()));

        return ResultVo.success();
    }
}



