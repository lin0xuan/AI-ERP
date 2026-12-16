package com.aierp.model.vo;

import lombok.Data;

/**
 * 电子面单打印数据（供前端打印组件使用）
 */
@Data
public class WaybillPrintVo {

    /**
     * 订单ID（o_order.id）
     */
    private String orderId;

    /**
     * 平台订单号
     */
    private String orderNum;

    /**
     * 运单号（打印组件 documentID）
     */
    private String waybillCode;

    /**
     * 物流公司编码
     */
    private String logisticsCode;

    /**
     * 加密打印数据（打印组件 encryptedData）
     */
    private String printData;

    /**
     * 打印数据签名（打印组件 signature）
     */
    private String sign;

    /**
     * 打印组件 params（logistics.getShopKey 签名查询串）
     */
    private String params;

    /**
     * 打印模板URL（打印组件 templateURL）
     */
    private String templateUrl;

    /**
     * 商品明细 JSON（供自定义区模板使用）
     */
    private String goodsDetail;

    /**
     * 面单记录状态：1已取号 2已打印 3已发货
     */
    private Integer status;
}