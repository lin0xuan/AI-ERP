package com.aierp.erp.insight;

import com.aierp.common.AjaxResult;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 主动经营分析接口（前缀 /api/erp-api/insight）。
 * 权限：insight:brief:read / insight:brief:generate / insight:decision:read / insight:decision:manage；
 * 已拥有 data:center:read 的角色可读，data:center:manage 可读写。scoped 账号仍由 OperationsBoundary 拦截。
 */
@RestController
@RequestMapping("/api/erp-api/insight")
public class InsightController {
    private final InsightBriefService briefService;
    private final AttributionService attributionService;
    private final ReplenishmentForecastService forecastService;
    private final DecisionService decisionService;
    private final Clock clock;

    public InsightController(InsightBriefService briefService, AttributionService attributionService,
                             ReplenishmentForecastService forecastService, DecisionService decisionService, Clock clock) {
        this.briefService = briefService;
        this.attributionService = attributionService;
        this.forecastService = forecastService;
        this.decisionService = decisionService;
        this.clock = clock;
    }

    // ---------------- 经营简报 ----------------

    @PostMapping("/brief/generate")
    public AjaxResult generateBrief(@RequestParam(required = false) String date,
                                    @RequestParam(required = false) String shop,
                                    @RequestParam(required = false) String batch) {
        InsightAccess.require("brief:generate");
        try {
            return AjaxResult.success(briefService.generate(parseDate(date), shop, batch));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return AjaxResult.error(ex.getMessage());
        }
    }

    @GetMapping("/brief")
    public AjaxResult getBrief(@RequestParam(required = false) String date,
                               @RequestParam(required = false) String shop,
                               @RequestParam(required = false) String batch) {
        InsightAccess.require("brief:read");
        try {
            Map<String, Object> view = briefService.get(parseDate(date), shop, batch);
            if (view == null) return AjaxResult.error("尚未生成该日期的经营简报，请先触发简报生成");
            return AjaxResult.success(view);
        } catch (IllegalArgumentException ex) {
            return AjaxResult.error(ex.getMessage());
        }
    }

    @GetMapping("/brief/list")
    public AjaxResult listBriefs(@RequestParam(defaultValue = "20") int limit) {
        InsightAccess.require("brief:read");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("rows", briefService.list(limit));
        return AjaxResult.success(data);
    }

    // ---------------- 归因与补货预测（只读） ----------------

    @GetMapping("/attribution")
    public AjaxResult attribution(@RequestParam(required = false) String date,
                                  @RequestParam(required = false) String from,
                                  @RequestParam(required = false) String to,
                                  @RequestParam(required = false) String type,
                                  @RequestParam(required = false) String shop,
                                  @RequestParam(required = false) String batch) {
        InsightAccess.require("brief:read");
        try {
            LocalDate fromDate;
            LocalDate toDate;
            if (from != null && !from.isBlank()) {
                fromDate = parseDate(from);
                toDate = to == null || to.isBlank() ? fromDate : parseDate(to);
            } else {
                fromDate = parseDate(date);
                toDate = fromDate;
            }
            if (fromDate == null || toDate == null) return AjaxResult.error("请提供 date 或 from/to");
            return AjaxResult.success(attributionService.attribute(fromDate, toDate, type, shop, batch));
        } catch (IllegalArgumentException ex) {
            return AjaxResult.error(ex.getMessage());
        }
    }

    @GetMapping("/replenishment")
    public AjaxResult replenishment(@RequestParam(required = false) Integer windowDays,
                                    @RequestParam(required = false) String shop,
                                    @RequestParam(required = false) String batch,
                                    @RequestParam(required = false) String date) {
        InsightAccess.require("brief:read");
        try {
            return AjaxResult.success(forecastService.forecast(windowDays, shop, batch, parseDate(date)));
        } catch (IllegalArgumentException ex) {
            return AjaxResult.error(ex.getMessage());
        }
    }

    // ---------------- 决策追踪 ----------------

    @GetMapping("/decisions")
    public AjaxResult decisions(@RequestParam(required = false) String status,
                                @RequestParam(required = false) String sourceType,
                                @RequestParam(defaultValue = "1") int page,
                                @RequestParam(defaultValue = "20") int size) {
        InsightAccess.require("decision:read");
        return AjaxResult.success(decisionService.list(status, sourceType, page, size));
    }

    @GetMapping("/decisions/{id}")
    public AjaxResult decision(@PathVariable long id) {
        InsightAccess.require("decision:read");
        Map<String, Object> row = decisionService.get(id);
        if (row == null) return AjaxResult.error("决策建议不存在：" + id);
        return AjaxResult.success(row);
    }

    @PostMapping("/decisions/{id}/adopt")
    public AjaxResult adopt(@PathVariable long id, @RequestBody(required = false) Map<String, Object> body) {
        InsightAccess.require("decision:manage");
        try {
            return AjaxResult.success(decisionService.adopt(id, InsightAccess.currentUserId(), note(body), today()));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return AjaxResult.error(ex.getMessage());
        }
    }

    @PostMapping("/decisions/{id}/reject")
    public AjaxResult reject(@PathVariable long id, @RequestBody(required = false) Map<String, Object> body) {
        InsightAccess.require("decision:manage");
        try {
            return AjaxResult.success(decisionService.reject(id, InsightAccess.currentUserId(), note(body), today()));
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return AjaxResult.error(ex.getMessage());
        }
    }

    @PostMapping("/decisions/review")
    public AjaxResult review(@RequestParam(defaultValue = "false") boolean force) {
        InsightAccess.require("decision:manage");
        return AjaxResult.success(decisionService.reviewDue(today(), force));
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(com.aierp.erp.datacenter.DataCenterService.ZONE));
    }

    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("日期格式应为 YYYY-MM-DD");
        }
    }

    private static String note(Map<String, Object> body) {
        if (body == null || body.get("note") == null) return null;
        return String.valueOf(body.get("note"));
    }
}