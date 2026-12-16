package com.aierp.model.query;

import lombok.Data;

/**
 * 云仓库存/预警查询条件
 */
@Data
public class VendorStockQuery {

    private Long goodsId;
    private Long skuId;
    private String goodsName;
    private String goodsNum;
    private String skuCode;
    private Long merchantId;
    private Long warehouseId;

    /**
     * 仅看触发预警的库存
     */
    private Boolean onlyAlert;
}