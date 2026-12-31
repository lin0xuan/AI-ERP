package com.aierp.erp.controller.erp;

import com.aierp.common.AjaxResult;
import com.aierp.common.PageQuery;
import com.aierp.common.ResultVo;
import com.aierp.common.TableDataInfo;
import com.aierp.model.entity.ErpPurchaseOrder;
import com.aierp.security.common.BaseController;
import com.aierp.service.VendorSupplyService;
import lombok.AllArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * 供应商供货单 Controller
 * 复用采购单流程：0待审核 -> 1已审核(供应商显示待确认) -> 101供应商已确认 -> 102供应商已发货 -> 2已收货 -> 3已入库
 */
@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/vendor/supply")
public class VendorSupplyController extends BaseController {

    private final VendorSupplyService vendorSupplyService;

    @PreAuthorize("@ss.hasPermi('vendor:supply:list')")
    @GetMapping("/list")
    public TableDataInfo list(@RequestParam(required = false) String orderNum,
                              @RequestParam(required = false) Integer status,
                              @RequestParam(required = false) Long supplierId,
                              PageQuery pageQuery) {
        return getDataTable(vendorSupplyService.querySupplyPage(orderNum, status, supplierId, pageQuery));
    }

    @PreAuthorize("@ss.hasPermi('vendor:supply:query')")
    @GetMapping("/detail/{id}")
    public AjaxResult detail(@PathVariable("id") Long id) {
        ErpPurchaseOrder order = vendorSupplyService.getSupplyDetail(id);
        return order == null ? error("供货单不存在") : success(order);
    }

    @PreAuthorize("@ss.hasPermi('vendor:supply:confirm')")
    @PutMapping("/confirm/{id}")
    public AjaxResult confirm(@PathVariable("id") Long id) {
        ResultVo<Void> result = vendorSupplyService.confirmSupply(id, getUsername());
        return result.getCode() == 0 ? success() : error(result.getMsg());
    }
}