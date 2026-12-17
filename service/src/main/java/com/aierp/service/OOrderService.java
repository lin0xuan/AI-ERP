package com.aierp.service;

import com.aierp.model.entity.OOrder;
import com.aierp.model.entity.OOrderItem;
import com.aierp.model.bo.ErpOrderShipBo;
import com.aierp.model.bo.PushToCloudWarehouseOrderBo;
import com.aierp.model.vo.SalesDailyVo;
import com.aierp.model.vo.WaitShipReportVo;
import com.aierp.request.OrderSearchRequest;
import com.baomidou.mybatisplus.extension.service.IService;
import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.CursorPageResult;
import com.aierp.common.ResultVo;



import java.util.List;

/**
* @author qilip
* @description 针对表【o_order(订单表)】的数据库操作Service
* @createDate 2024-03-09 13:15:57
*/
public interface OOrderService extends IService<OOrder> {

    ResultVo<Long> erpOrderMessage(String orderNum);
    ResultVo<Long> shopOrderMessage(Long shopOrderId);
    List<OOrder> getList(OOrder order);
    PageResult<OOrder> queryPageList(OrderSearchRequest bo, PageQuery pageQuery);
    /** 深分页推荐入口：基于 (create_time, id) 复合索引的键集游标；queryPageList 保留为 OFFSET 基准对照。 */
    CursorPageResult<OOrder> queryCursorPage(OrderSearchRequest bo, String cursor, int pageSize, boolean includeTotal);
    PageResult<OOrder> queryWaitDistOrderPageList(OrderSearchRequest bo, PageQuery pageQuery);

    /**
     * 更新订单状态
     * @param orderNo
     * @param orderStatus
     * @param refundStatus
     * @return
     */
    ResultVo<Long> updateOrderStatus(String orderNo, Integer orderStatus, Integer refundStatus);
    /**
     * 已经发货的list(自己发货)
     * @param bo
     * @param pageQuery
     * @return
     */
    PageResult<OOrder> querySelfShippedPageList(OrderSearchRequest bo, PageQuery pageQuery);

    OOrder queryDetailAndCouponById(Long id);
    OOrder queryDetailById(Long id);

    OOrder queryDetailByOrderNum(String orderNum);
    OOrder queryByOrderNum(String orderNum);

    List<OOrder> searchOrderConsignee(String consignee);
    List<OOrderItem> searchOrderItemByReceiverMobile(String receiverMobile);
    List<OOrderItem> queryItemList(String orderId);

    /**
     * 待发货统计
     * @return
     */
    List<WaitShipReportVo> waitOrderReport(Long merchantId);
    List<SalesDailyVo> salesDaily();
    SalesDailyVo getTodaySalesDaily(Long merchantId);
    Integer getWaitShipOrderAllCount(Long merchantId);
//    ResultVo<Integer> saveWaybillCode(String orderNum,Long shopId,Integer shopType, String WaybillCode);
    /**
     * 手动发货(本地发货)
     * @param shipBo
     * @return 返回备货单id
     */
    ResultVo<Long> localManualShipmentOrder(ErpOrderShipBo shipBo, String createBy);

    /**
     * 推送订单到云仓（京东云仓、系统云仓）
     * @param
     * @param
     * @return
     */
    ResultVo<Long> pushOrderToCloudWarehouse(PushToCloudWarehouseOrderBo bo);

    /**
     * 取消店铺订单
     * @param shopOrderId
     * @return
     */
    ResultVo cancelShopOrder(Long shopOrderId);

    /**
     * 取消抖店订单
     * @param douOrderId
     * @return
     */
    ResultVo cancelDouOrderMessage(String douOrderId);
}
