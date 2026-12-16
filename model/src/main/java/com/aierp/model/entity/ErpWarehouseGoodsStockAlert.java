package com.aierp.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 仓库商品库存预警阈值
 *
 * @TableName erp_warehouse_goods_stock_alert
 */
@TableName("erp_warehouse_goods_stock_alert")
@Data
public class ErpWarehouseGoodsStockAlert implements Serializable {

    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 仓库ID
     */
    private Long warehouseId;

    /**
     * 商品ID（erp_warehouse_goods.id）
     */
    private Long goodsId;

    private String goodsName;

    private Long skuId;

    private String skuCode;

    private String skuName;

    /**
     * 预警阈值：可用库存 <= alertQty 时触发预警
     */
    private Integer alertQty;

    /**
     * 设置阈值时的库存快照
     */
    private Integer currentQty;

    /**
     * 状态：0禁用 1启用
     */
    private Integer status;

    private String createBy;
    private LocalDateTime createTime;
    private String updateBy;
    private LocalDateTime updateTime;
    private String remark;

    private static final long serialVersionUID = 1L;
}