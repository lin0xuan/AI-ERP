package com.aierp.service;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import com.aierp.model.entity.ErpWarehouseStockIn;
import com.aierp.model.query.VendorStockQuery;
import com.aierp.model.request.AlertSetRequest;
import com.aierp.model.request.StockInApplyRequest;
import com.aierp.model.vo.VendorStockInventoryVo;

/**
 * 云仓库存 / 库存预警 / 云仓入库申请 Service
 */
public interface VendorStockService {

    /**
     * 云仓库存分页列表（含 SKU、预警阈值、批次明细）
     */
    PageResult<VendorStockInventoryVo> queryInventoryPage(VendorStockQuery query, PageQuery pageQuery);

    /**
     * 云仓库存详情
     */
    VendorStockInventoryVo getInventoryDetail(Long id);

    /**
     * 设置/更新库存预警阈值（按 warehouse_id + goods_id 唯一键 upsert）
     */
    ResultVo<Void> saveAlert(AlertSetRequest request, String username);

    /**
     * 云仓入库申请分页列表
     */
    PageResult<ErpWarehouseStockIn> queryStockInPage(String stockInNum, Long vendorId, String stockInTime, Integer status, PageQuery pageQuery);

    /**
     * 云仓入库申请详情（含明细）
     */
    ErpWarehouseStockIn getStockInDetail(Long id);

    /**
     * 新建云仓入库申请
     */
    ResultVo<Long> applyStockIn(StockInApplyRequest request, Long applyId, String username);
}