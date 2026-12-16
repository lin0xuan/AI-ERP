package com.aierp.model.vo;

import com.aierp.model.entity.ErpWarehouseGoodsStockBatch;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 云仓库存列表/详情展示对象（库存 + SKU 信息 + 预警阈值 + 批次明细）
 */
@Data
public class VendorStockInventoryVo implements Serializable {

    private Long id;
    private Long warehouseId;
    private String warehouseName;
    private String warehouseType;
    private Long merchantId;

    /**
     * 仓库商品ID（erp_warehouse_goods.id）
     */
    private Long goodsId;
    private String goodsNo;
    private String goodsName;
    private String goodsImg;

    private Long erpGoodsId;
    private Long erpGoodsSkuId;
    private Long skuId;
    private String skuCode;
    private String skuName;

    private String sellerGoodsSign;
    private String erpGoodsSign;
    private String erpGoodsNo;

    private Integer totalNum;
    private Integer usableNum;

    /**
     * 兼容旧前端字段：当前可用库存
     */
    private Integer quantity;

    /**
     * 1良品 2残品
     */
    private Integer stockStatus;
    private Integer stockType;

    /**
     * 预警阈值（未设置时为 null）
     */
    private Integer alertQty;
    private Integer alertStatus;
    private Long alertId;
    private String alertRemark;

    /**
     * 是否触发预警：已启用阈值且可用库存 <= 阈值
     */
    private Boolean alerting;

    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    /**
     * 批次明细
     */
    private List<ErpWarehouseGoodsStockBatch> detailList;

    private static final long serialVersionUID = 1L;
}