package com.aierp.mapper;

import com.aierp.model.entity.ErpStockOut;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
* @author qilip
* @description 针对表【wms_stock_out(出库单)】的数据库操作Mapper
* @createDate 2025-02-16 10:53:33
* @Entity com.aierp.module.wms.domain.WmsStockOut
*/
public interface ErpStockOutMapper extends BaseMapper<ErpStockOut> {

    /**
     * 出库明细报表（按商品SKU汇总已完成的出库数量）
     */
    @Select("<script>" +
            "SELECT i.goods_image AS goodsImage, i.sku_code AS skuCode, i.goods_name AS goodsName, " +
            "i.sku_name AS skuName, i.out_quantity AS outQuantity, i.pur_price AS purPrice, " +
            "i.shop_group_id AS shopGroupId, i.complete_time AS completeTime " +
            "FROM erp_stock_out_item i " +
            "WHERE i.out_quantity &gt; 0 AND i.complete_time IS NOT NULL " +
            "<if test='skuCode != null and skuCode != \"\"'> AND i.sku_code LIKE CONCAT('%', #{skuCode}, '%')</if>" +
            "<if test='shopId != null'> AND i.shop_id = #{shopId}</if>" +
            "<if test='shopGroupId != null'> AND i.shop_group_id = #{shopGroupId}</if>" +
            "<if test='startDate != null and startDate != \"\"'> AND i.complete_time &gt;= #{startDate}</if>" +
            "<if test='endDate != null and endDate != \"\"'> AND i.complete_time &lt; DATE_ADD(#{endDate}, INTERVAL 1 DAY)</if>" +
            " ORDER BY i.complete_time DESC" +
            "</script>")
    List<Map<String, Object>> selectStockReport(@Param("skuCode") String skuCode,
                                                @Param("shopId") Long shopId,
                                                @Param("shopGroupId") Long shopGroupId,
                                                @Param("startDate") String startDate,
                                                @Param("endDate") String endDate);
}




