package com.aierp.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 仓库商品库存
 *
 * @TableName erp_warehouse_goods_stock
 */
@TableName("erp_warehouse_goods_stock")
@Data
public class ErpWarehouseGoodsStock implements Serializable {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String goodsNo;
    private String goodsName;
    private String ownerNo;
    private String ownerName;
    private String warehouseNo;
    private String warehouseName;
    private String sellerGoodsSign;
    private Integer stockStatus;
    private Integer stockType;
    private Integer totalNum;
    private Integer usableNum;
    private String ext1;
    private Double totalNumValue;
    private Double usableNumValue;
    private Long erpGoodsId;
    private Long erpGoodsSkuId;
    private String createBy;
    private LocalDateTime createTime;
    private String updateBy;
    private LocalDateTime updateTime;
    private Long merchantId;
    private Long goodsId;
    private Long warehouseId;
    private String warehouseType;
    private String erpGoodsNo;
    private String erpGoodsSign;
    private Long shopId;

    /**
     * 页面展示用：SKU编码
     */
    @TableField(exist = false)
    private String skuCode;

    /**
     * 页面展示用：可用库存
     */
    @TableField(exist = false)
    private Integer quantity;

    @TableField(exist = false)
    private static final long serialVersionUID = 1L;
}