package com.aierp.model.request;

import lombok.Data;

import java.util.List;

/**
 * 电子面单操作请求（取号 / 发货 / 回收单号）
 */
@Data
public class EwaybillActionRequest {

    /**
     * 订单ID列表（o_order.id）
     */
    private List<String> ids;

    /**
     * 订单ID（回收单号）
     */
    private String id;

    /**
     * 电子面单账户ID（oms_shop_waybill_account.id）
     */
    private Long accountId;
}