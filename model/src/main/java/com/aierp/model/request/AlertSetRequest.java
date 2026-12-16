package com.aierp.model.request;

import lombok.Data;

/**
 * 设置/更新库存预警阈值请求
 */
@Data
public class AlertSetRequest {

    /**
     * 仓库ID（必填）
     */
    private Long warehouseId;

    /**
     * 仓库商品ID（erp_warehouse_goods.id，必填）
     */
    private Long goodsId;

    private Long skuId;
    private String skuCode;
    private String skuName;
    private String goodsName;

    /**
     * 预警阈值：可用库存 <= alertQty 时预警（必填，>=0）
     */
    private Integer alertQty;

    /**
     * 状态：0禁用 1启用，默认启用
     */
    private Integer status;

    private String remark;
}