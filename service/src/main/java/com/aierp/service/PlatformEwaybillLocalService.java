package com.aierp.service;

import com.aierp.model.entity.OOrder;

import java.time.LocalDateTime;

/**
 * 平台电子面单本地落库服务：把“订单回写运单号 + 面单记录保存”放在同一个事务中。
 */
public interface PlatformEwaybillLocalService {

    /** 取号中（并发占位状态，复用 waybill_status 字段） */
    int WAYBILL_STATUS_LOCKED = 9;

    /**
     * 取号成功后在同一事务内回写订单运单号并保存面单记录。
     *
     * @return true 提交成功；false 表示订单状态或取号锁归属已变化（此时不写入任何数据）
     */
    boolean commitWaybillCode(OOrder order, String trackNo, String waybillOrderId, String company,
                              String goodsDetail, String logisticsCode, String templateUrl,
                              String lockToken, String username, LocalDateTime now);
}