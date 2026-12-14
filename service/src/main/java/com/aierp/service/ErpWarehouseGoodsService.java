package com.aierp.service;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.model.entity.ErpWarehouseGoodsStock;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * 仓库商品库存 Service
 */
public interface ErpWarehouseGoodsService extends IService<ErpWarehouseGoodsStock> {

    /**
     * 分页查询仓库商品库存
     */
    PageResult<ErpWarehouseGoodsStock> queryPageList(String goodsName, String skuCode, PageQuery pageQuery);

    /**
     * 关联ERP商品SKU
     */
    boolean linkErpSku(Long id, Long erpGoodsSkuId);
}