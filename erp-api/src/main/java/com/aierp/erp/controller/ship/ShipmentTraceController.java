package com.aierp.erp.controller.ship;

import com.aierp.common.TableDataInfo;
import com.aierp.model.entity.OShipmentTrace;
import com.aierp.security.common.BaseController;
import com.aierp.service.OShipmentTraceService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.AllArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * 物流轨迹
 */
@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/ship/logistics_tracking")
public class ShipmentTraceController extends BaseController {

    private final OShipmentTraceService shipmentTraceService;

    /**
     * 查询运单轨迹（来自平台同步的本地轨迹表）
     */
    @PreAuthorize("@ss.hasPermi('shipping:trace:query')")
    @GetMapping("/wuliuguiji")
    public TableDataInfo track(String waybillCode, String logisticsCompany) {
        if (!StringUtils.hasText(waybillCode)) {
            return getDataTable(List.of());
        }
        LambdaQueryWrapper<OShipmentTrace> wrapper = new LambdaQueryWrapper<OShipmentTrace>()
                .eq(OShipmentTrace::getLogisticsCode, waybillCode)
                .eq(StringUtils.hasText(logisticsCompany), OShipmentTrace::getLogisticsId, logisticsCompany)
                .orderByDesc(OShipmentTrace::getStatusTime);
        return getDataTable(shipmentTraceService.list(wrapper));
    }
}