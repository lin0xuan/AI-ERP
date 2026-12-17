package com.aierp.mapper;

import com.aierp.model.entity.OOrder;
import com.aierp.model.vo.OrderDiscountVo;
import com.aierp.model.vo.SalesDailyVo;
import com.aierp.model.vo.WaitShipReportVo;
import com.aierp.request.OrderSearchRequest;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import java.time.LocalDateTime;


import java.util.List;

/**
* @author TW
* @description 针对表【o_order(订单表)】的数据库操作Mapper
* @createDate 2024-03-11 14:24:49
* @Entity com.aierp.model.entity.OOrder
*/
public interface OOrderMapper extends BaseMapper<OOrder> {
    List<OrderDiscountVo> getTaoOrderDiscount(String tid);
    List<OrderDiscountVo> getJdOrderDiscount(String orderId);


    List<SalesDailyVo> salesDaily(@Param("merchantId") Long merchantId,@Param("shopId") Long shopId);
    /**
     * 待发货统计
     * @param merchantId
     * @return
     */
    List<WaitShipReportVo> waitOrderReport(@Param("merchantId") Long merchantId);
    SalesDailyVo getTodaySalesDaily(@Param("merchantId") Long merchantId);
    Integer getWaitShipOrderAllCount(@Param("merchantId") Long merchantId);

    /** 按 (create_time, id) 降序的键集分页；prev=true 时先取游标之前的记录（升序返回，由服务层翻转）。 */
    List<OOrder> selectCursorPage(@Param("bo") OrderSearchRequest bo,
                                  @Param("cursorTime") LocalDateTime cursorTime,
                                  @Param("cursorId") Long cursorId,
                                  @Param("prev") boolean prev,
                                  @Param("limit") int limit);

    long selectCursorCount(@Param("bo") OrderSearchRequest bo);

}




