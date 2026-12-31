package com.aierp.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 跨门店调拨申请实体类
 * 记录门店间调拨申请
 * @author qihang
 * @date 2026-04-20
 */
@Data
@TableName("o_goods_inventory_transfer")
public class GoodsInventoryTransfer {

    /** 状态：待审批 */
    public static final int STATUS_PENDING = 1;
    /** 状态：已批准待出库 */
    public static final int STATUS_APPROVED = 2;
    /** 状态：已驳回 */
    public static final int STATUS_REJECTED = 3;
    /** 状态：已出库待入库 */
    public static final int STATUS_OUTBOUND = 4;
    /** 状态：已完成（入库完成） */
    public static final int STATUS_COMPLETED = 5;
    /** 状态：已取消（独立状态码，不再与已完成共用 5） */
    public static final int STATUS_CANCELLED = 6;

    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 申请单号
     */
    private String applyNo;

    /**
     * 申请方门店ID（调入方）
     */
    private Long fromShopId;

    /**
     * 目标门店ID（调出方）
     */
    private Long toShopId;

    /**
     * 申请调拨的批次ID
     */
    private Long batchId;

    /**
     * SKU ID
     */
    private Long skuId;

    /**
     * 申请数量
     */
    private Integer applyQuantity;

    /**
     * 状态：1-待审批，2-已批准待出库，3-已驳回，4-已出库待入库，5-已完成，6-已取消
     */
    private Integer status;

    /**
     * 期望完成时间
     */
    private LocalDateTime expectedTime;

    /**
     * 申请理由
     */
    private String reason;

    /**
     * 审批备注
     */
    private String approvalRemark;

    /**
     * 审批人
     */
    private String approvedBy;

    /**
     * 审批时间
     */
    private LocalDateTime approvedTime;

    /**
     * 调出方出库时间
     */
    private LocalDateTime outboundTime;

    /**
     * 调入方入库时间
     */
    private LocalDateTime inboundTime;

    /**
     * 出库单ID（关联erp_warehouse_stock_out）
     */
    private Long outboundId;

    /**
     * 入库单ID（关联erp_warehouse_stock_in）
     */
    private Long inboundId;

    /**
     * 创建人
     */
    private String createdBy;

    /**
     * 创建时间
     */
    private LocalDateTime createdTime;

    /**
     * 更新时间
     */
    private LocalDateTime updatedTime;
}
