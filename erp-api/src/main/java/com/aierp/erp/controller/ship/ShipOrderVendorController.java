package com.aierp.erp.controller.ship;

import com.aierp.common.AjaxResult;
import com.aierp.common.ResultVo;
import com.aierp.model.bo.SupplierShipConfirmRequest;
import com.aierp.security.common.BaseController;
import com.aierp.service.OOrderStockingService;
import com.aierp.service.impl.stocking.ManualSupplierShipWork;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * 供应商发货Controller - 分配订单到供应商发货
 */
@Slf4j
@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/ship/vendor")
public class ShipOrderVendorController extends BaseController {

    private final OOrderStockingService stockingService;
    private final ManualSupplierShipWork manualSupplierShipWork;

    /**
     * 推送订单到供应商发货（按订单维度）
     */
    @PreAuthorize("@ss.hasPermi('shipping:supplier:push')")
    @PostMapping("/pushOrderToSupplier")
    public AjaxResult pushOrderToSupplier(@RequestBody Map<String, Object> request) {
        @SuppressWarnings("unchecked")
        List<Long> ids = (List<Long>) request.get("ids");
        Object supplierIdObj = request.get("supplierId");
        Long supplierId = null;
        if (supplierIdObj instanceof Number) {
            supplierId = ((Number) supplierIdObj).longValue();
        } else if (supplierIdObj instanceof String) {
            supplierId = Long.parseLong((String) supplierIdObj);
        }

        if (ids == null || ids.isEmpty()) {
            return AjaxResult.error("请选择要推送的订单");
        }
        if (supplierId == null || supplierId <= 0) {
            return AjaxResult.error("缺少参数：供应商ID");
        }

        var result = stockingService.batchDistributeOrderToSupplierShip(ids, supplierId);
        if (result.getCode() == 0) {
            return AjaxResult.success(result.getMsg());
        }
        return AjaxResult.error(result.getMsg());
    }

    /**
     * 供应商确认发货（填写快递公司与运单号）
     */
    @PreAuthorize("@ss.hasPermi('shipping:supplier:confirm')")
    @PostMapping("/supplier_ship_confirm")
    public AjaxResult supplierShipConfirm(@RequestBody Map<String, Object> request) {
        Object idObj = request.get("id");
        if (idObj == null) {
            return AjaxResult.error("缺少参数：id");
        }
        SupplierShipConfirmRequest bo = new SupplierShipConfirmRequest();
        if (idObj instanceof Number) {
            bo.setOrderId(((Number) idObj).longValue());
        } else {
            bo.setOrderId(Long.parseLong(idObj.toString()));
        }
        bo.setLogisticsCompany((String) request.get("logisticsCompany"));
        bo.setLogisticsCode((String) request.get("waybillCode"));
        ResultVo<Integer> result = manualSupplierShipWork.supplierShipOrderManualLogistics(bo, getUsername());
        if (result.getCode() == 0) {
            return AjaxResult.success();
        }
        return AjaxResult.error(result.getMsg());
    }
}