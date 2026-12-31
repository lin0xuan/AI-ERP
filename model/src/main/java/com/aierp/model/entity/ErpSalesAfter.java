package com.aierp.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 内销订单售后表
 * @TableName erp_sales_after
 */
@Data
@TableName("erp_sales_after")
public class ErpSalesAfter implements Serializable {
    /**
     * 主键id
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 类型（10退货退款；11仅退款；20换货；）
     */
    private Integer type;

    /**
     * 店铺id
     */
    private Long shopId;
    /** 店铺类型（展示辅助字段，erp_sales_after 表无 shop_type 列，不参与持久化） */
    @TableField(exist = false)
    private Integer shopType;

    private Long merchantId;

    /**
     * 退款单号
     */
    private String refundNum;

    /**
     * 订单号
     */
    private String orderId;

    /**
     * 子订单号
     */
    private String orderItemId;

    /**
     * 订单id
     */
    private String orderNum;

    /**
     * 状态（10005等待卖家处理 10006等待卖家发货 10011退款关闭 10010退款完成 10020售后成功 10021售后失败 10090退款中 10091换货成功 10092换货失败 ）
     */
    private Integer status;

    /**
     * 备注
     */
    private String remark;

    /**
     * 
     */
    private LocalDateTime createTime;

    /**
     * 
     */
    private String createBy;

    /**
     * 
     */
    private LocalDateTime updateTime;

    /**
     * 
     */
    private LocalDateTime updateBy;

    /**
     * 第三方平台skuId
     */
    private String skuId;

    /**
     * 商品id(o_goods外键)
     */
    private Long goodsId;

    /**
     * 商品skuid(o_goods_sku外键)
     */
    private Long goodsSkuId;

    /**
     * 商品标题
     */
    private String goodsTitle;

    /**
     * 商品图片
     */
    private String goodsImg;

    /**
     * 商品编码
     */
    private String goodsNum;

    /**
     * 商品规格
     */
    private String goodsSpec;

    /**
     * 商品规格编码
     */
    private String skuNum;

    /**
     * 子订单金额
     */
    private Double itemAmount;

    /**
     * 退款金额
     */
    private Double refundFee;

    /**
     * 买家是否需要退货。可选值:1(是),0(否)
     */
    private Integer hasGoodReturn;

    /**
     * 退货数量
     */
    private Long refundQuantity;

    /**
     * 退货物流公司
     */
    private String returnLogisticsCompany;

    /**
     * 退货物流单号
     */
    private String returnLogisticsCode;

    /**
     * 收货时间
     */
    private LocalDateTime receiveTime;

    private static final long serialVersionUID = 1L;
}
