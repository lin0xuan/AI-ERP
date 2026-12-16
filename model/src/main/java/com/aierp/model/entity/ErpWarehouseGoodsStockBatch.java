package com.aierp.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 云仓商品库存批次（erp_warehouse_goods_stock_batch）
 */
@TableName("erp_warehouse_goods_stock_batch")
@Data
public class ErpWarehouseGoodsStockBatch implements Serializable {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long inventoryId;
    private String batchNum;
    private Long originQty;
    private Long currentQty;
    private String remark;
    private Long goodsId;
    private String goodsNo;
    private Long warehouseId;
    private Long positionId;
    private String positionNum;
    private LocalDateTime createTime;
    private String createBy;
    private LocalDateTime updateTime;
    private String updateBy;
    private Long vendorId;
    private Long merchantId;
    private Long shopId;
    private Long purId;
    private Long purItemId;
    private Long purPrice;
    private Integer inventoryMode;

    private static final long serialVersionUID = 1L;
}