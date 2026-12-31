package com.aierp.erp.controller.erp;

import com.aierp.common.AjaxResult;
import com.aierp.common.PageQuery;
import com.aierp.common.ResultVo;
import com.aierp.common.TableDataInfo;
import com.aierp.model.entity.ErpWarehouseStockIn;
import com.aierp.model.query.VendorStockQuery;
import com.aierp.model.request.AlertSetRequest;
import com.aierp.model.request.StockInApplyRequest;
import com.aierp.model.vo.VendorStockInventoryVo;
import com.aierp.security.common.BaseController;
import com.aierp.service.VendorStockService;
import lombok.AllArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * 云仓库存 / 库存预警 / 云仓入库申请 Controller
 */
@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/vendor_stock")
public class VendorStockController extends BaseController {

    private final VendorStockService vendorStockService;

    /**
     * 云仓库存列表（含预警状态与批次明细）
     */
    @PreAuthorize("@ss.hasPermi('vendor:stock:list')")
    @GetMapping("/inventory_list")
    public TableDataInfo inventoryList(VendorStockQuery query, PageQuery pageQuery) {
        return getDataTable(vendorStockService.queryInventoryPage(query, pageQuery));
    }

    /**
     * 云仓库存详情
     */
    @PreAuthorize("@ss.hasPermi('vendor:stock:query')")
    @GetMapping("/inventory_detail/{id}")
    public AjaxResult inventoryDetail(@PathVariable("id") Long id) {
        VendorStockInventoryVo detail = vendorStockService.getInventoryDetail(id);
        return detail == null ? error("库存记录不存在") : success(detail);
    }

    /**
     * 设置/更新库存预警阈值
     */
    @PreAuthorize("@ss.hasPermi('vendor:stock:edit')")
    @PostMapping("/alert_set")
    public AjaxResult alertSet(@RequestBody AlertSetRequest request) {
        ResultVo<Void> result = vendorStockService.saveAlert(request, getUsername());
        return result.getCode() == 0 ? success() : error(result.getMsg());
    }

    /**
     * 云仓入库申请列表
     */
    @PreAuthorize("@ss.hasPermi('vendor:stock:list')")
    @GetMapping("/stock_in_list")
    public TableDataInfo stockInList(@RequestParam(required = false) String stockInNum,
                                     @RequestParam(required = false) Long vendorId,
                                     @RequestParam(required = false) String stockInTime,
                                     @RequestParam(required = false) Integer status,
                                     PageQuery pageQuery) {
        return getDataTable(vendorStockService.queryStockInPage(stockInNum, vendorId, stockInTime, status, pageQuery));
    }

    /**
     * 云仓入库申请详情
     */
    @PreAuthorize("@ss.hasPermi('vendor:stock:query')")
    @GetMapping("/stock_in_detail/{id}")
    public AjaxResult stockInDetail(@PathVariable("id") Long id) {
        ErpWarehouseStockIn detail = vendorStockService.getStockInDetail(id);
        return detail == null ? error("入库申请不存在") : success(detail);
    }

    /**
     * 新建云仓入库申请
     */
    @PreAuthorize("@ss.hasPermi('vendor:stock:edit')")
    @PostMapping("/stock_in_apply")
    public AjaxResult stockInApply(@RequestBody StockInApplyRequest request) {
        ResultVo<Long> result = vendorStockService.applyStockIn(request, getUserId(), getUsername());
        return result.getCode() == 0 ? success(result.getData()) : error(result.getMsg());
    }
}