package com.aierp.erp.controller.erp;

import com.aierp.common.AjaxResult;
import com.aierp.common.PageQuery;
import com.aierp.common.ResultVo;
import com.aierp.common.TableDataInfo;
import com.aierp.model.bo.RefundProcessingBo;
import com.aierp.model.bo.RefundSearchBo;
import com.aierp.security.common.BaseController;
import com.aierp.service.ORefundService;
import lombok.AllArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * 退换货Controller
 * 
 * @author qihang
 * @date 2024-01-13
 */
@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/refund")
public class RefundController extends BaseController
{

    private final ORefundService refundService;


    /**
     * 查询退换货列表
     */
    @PreAuthorize("@ss.hasPermi('api:returned:list')")
    @GetMapping("/list")
    public TableDataInfo list(RefundSearchBo bo, PageQuery pageQuery)
    {
        var pageList = refundService.queryPageList(bo,pageQuery);
        return getDataTable(pageList);
    }


    /**
     * 获取退换货详细信息
     */
    @PreAuthorize("@ss.hasPermi('api:returned:query')")
    @GetMapping(value = "/{id}")
    public AjaxResult getInfo(@PathVariable("id") Long id)
    {
        return success(refundService.selectById(id));
    }


    /**
     * 推送退款到ERP
     * @param ids
     * @return
     */
    @PreAuthorize("@ss.hasPermi('api:returned:pushErp')")
    @PostMapping("/pushErp/{ids}")
    public AjaxResult pushErp(@PathVariable Long[] ids) {
        // 原 erpPushHelper.pushRefundSingle 在开源代码库中不存在（原实现已整段注释），绝不返回假 success()
        return AjaxResult.error("退款推送 ERP 功能已停用（未接入 ERP 退款回写通道）");
    }


    @PreAuthorize("@ss.hasPermi('api:returned:processing')")
    @PostMapping("/processing")
    public AjaxResult refundProcessing(@RequestBody RefundProcessingBo bo ) {
        if (bo.getRefundId() == null) return AjaxResult.error(500, "缺少参数refundId");
        ResultVo<Long> resultVo = refundService.refundProcessing(bo,getUsername());
        if(resultVo.getCode() == 0) return success();
        else return AjaxResult.error(resultVo.getMsg());
    }
}
