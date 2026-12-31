package com.aierp.erp.controller.erp;

import com.aierp.common.AjaxResult;
import com.aierp.common.PageQuery;
import com.aierp.common.ResultVo;
import com.aierp.common.TableDataInfo;
import com.aierp.model.entity.ErpSupplier;
import com.aierp.model.entity.ErpSupplierCustomer;
import com.aierp.security.common.BaseController;
import com.aierp.security.common.SecurityUtils;
import com.aierp.service.ErpSupplierCustomerService;
import com.aierp.service.ErpSupplierService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.AllArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.time.LocalDateTime;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;

@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/supplier")
public class SupplierController extends BaseController {
    private final ErpSupplierService supplierService;
    private final ErpSupplierCustomerService customerService;

    /**
     * 所有供应商list
     * @param bo
     * @param pageQuery
     * @return
     */
    @PreAuthorize("@ss.hasPermi('supplier:info:list')")
    @GetMapping("/list_all")
    public TableDataInfo list_all(ErpSupplier bo, PageQuery pageQuery) {
        var pageList = supplierService.list(new LambdaQueryWrapper<ErpSupplier>()
                .eq(ErpSupplier::getIsDelete,0)
                .eq(bo.getIsShipper()!=null,ErpSupplier::getIsShipper,bo.getIsShipper())
        );
        return getDataTable(pageList);
    }
    @PreAuthorize("@ss.hasPermi('supplier:info:list')")
    @GetMapping("/list")
    public TableDataInfo list(ErpSupplier bo, PageQuery pageQuery)
    {
        var pageList = supplierService.queryPageList(bo,pageQuery);
        return getDataTable(pageList);
    }

    /**
     * 供应商客户列表
     */
    @PreAuthorize("@ss.hasPermi('supplier:info:list')")
    @GetMapping("/customer/list")
    public TableDataInfo customerList(ErpSupplierCustomer bo, PageQuery pageQuery)
    {
        return getDataTable(customerService.queryPageList(bo, pageQuery));
    }

    /**
     * 启用/禁用供应商客户
     */
    @PreAuthorize("@ss.hasPermi('supplier:info:edit')")
    @PutMapping("/customer/status")
    public AjaxResult customerStatus(@RequestBody Map<String, Object> body)
    {
        Object id = body.get("id");
        Object status = body.get("status");
        if (id == null || status == null) return AjaxResult.error("缺少参数：id 或 status");
        ResultVo<?> result = customerService.updateStatus(Long.valueOf(id.toString()), Integer.valueOf(status.toString()));
        return result.getCode() == 0 ? AjaxResult.success() : AjaxResult.error(result.getMsg());
    }

    /**
     * 设置供应商登录账号
     */
    @PreAuthorize("@ss.hasPermi('supplier:info:edit')")
    @PostMapping("/setLoginName")
    public AjaxResult setLoginName(@RequestBody Map<String, Object> body)
    {
        Object idObj = body.get("id");
        Object loginNameObj = body.get("loginName");
        Object passwordObj = body.get("loginPwd") != null ? body.get("loginPwd") : body.get("password");
        if (idObj == null || loginNameObj == null || !StringUtils.hasText(loginNameObj.toString())
                || passwordObj == null || !StringUtils.hasText(passwordObj.toString())) {
            return AjaxResult.error("请填写供应商、登录名和密码");
        }
        Long id = Long.valueOf(idObj.toString());
        String loginName = loginNameObj.toString().trim();
        ErpSupplier supplier = supplierService.getById(id);
        if (supplier == null) {
            return AjaxResult.error("供应商不存在");
        }
        ErpSupplier existing = supplierService.getByLoginName(loginName);
        if (existing != null && !existing.getId().equals(id)) {
            return AjaxResult.error("登录名已被占用");
        }
        supplier.setLoginName(loginName);
        supplier.setLoginPwd(SecurityUtils.encryptPassword(passwordObj.toString()));
        supplier.setLoginSlat("");
        return toAjax(supplierService.updateById(supplier));
    }

    /**
     * 获取【请填写功能名称】详细信息
     */
    @PreAuthorize("@ss.hasPermi('supplier:info:query')")
    @GetMapping(value = "/{id}")
    public AjaxResult getInfo(@PathVariable("id") Long id)
    {
        return success(supplierService.getById(id));
    }

    /**
     * 新增【请填写功能名称】
     */
    @PreAuthorize("@ss.hasPermi('supplier:info:add')")
    @PostMapping
    public AjaxResult add(@RequestBody ErpSupplier scmSupplier)
    {
//        scmSupplier.setCreatetime(LocalDateTime.now());
//        scmSupplier.setIsdelete(0);
        return toAjax(supplierService.save(scmSupplier));
    }

    /**
     * 修改【请填写功能名称】
     */
    @PreAuthorize("@ss.hasPermi('supplier:info:edit')")
    @PutMapping
    public AjaxResult edit(@RequestBody ErpSupplier scmSupplier)
    {
        return toAjax(supplierService.updateById(scmSupplier));
    }

    /**
     * 删除【请填写功能名称】
     */
    @PreAuthorize("@ss.hasPermi('supplier:info:remove')")
    @DeleteMapping("/{ids}")
    public AjaxResult remove(@PathVariable Long[] ids)
    {
        return toAjax(supplierService.removeByIds(Arrays.stream(ids).toList()));
    }
}
