package com.aierp.erp.datacenter;

import com.aierp.common.AjaxResult;
import com.aierp.security.common.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/erp-api/data-center")
public class DataCenterController {
    private final DataCenterService service;
    private final DataCenterAnalyticsService analytics;
    @GetMapping("/catalog") public AjaxResult catalog() {
        DataCenterAccess.require("read");
        return AjaxResult.success(java.util.Map.of("sources",DataSources.ALL,"metrics",DataCenterService.definitions(),
                "derivedMetrics",DataCenterService.derivedDefinitions(),"dimensions",DataCenterService.dimensions(),
                "metricVersion",DataCenterService.VERSION,"syncMode","按支付日分区的增量快照，可随时全量对账","currency","CNY"));
    }
    @GetMapping("/jobs") public AjaxResult jobs() {DataCenterAccess.require("read");return AjaxResult.success(service.jobs());}
    @PostMapping("/sync") public AjaxResult sync(@RequestParam(required=false) String mode) {
        DataCenterAccess.require("manage");
        boolean full="full".equalsIgnoreCase(mode);
        return AjaxResult.success(service.synchronize(SecurityUtils.getUserId(),full));
    }
    @GetMapping("/mappings") public AjaxResult mappings() {DataCenterAccess.require("read");return AjaxResult.success(service.mappings());}
    @PutMapping("/mappings") public AjaxResult mapping(@RequestBody DataCenterService.Mapping body) {
        DataCenterAccess.require("manage");service.saveMapping(body,SecurityUtils.getUserId());return AjaxResult.success();
    }
    @GetMapping("/metrics") public AjaxResult metrics(@RequestParam LocalDate from,@RequestParam LocalDate to,
            @RequestParam(required=false) String shop,@RequestParam(required=false) String batch) {
        DataCenterAccess.require("read");return AjaxResult.success(service.metrics(from,to,shop,batch));
    }
    @GetMapping("/rows") public AjaxResult rows(@RequestParam String kind,@RequestParam(required=false) String batch,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size,
            @RequestParam(defaultValue="false") boolean issues) {
        DataCenterAccess.require("read");return AjaxResult.success(service.rows(kind,batch,page,size,issues));
    }
    @GetMapping("/lineage") public AjaxResult lineage(@RequestParam String kind,@RequestParam long id,@RequestParam(required=false) String batch) {
        DataCenterAccess.require("read");return AjaxResult.success(service.lineage(kind,id,batch));
    }
    @GetMapping("/trend") public AjaxResult trend(@RequestParam LocalDate from,@RequestParam LocalDate to,
            @RequestParam(required=false) String granularity,@RequestParam(required=false) String shop,
            @RequestParam(required=false) String batch) {
        DataCenterAccess.require("read");return AjaxResult.success(analytics.trend(from,to,granularity,shop,batch));
    }
    @GetMapping("/breakdown") public AjaxResult breakdown(@RequestParam LocalDate from,@RequestParam LocalDate to,
            @RequestParam(required=false) String dimension,@RequestParam(required=false) String sortBy,
            @RequestParam(defaultValue="10") int limit,@RequestParam(required=false) String shop,
            @RequestParam(required=false) String batch) {
        DataCenterAccess.require("read");return AjaxResult.success(analytics.breakdown(from,to,dimension,sortBy,limit,shop,batch));
    }
    @GetMapping("/insights") public AjaxResult insights(@RequestParam LocalDate from,@RequestParam LocalDate to,
            @RequestParam(required=false) String shop,@RequestParam(required=false) String batch) {
        DataCenterAccess.require("read");return AjaxResult.success(analytics.insights(from,to,shop,batch));
    }
    @ExceptionHandler(IllegalArgumentException.class) public AjaxResult invalid(IllegalArgumentException ex) {
        return AjaxResult.paramError(com.aierp.erp.config.GlobalExceptionHandler.safeClientMessage(ex.getMessage(), "请求参数不合法"));
    }
}
