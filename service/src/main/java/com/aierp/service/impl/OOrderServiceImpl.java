package com.aierp.service.impl;

import com.aierp.common.DateHelper;
import com.aierp.enums.*;
import com.aierp.mapper.*;
import com.aierp.model.entity.ErpLogisticsCompany;
import com.aierp.model.entity.*;
import com.aierp.model.bo.ErpOrderShipBo;
import com.aierp.model.bo.PushToCloudWarehouseOrderBo;
import com.aierp.model.vo.OrderDiscountVo;
import com.aierp.model.vo.SalesDailyVo;
import com.aierp.model.vo.OrderItemListVo;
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
import com.aierp.common.CursorPageResult;
import com.aierp.common.ResultVo;
import com.aierp.service.order.OrderCursor;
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
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import com.aierp.service.impl.order.ShopOrderMessageWork;
import com.aierp.service.impl.order.ManualShipmentWork;
import com.aierp.service.impl.order.CloudWarehousePushWork;

/**
* @author qilip
* @description 针对表【o_order(订单表)】的数据库操作Service实现
* @createDate 2024-03-09 13:15:57
*/
@Slf4j
@AllArgsConstructor
@Service
public class OOrderServiceImpl extends ServiceImpl<OOrderMapper, OOrder>
    implements OOrderService {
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
    private final ShopOrderMessageWork shopOrderMessageWork;
    private final ManualShipmentWork manualShipmentWork;
    private final CloudWarehousePushWork cloudWarehousePushWork;

    /**
     * 统一店铺订单消息
     * @param shopOrderId
     * @return
     */
    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo<Long> shopOrderMessage(Long shopOrderId) {
        return shopOrderMessageWork.shopOrderMessage(shopOrderId);
    }

    /**
     * ERP订单(内销订单)通知
     *
     * @param
     * @return
     */
    @Transactional
    @Override
    public ResultVo<Long> erpOrderMessage(String orderNum) {
        log.info("Erp订单消息处理" + orderNum);
        return erpOrderMessageService.erpOrderMessage(orderNum);
    }

    @Override
    public List<OOrder> getList(OOrder order) {
        return orderMapper.selectList(new LambdaQueryWrapper<>());
    }

    @Override
    public PageResult<OOrder> queryPageList(OrderSearchRequest bo, PageQuery pageQuery) {
        DateHelper.DateRange range = DateHelper.normalizeDateRange(bo.getStartTime(), bo.getEndTime());
        bo.setStartTime(range.startTime());
        bo.setEndTime(range.endTime());

        LambdaQueryWrapper<OOrder> queryWrapper = new LambdaQueryWrapper<OOrder>()
                .eq(bo.getShopId() != null, OOrder::getShopId, bo.getShopId())
                .eq(bo.getMerchantId() != null, OOrder::getMerchantId, bo.getMerchantId())
                .eq(org.springframework.util.StringUtils.hasText(bo.getOrderNum()), OOrder::getOrderNum, bo.getOrderNum())
                .eq(bo.getOrderStatus() != null, OOrder::getOrderStatus, bo.getOrderStatus())
//                .eq(bo.getRefundStatus()!=null,OOrder::getRefundStatus,bo.getRefundStatus())
                .eq(bo.getShopType() != null, OOrder::getShopType, bo.getShopType())
                .ge(org.springframework.util.StringUtils.hasText(bo.getStartTime()), OOrder::getOrderTime, bo.getStartTime()+ " 00:00:00")
                .le(org.springframework.util.StringUtils.hasText(bo.getEndTime()), OOrder::getOrderTime, bo.getEndTime()+ " 23:59:59")
                .eq(bo.getShipStatus() != null, OOrder::getShipStatus, bo.getShipStatus())
                .eq(bo.getDistStatus() != null, OOrder::getDistStatus, bo.getDistStatus())
//                .eq(bo.getErpPushStatus()!=null && bo.getErpPushStatus() == 0,OOrder::getErpPushStatus,0)
//                .eq(bo.getErpPushStatus()!=null && bo.getErpPushStatus() == 100,OOrder::getErpPushStatus,100)
//                .eq(bo.getErpPushStatus()!=null && bo.getErpPushStatus() == 200,OOrder::getErpPushStatus,200)
//                .gt(bo.getErpPushStatus()!=null && bo.getErpPushStatus() == 500,OOrder::getErpPushStatus,200)
//                .eq(org.springframework.util.StringUtils.hasText(bo.getReceiverName()),OOrder::getReceiverName,bo.getReceiverName())
//                .like(org.springframework.util.StringUtils.hasText(bo.getReceiverMobile()),OOrder::getReceiverMobile,bo.getReceiverMobile())
                ;
//        if(bo.getErpPushStatus()!=null) {
//            if (bo.getErpPushStatus() == 0) {
//                // 未推送
//                queryWrapper.eq(OOrder::getErpPushResult, 0);
//            } else if (bo.getErpPushStatus() == 200) {
//                // 推送成功
//                queryWrapper.eq(OOrder::getErpPushResult, 200);
//            } else if (bo.getErpPushStatus() == 500) {
//                // 推送失败
//                queryWrapper.gt(OOrder::getErpPushResult, 200);
//            }
//        }
        // 排序与游标分页保持同一稳定口径：order_time 相同时用 id 倒序打破平局，避免翻页重复/漏单。
        // 对应复合索引 docs/migrations/20261220_order_time_id_index.sql: (order_time, id)
        pageQuery.setOrderByColumn("order_time,id");
        pageQuery.setIsAsc("desc");
        Page<OOrder> pages = orderMapper.selectPage(pageQuery.build(), queryWrapper);

        attachOrderItems(pages.getRecords());
        return PageResult.build(pages);
    }

    @Override
    public CursorPageResult<OOrder> queryCursorPage(OrderSearchRequest bo, String cursor, int pageSize, boolean includeTotal) {
        if (bo == null) bo = new OrderSearchRequest();
        if (pageSize < 1 || pageSize > 200) throw new IllegalArgumentException("每页条数需在 1 到 200 之间");
        DateHelper.DateRange range = DateHelper.normalizeDateRange(bo.getStartTime(), bo.getEndTime());
        bo.setStartTime(range.startTime());
        bo.setEndTime(range.endTime());
        OrderCursor position = OrderCursor.decode(cursor);
        // 多取一条判断是否还有下一页，避免额外 COUNT 依赖
        List<OOrder> rows = orderMapper.selectCursorPage(bo,
                position == null ? null : position.createTime(), position == null ? null : position.id(), false, pageSize + 1);
        boolean hasMore = rows.size() > pageSize;
        if (hasMore) rows = new ArrayList<>(rows.subList(0, pageSize));
        attachOrderItems(rows);
        CursorPageResult<OOrder> result = new CursorPageResult<>();
        result.setRows(rows);
        result.setPageSize(pageSize);
        result.setHasMore(hasMore);
        result.setNextCursor(hasMore && !rows.isEmpty() ? OrderCursor.encode(rows.get(rows.size() - 1)) : null);
        // 总数只在首页或显式请求时计算，后续翻页只走索引范围扫描
        result.setTotal(includeTotal ? orderMapper.selectCursorCount(bo) : null);
        return result;
    }

    private void attachOrderItems(List<OOrder> orders) {
        if (orders == null || orders.isEmpty()) return;
        List<String> orderIds = orders.stream().map(OOrder::getId).toList();
        Map<String, List<OrderItemListVo>> items = orderItemMapper.selectOrderItemListByOrderIds(orderIds)
                .stream().collect(Collectors.groupingBy(OrderItemListVo::getOrderId));
        orders.forEach(order -> order.setItemVoList(items.getOrDefault(order.getId(), Collections.emptyList())));
    }

    /**
     * 待分配发货清单
     *
     * @param bo
     * @param pageQuery
     * @return
     */
    @Override
    public PageResult<OOrder> queryWaitDistOrderPageList(OrderSearchRequest bo, PageQuery pageQuery) {
        DateHelper.DateRange range = DateHelper.normalizeDateRange(bo.getStartTime(), bo.getEndTime());
        bo.setStartTime(range.startTime());
        bo.setEndTime(range.endTime());

        LambdaQueryWrapper<OOrder> queryWrapper = new LambdaQueryWrapper<OOrder>()
                .eq(bo.getShopId() != null, OOrder::getShopId, bo.getShopId())
                .eq(bo.getMerchantId()!=null,OOrder::getMerchantId, bo.getMerchantId())
                .eq(org.springframework.util.StringUtils.hasText(bo.getOrderNum()), OOrder::getOrderNum, bo.getOrderNum())
                .eq(OOrder::getOrderStatus, 1)
//                .eq(bo.getRefundStatus()!=null,OOrder::getRefundStatus,bo.getRefundStatus())
                .eq(bo.getShopType() != null, OOrder::getShopType, bo.getShopType())
                .ge(org.springframework.util.StringUtils.hasText(bo.getStartTime()), OOrder::getOrderTime, bo.getStartTime()+ " 00:00:00")
                .le(org.springframework.util.StringUtils.hasText(bo.getEndTime()), OOrder::getOrderTime, bo.getEndTime()+ " 23:59:59")
                .ne(OOrder::getDistStatus, 2)//没有全部分配
                ;

        // 排序与游标分页保持同一稳定口径：order_time 相同时用 id 倒序打破平局，避免翻页重复/漏单。
        // 对应复合索引 docs/migrations/20261220_order_time_id_index.sql: (order_time, id)
        pageQuery.setOrderByColumn("order_time,id");
        pageQuery.setIsAsc("desc");
        Page<OOrder> pages = orderMapper.selectPage(pageQuery.build(), queryWrapper);

        List<String> orderIds = pages.getRecords().stream().map(OOrder::getId).toList();
        Map<String, List<OOrderItem>> itemGroups = orderIds.isEmpty() ? Collections.emptyMap()
                : orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>()
                        .in(OOrderItem::getOrderId, orderIds)
                        .eq(OOrderItem::getHasPushErp, 0))
                .stream().collect(Collectors.groupingBy(OOrderItem::getOrderId));
        pages.getRecords().forEach(order -> order.setItemList(itemGroups.getOrDefault(order.getId(), Collections.emptyList())));
        return PageResult.build(pages);
    }

    @Override
    public ResultVo<Long> updateOrderStatus(String orderNo, Integer orderStatus, Integer refundStatus) {
        List<OOrder> shopOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, orderNo));
        if (shopOrders != null && shopOrders.size() > 0) {
            OOrder update = new OOrder();
            update.setId(shopOrders.get(0).getId());
            update.setOrderStatus(orderStatus);
            update.setUpdateBy("更新订单状态");
            update.setUpdateTime(LocalDateTime.now());
            orderMapper.updateById(update);
            return ResultVo.success(Long.parseLong(shopOrders.get(0).getId()));
        }
        return ResultVo.error("未找到数据");
    }

    /**
     * 已经发货的list（去除分配给供应商发货的）
     *
     * @param bo
     * @param pageQuery
     * @return
     */
    @Override
    public PageResult<OOrder> querySelfShippedPageList(OrderSearchRequest bo, PageQuery pageQuery) {
        LambdaQueryWrapper<OOrder> queryWrapper = new LambdaQueryWrapper<OOrder>()
                .eq(bo.getMerchantId() != null, OOrder::getMerchantId, bo.getMerchantId())
                .eq(bo.getShopId() != null, OOrder::getShopId, bo.getShopId())
                .eq(bo.getShopType() != null, OOrder::getShopType, bo.getShopType())
                .eq(OOrder::getShipStatus, 2)//发货状态 0 待发货 1 已分配供应商发货 2全部发货
                .lt(OOrder::getDistStatus, 2)//ship_type发货方 0 自己发货1联合发货2供应商发货
                .eq(org.springframework.util.StringUtils.hasText(bo.getOrderNum()), OOrder::getOrderNum, bo.getOrderNum());
        Page<OOrder> pages = orderMapper.selectPage(pageQuery.build(), queryWrapper);

        List<String> orderIds = pages.getRecords().stream().map(OOrder::getId).toList();
        Map<String, List<OOrderItem>> itemGroups = orderIds.isEmpty() ? Collections.emptyMap()
                : orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>()
                        .in(OOrderItem::getOrderId, orderIds)
                        .eq(OOrderItem::getShipStatus, 2)
                        .eq(OOrderItem::getShipType, 0)
                        .eq(OOrderItem::getShipperId, 0))
                .stream().collect(Collectors.groupingBy(OOrderItem::getOrderId));
        pages.getRecords().forEach(order -> order.setItemList(itemGroups.getOrDefault(order.getId(), Collections.emptyList())));
        return PageResult.build(pages);
    }

    @Override
    public OOrder queryDetailAndCouponById(Long id) {
        OOrder oOrder = orderMapper.selectById(id);
        if (oOrder != null) {
//           oOrder.setItemList(orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>().eq(OOrderItem::getOrderId, oOrder.getId())));
            oOrder.setItemVoList(orderItemMapper.selectOrderItemListByOrderId(id));
            // 获取发货记录(发货表，多个快递单号就是拆单发货)
            List<OOrderStocking> shipOrderList = shipOrderMapper.selectList(new LambdaQueryWrapper<OOrderStocking>().eq(OOrderStocking::getOrderNum, oOrder.getOrderNum()));
            oOrder.setLogistics(shipOrderList);

//            oOrder.setLogistics(shipMapper.selectList(new LambdaQueryWrapper<OShipment>().eq(OShipment::getOrderNums,oOrder.getOrderNum())));
            // 获取优惠信息
            if (oOrder.getShopType() == EnumShopType.TAO.getIndex()) {
                oOrder.setDiscounts(orderMapper.getTaoOrderDiscount(oOrder.getOrderNum()));
            } else if (oOrder.getShopType() == EnumShopType.JD.getIndex()) {
                oOrder.setDiscounts(orderMapper.getJdOrderDiscount(oOrder.getOrderNum()));
            } else if (oOrder.getShopType() == EnumShopType.PDD.getIndex()) {
                List<OrderDiscountVo> discountVoList = new ArrayList<>();
                if (oOrder.getPlatformDiscount() != null && oOrder.getPlatformDiscount() > 0) {
                    OrderDiscountVo vo = new OrderDiscountVo();
                    vo.setName("平台优惠");
                    vo.setDiscountAmount(oOrder.getPlatformDiscount().toString());
                    vo.setDescription("平台优惠");
                    discountVoList.add(vo);
                    oOrder.setDiscounts(discountVoList);
                }
            } else if (oOrder.getShopType() == EnumShopType.DOU.getIndex()) {
                List<OrderDiscountVo> discountVoList = new ArrayList<>();
                if (oOrder.getPlatformDiscount() != null && oOrder.getPlatformDiscount() > 0) {
                    OrderDiscountVo vo = new OrderDiscountVo();
                    vo.setName("平台优惠");
                    vo.setDiscountAmount(oOrder.getPlatformDiscount().toString());
                    vo.setDescription("平台优惠");
                    discountVoList.add(vo);
                    oOrder.setDiscounts(discountVoList);
                }
            }
            if(oOrder.getDiscounts()==null){
                oOrder.setDiscounts(new ArrayList<>());
            }
        }

        return oOrder;
    }

    @Override
    public OOrder queryDetailById(Long id) {
        OOrder oOrder = orderMapper.selectById(id);
        if (oOrder != null) {
            oOrder.setItemList(orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>().eq(OOrderItem::getOrderId, oOrder.getId())));
//            oOrder.setItemVoList(orderItemMapper.selectOrderItemListByOrderId(id));
        }
        return oOrder;
    }

    @Override
    public OOrder queryDetailByOrderNum(String orderNum) {
        OOrder oOrder = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, orderNum)).stream().findFirst().orElse(null);
        if (oOrder != null) {
            oOrder.setItemList(orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>().eq(OOrderItem::getOrderId, oOrder.getId())));
        }
        return oOrder;
    }

    @Override
    public OOrder queryByOrderNum(String orderNum) {
        OOrder oOrder = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, orderNum)).stream().findFirst().orElse(null);
        return oOrder;
    }

    @Override
    public List<OOrder> searchOrderConsignee(String consignee) {
        LambdaQueryWrapper<OOrder> qw = new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderStatus, 1).likeRight(OOrder::getReceiverName, consignee);
        return orderMapper.selectList(qw);
    }

    @Override
    public List<OOrderItem> searchOrderItemByReceiverMobile(String receiverMobile) {
        List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderStatus, 1).eq(OOrder::getReceiverMobile, receiverMobile));
        List<OOrderItem> orderItemList = new ArrayList<>();
        if (oOrders != null) {
            for (OOrder order : oOrders) {
                orderItemList.addAll(orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>().eq(OOrderItem::getOrderId, order.getId())));
            }
        }
        return orderItemList;
    }

    @Override
    public List<OOrderItem> queryItemList(String orderId) {
        return orderItemMapper.selectList(new LambdaQueryWrapper<OOrderItem>().eq(OOrderItem::getOrderId, orderId));
    }

    /**
     * 待发货统计
     *
     * @param merchantId
     * @return
     */
    @Override
    public List<WaitShipReportVo> waitOrderReport(Long merchantId) {
        List<WaitShipReportVo> report = orderMapper.waitOrderReport(merchantId);
        return report;
    }

    @Override
    public List<SalesDailyVo> salesDaily() {
        return orderMapper.salesDaily(0L,0L);
    }

    @Override
    public SalesDailyVo getTodaySalesDaily(Long merchantId) {
        return orderMapper.getTodaySalesDaily(merchantId);
    }

    @Override
    public Integer getWaitShipOrderAllCount(Long merchantId) {
        return orderMapper.getWaitShipOrderAllCount(merchantId);
    }

    /**
     * 手动发货 (根据发货的仓库来记录谁备货出库)
     *
     * @param shipBo
     * @param createBy
     * @return
     */
    @Transactional
    @Override
    public ResultVo<Long> localManualShipmentOrder(ErpOrderShipBo shipBo, String createBy) {
        return manualShipmentWork.localManualShipmentOrder(shipBo, createBy);
    }

    /**
     * 推送订单到云仓
     *
     * @param
     * @param
     * @param
     * @return
     */
    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo<Long> pushOrderToCloudWarehouse(PushToCloudWarehouseOrderBo bo) {
        return cloudWarehousePushWork.pushOrderToCloudWarehouse(bo);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo cancelShopOrder(Long shopOrderId) {
        ShopOrder shopOrder = shopOrderService.getById(shopOrderId);
        if(shopOrder!=null){
            List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, shopOrder.getOrderId()).eq(OOrder::getShopId, shopOrder.getShopId()));
            for (var order:oOrders){
                // 取消订单库，改成直接删除
                orderMapper.deleteById(order.getId());
                orderItemMapper.delete(new LambdaQueryWrapper<OOrderItem>().eq(OOrderItem::getOrderId,order.getId()));
//
//                OOrder update = new OOrder();
//                update.setId(order.getId());
//                update.setOrderStatus(11);
//                update.setCancelReason(shopOrder.getCancelReason());
//                update.setUpdateTime(LocalDateTime.now());
//                update.setUpdateBy("系统通知取消订单");
//                orderMapper.updateById(update);

//                OOrderItem item = new OOrderItem();
//                item.setRefundStatus(11);
//                orderItemMapper.update(item,new LambdaQueryWrapper<OOrderItem>().eq(OOrderItem::getOrderId,order.getId()));

                // 取消发货订单
                List<OOrderStocking> oOrderStockings = shipOrderMapper.selectList(new LambdaQueryWrapper<OOrderStocking>().eq(OOrderStocking::getOOrderId, order.getId()));
                if(!oOrderStockings.isEmpty()){
                    for(OOrderStocking oOrderStocking : oOrderStockings){
                        // 取消订单，直接删除
                        shipOrderMapper.deleteById(oOrderStocking.getId());
                        shipOrderItemMapper.delete(new LambdaQueryWrapper<OOrderStockingItem>().eq(OOrderStockingItem::getShipOrderId,oOrderStocking.getId()));
                    }
                }
                log.info("======取消订单成功=======");
            }
        }else{
            log.error("没有找到店铺订单：{}",shopOrderId);
        }
        return ResultVo.success();
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo cancelDouOrderMessage(String douOrderId) {

        List<OOrder> oOrders = orderMapper.selectList(new LambdaQueryWrapper<OOrder>().eq(OOrder::getOrderNum, douOrderId));
        if (!oOrders.isEmpty()) {
            for (var order : oOrders) {
                // 取消订单库
                OOrder update = new OOrder();
                update.setId(order.getId());
                update.setOrderStatus(11);
                update.setCancelReason("");
                update.setUpdateTime(LocalDateTime.now());
                update.setUpdateBy("平台通知取消订单");
                orderMapper.updateById(update);

                // 更新子订单
                OOrderItem item = new OOrderItem();
                item.setRefundStatus(4);
                item.setUpdateTime(LocalDateTime.now());
                item.setUpdateBy("平台通知取消订单");

                orderItemMapper.update(item, new LambdaQueryWrapper<OOrderItem>().eq(OOrderItem::getOrderId, order.getId()));

                // 取消发货订单
                List<OOrderStocking> oOrderStockings = shipOrderMapper.selectList(new LambdaQueryWrapper<OOrderStocking>().eq(OOrderStocking::getOOrderId, order.getId()));
                if (!oOrderStockings.isEmpty()) {
                    for (OOrderStocking oOrderStocking : oOrderStockings) {
                        OOrderStocking oOrderStockingUpdate = new OOrderStocking();
                        oOrderStockingUpdate.setId(oOrderStocking.getId());
                        oOrderStockingUpdate.setOrderStatus(11);
                        oOrderStockingUpdate.setUpdateBy("取消订单");
                        oOrderStockingUpdate.setUpdateTime(LocalDateTime.now());
                        shipOrderMapper.updateById(oOrderStockingUpdate);

                        // 取消子订单
                        OOrderStockingItem shipItem = new OOrderStockingItem();
                        shipItem.setRefundStatus(4);
                        shipItem.setUpdateTime(LocalDateTime.now());
                        shipItem.setUpdateBy("平台通知取消订单");
                        shipOrderItemMapper.update(shipItem,new LambdaQueryWrapper<OOrderStockingItem>().eq(OOrderStockingItem::getShipOrderId,oOrderStocking.getId()));
                    }
                }
                log.info("======取消订单成功=======");
            }
        }
        return ResultVo.success();
    }

}




