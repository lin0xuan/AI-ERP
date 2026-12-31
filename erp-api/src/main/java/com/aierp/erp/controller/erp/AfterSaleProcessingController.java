package com.aierp.erp.controller.erp;

import com.aierp.common.AjaxResult;
import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import com.aierp.common.TableDataInfo;
import com.aierp.model.entity.ORefundAfterSale;
import com.aierp.model.request.AfterSalesExchangeConfirmRequest;
import com.aierp.model.request.AfterSalesReturnedAndStockInRequest;
import com.aierp.model.request.AfterSalesShipAgainConfirmRequest;
import com.aierp.security.common.BaseController;
import com.aierp.service.ORefundAfterSaleService;
import lombok.AllArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/afterSale")
public class AfterSaleProcessingController extends BaseController {
    private final ORefundAfterSaleService afterSaleService;

    @PreAuthorize("@ss.hasPermi('api:returned:list')")
    @GetMapping("/list")
    public TableDataInfo list(ORefundAfterSale query, PageQuery pageQuery) {
        PageResult<ORefundAfterSale> result = afterSaleService.queryPageList(query, pageQuery);
        return getDataTable(result);
    }

    @PreAuthorize("@ss.hasPermi('api:returned:processing')")
    @PostMapping("/returnedConfirmAndStockIn")
    public AjaxResult returnedConfirmAndStockIn(@RequestBody AfterSalesReturnedAndStockInRequest request) {
        if (request.getId() == null) return AjaxResult.error("售后ID不能为空");
        return result(afterSaleService.returnedConfirmAndStockIn(request, getUserId()));
    }

    @PreAuthorize("@ss.hasPermi('api:returned:processing')")
    @PostMapping("/shipAgainConfirm")
    public AjaxResult shipAgainConfirm(@RequestBody AfterSalesShipAgainConfirmRequest request) {
        if (request.getId() == null) return AjaxResult.error("售后ID不能为空");
        return result(afterSaleService.shipAgainConfirm(request, getUserId()));
    }

    @PreAuthorize("@ss.hasPermi('api:returned:processing')")
    @PostMapping("/exchangeConfirm")
    public AjaxResult exchangeConfirm(@RequestBody AfterSalesExchangeConfirmRequest request) {
        if (request.getId() == null) return AjaxResult.error("售后ID不能为空");
        return result(afterSaleService.exchangeConfirm(request, getUserId()));
    }

    private AjaxResult result(ResultVo<Long> result) {
        return result.getCode() == 0 ? AjaxResult.success() : AjaxResult.error(result.getMsg());
    }
}
