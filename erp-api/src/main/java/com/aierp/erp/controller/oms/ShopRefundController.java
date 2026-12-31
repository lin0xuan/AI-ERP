package com.aierp.erp.controller.oms;

import com.aierp.common.AjaxResult;
import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import com.aierp.common.TableDataInfo;
import com.aierp.erp.service.ShopPullApiService;
import com.aierp.model.entity.ShopRefund;
import com.aierp.model.request.RefundPullRequest;
import com.aierp.model.request.SaleOrderAfterAddRequest;
import com.aierp.security.common.BaseController;
import com.aierp.service.ShopRefundService;
import com.aierp.erp.serviceImpl.ShopSyncService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;

@Slf4j
@AllArgsConstructor
@RestController
@RequestMapping("/api/oms-api/shop/refund")
public class ShopRefundController extends BaseController {

    private final ShopRefundService shopRefundService;
    private final ShopSyncService shopSyncService;
    private final ShopPullApiService shopPullApiService;

    @PreAuthorize("@ss.hasPermi('shop:refund:list')")
    @GetMapping("/list")
    public TableDataInfo list(ShopRefund bo, PageQuery pageQuery) {
        PageResult<ShopRefund> pageList = shopRefundService.queryPageList(bo, pageQuery);
        return getDataTable(pageList);
    }

    /**
     * 拉取店铺售后列表（根据 shopType 路由到对应平台 SDK）。
     * 前端：{@code /api/oms-api/shop/refund/pull_list}，参数 {shopId}
     */
    @PreAuthorize("@ss.hasPermi('shop:refund:add')")
    @PostMapping("/addRefund")
    public AjaxResult addRefund(@RequestBody SaleOrderAfterAddRequest request) {
        if (request.getOrderItemId() == null) return AjaxResult.error("请选择订单明细");
        if (request.getType() == null) return AjaxResult.error("请选择售后类型");
        ResultVo<Long> result = shopRefundService.addRefund(request);
        if (result.getCode() == 0) return AjaxResult.success(result.getData());
        return AjaxResult.error(result.getMsg());
    }

    @PreAuthorize("@ss.hasPermi('shop:refund:pull')")
    @PostMapping("/pull_list")
    public AjaxResult pullList(@RequestBody RefundPullRequest req) {
        ResultVo<String> result = shopPullApiService.pullRefund(req.getShopId());
        if (result.getCode() == 0) {
            return AjaxResult.success(result.getMsg());
        }
        return AjaxResult.error(result.getCode(), result.getMsg());
    }

    /**
     * 拉取单个售后详情并同步。
     * 前端：{@code /api/oms-api/shop/refund/pull_detail}，参数 {shopId, refundId}
     */
    @PreAuthorize("@ss.hasPermi('shop:refund:pull')")
    @PostMapping("/pull_detail")
    public AjaxResult pullDetail(@RequestBody RefundPullRequest req) {
        ResultVo<String> result = shopPullApiService.pullRefundDetail(req.getShopId(),
                StringUtils.hasText(req.getAfterId()) ? req.getAfterId() : req.getRefundId());
        if (result.getCode() == 0) {
            return AjaxResult.success(result.getMsg());
        }
        return AjaxResult.error(result.getCode(), result.getMsg());
    }

    /**
     * 推送到 OMS（同步 oms_shop_refund → o_refund）。
     * 前端：{@code /api/oms-api/shop/refund/push_oms}，参数 {ids:[shopRefundId...]}
     */
    @PreAuthorize("@ss.hasPermi('shop:refund:push')")
    @PostMapping("/push_oms")
    public AjaxResult pushOms(@RequestBody Map<String, Object> body) {
        Object idsObj = body.get("ids");
        if (idsObj == null) {
            return AjaxResult.error("参数错误，缺少ids");
        }
        if (!(idsObj instanceof List<?> rawIds) || rawIds.isEmpty()) {
            return AjaxResult.error("参数错误，ids 必须是非空列表");
        }
        @SuppressWarnings("unchecked")
        List<Object> ids = (List<Object>) idsObj;
        int success = 0, fail = 0;
        for (Object id : ids) {
            try {
                Long shopRefundId = Long.parseLong(String.valueOf(id));
                ResultVo<Long> r = shopSyncService.syncRefund(shopRefundId);
                if (r.getCode() == 0) success++;
                else fail++;
            } catch (Exception e) {
                log.error("推送售后到OMS异常：{}", id, e);
                fail++;
            }
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("success", success);
        summary.put("fail", fail);
        if (fail > 0 && success == 0) {
            return AjaxResult.error("推送售后到OMS全部失败，成功：" + success + "条，失败：" + fail + "条", summary);
        }
        return AjaxResult.success("同步完成，成功：" + success + "条，失败：" + fail + "条", summary);
    }
}
