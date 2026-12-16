package com.aierp.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 云仓入库单（erp_warehouse_stock_in）
 */
@TableName("erp_warehouse_stock_in")
@Data
public class ErpWarehouseStockIn implements Serializable {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String stockInNum;

    /**
     * 来源：0自己入库 1商户申请入库
     */
    private Integer sourceType;

    private String sourceNo;
    private Integer goodsUnit;
    private Integer goodsSkuUnit;
    private Integer total;
    private String remark;
    private Long applyId;
    private String applyMan;
    private String applyMobile;
    private Long stockInOperatorId;
    private String stockInOperator;
    private LocalDateTime stockInTime;

    /**
     * 状态：0申请中 1待入库 2已入库
     */
    private Integer status;

    private String createBy;
    private LocalDateTime createTime;
    private String updateBy;
    private LocalDateTime updateTime;
    private Long vendorId;
    private String vendorName;
    private Long merchantId;
    private String merchantName;

    /**
     * 来源类型：1采购入库 2退货入库 3盘盈入库
     */
    private Integer stockInType;

    @TableField(exist = false)
    private List<ErpWarehouseStockInItem> itemList;

    private static final long serialVersionUID = 1L;
}