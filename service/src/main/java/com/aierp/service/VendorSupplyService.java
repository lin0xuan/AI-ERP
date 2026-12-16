package com.aierp.service;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import com.aierp.model.entity.ErpPurchaseOrder;

/**
 * 供应商供货单 Service。
 * 复用采购单表 erp_purchase_order / erp_purchase_order_item，从供应商视角查询和确认。
 */
public interface VendorSupplyService {

    /**
     * 分页查询供货单（仅返回已审核及之后的单据）
     */
    PageResult<ErpPurchaseOrder> querySupplyPage(String orderNum, Integer status, Long supplierId, PageQuery pageQuery);

    /**
     * 供货单详情
     */
    ErpPurchaseOrder getSupplyDetail(Long id);

    /**
     * 供应商确认供货：状态 1（已审核/待确认） -> 101（供应商已确认）
     */
    ResultVo<Void> confirmSupply(Long id, String username);
}