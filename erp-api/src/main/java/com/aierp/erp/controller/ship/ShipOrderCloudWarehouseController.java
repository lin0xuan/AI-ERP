package com.aierp.erp.controller.ship;

import com.aierp.common.AjaxResult;
import com.aierp.security.common.BaseController;
import com.aierp.service.OOrderStockingService;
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
 * 云仓发货Controller - 推送订单到云仓（保存到备货表）
 */
@Slf4j
@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/ship/cloudWarehouse")
public class ShipOrderCloudWarehouseController extends BaseController {

    private final OOrderStockingService stockingService;

    /**
     * 推送订单到云仓（按订单维度）
     */
    @PreAuthorize("@ss.hasPermi('shipping:cloud:push')")
    @PostMapping("/pushToCloudWarehouse")
    public AjaxResult pushToCloudWarehouse(@RequestBody Map<String, List<Long>> request) {
        List<Long> ids = request.get("ids");
        var result = stockingService.pushOrderToCloudWarehouse(ids);
        if (result.getCode() == 0) {
            return AjaxResult.success(result.getMsg());
        }
        return AjaxResult.error(result.getMsg());
    }
}