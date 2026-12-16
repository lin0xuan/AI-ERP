package com.aierp.model.request;

import lombok.Data;

import java.util.List;

/**
 * 云仓入库申请请求
 */
@Data
public class StockInApplyRequest {

    /**
     * 供应商（云仓）ID
     */
    private Long vendorId;

    private String applyMan;
    private String applyMobile;
    private String remark;

    private List<Item> items;

    @Data
    public static class Item {
        private Long goodsId;
        private String goodsNo;
        private String goodsName;
        private String goodsImage;
        private String skuName;
        private Integer quantity;
        private String remark;
    }
}