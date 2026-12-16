package com.aierp.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 云仓入库单明细（erp_warehouse_stock_in_item）
 */
@TableName("erp_warehouse_stock_in_item")
@Data
public class ErpWarehouseStockInItem implements Serializable {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long stockInId;
    private Long goodsId;
    private String goodsNo;
    private String goodsName;
    private String goodsImage;
    private String skuName;
    private Integer quantity;
    private Integer inQuantity;
    private String remark;

    /**
     * 状态：0待入库 2已入库
     */
    private Integer status;

    private String createBy;
    private LocalDateTime createTime;
    private String updateBy;
    private LocalDateTime updateTime;
    private Long warehouseId;
    private Long positionId;
    private String positionNum;
    private Long vendorId;
    private Long merchantId;

    private static final long serialVersionUID = 1L;
}