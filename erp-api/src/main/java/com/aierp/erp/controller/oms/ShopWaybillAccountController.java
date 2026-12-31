package com.aierp.erp.controller.oms;

import com.aierp.common.*;
import com.aierp.enums.EnumShopType;
import com.aierp.enums.EnumUserType;
import com.aierp.model.bo.WaybillAccountUpdateBo;
import com.aierp.model.entity.*;
import com.aierp.security.common.BaseController;
import com.aierp.service.*;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;

@Slf4j
@AllArgsConstructor
@RestController
@RequestMapping("/api/oms-api/ewaybill")
public class ShopWaybillAccountController extends BaseController {

    private final ShopWaybillAccountService shopWaybillAccountService;
    private final WeiLogisticsTemplateService weiTemplateService;
    private final PlatformLogisticsWaybillTemplateService platformLogisticsWaybillTemplateService;
    private final PddLogisticsTemplateService pddTemplateService;
    private final DouLogisticsTemplateService douTemplateService;
    private final ShopWaybillAccountShareService shopWaybillAccountShareService;
    private final ErpWarehouseService erpWarehouseService;
    private final ErpLogisticsCompanyService logisticsCompanyService;
    private final OShopService shopService;
    /**
     * 获取电子面单账户list
     * @param
     * @return
     * @throws Exception
     */
    @PreAuthorize("@ss.hasPermi('waybill:account:list')")
    @GetMapping(value = "/get_waybill_account_list")
    public TableDataInfo getWaybillAccountList(ShopWaybillAccount bo, PageQuery pageQuery) throws Exception {
        PageResult<ShopWaybillAccount> pageResult = shopWaybillAccountService.queryPageList(bo, pageQuery);
        return getDataTable(pageResult);
    }

    /**
     * 获取已共享给发货人的电子面单账户
     */
    @PreAuthorize("@ss.hasPermi('waybill:account:list')")
    @GetMapping("/get_share_waybill_list")
    public TableDataInfo getShareWaybillList(ShopWaybillAccountShare bo, PageQuery pageQuery) {
        // 前端按账户id查询共享记录
        if (bo.getOriginAccountId() == null) {
            bo.setOriginAccountId(bo.getId());
        }
        return getDataTable(shopWaybillAccountShareService.queryShareVendorPageList(bo, pageQuery));
    }

    /**
     * 将电子面单共享给发货人
     */
    @PreAuthorize("@ss.hasPermi('waybill:account:share')")
    @PostMapping("/shareShipper")
    public AjaxResult shareShipper(@RequestBody java.util.Map<String, Object> params) {
        Long accountId = parseLong(params.get("id"));
        Integer shipperType = params.get("shipperType") == null ? null : Integer.valueOf(params.get("shipperType").toString());
        Long shipperId = parseLong(params.get("shipperId"));
        String shipperName = params.get("shipperName") == null ? null : params.get("shipperName").toString();
        ResultVo result = shopWaybillAccountShareService.shareShipper(accountId, shipperType, shipperId, shipperName);
        return result.getCode() == 0 ? success() : error(result.getMsg());
    }

    private Long parseLong(Object value) {
        if (value == null || value.toString().isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(value.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }


    /**
     * 修改电子面单账户
     * @param params
     * @return
     * @throws Exception
     */
    @PreAuthorize("@ss.hasPermi('waybill:account:edit')")
    @RequestMapping(value = "/updateAccount", method = RequestMethod.POST)
    public AjaxResult updateAccount(@RequestBody WaybillAccountUpdateBo params) throws Exception {
        if (params.getId() == null || params.getId() <= 0) return AjaxResult.error("缺少参数:Id");
        if (!StringUtils.hasText(params.getDeliverName())) return AjaxResult.error("缺少参数:deliverName");
        if (!StringUtils.hasText(params.getDeliverMobile())&&!StringUtils.hasText(params.getDeliverPhone())) return AjaxResult.error("缺少参数:发货电话");

        if (!StringUtils.hasText(params.getBranchName())) return AjaxResult.error("缺少参数:branchName");
        if (!StringUtils.hasText(params.getBranchCode())) return AjaxResult.error("缺少参数:branchCode");
        if (params.getTemplateId()==null || params.getTemplateId()<=0) return AjaxResult.error("缺少参数:templateId");
        if (!StringUtils.hasText(params.getTemplateUrl())) return AjaxResult.error("缺少参数:templateUrl");

        ShopWaybillAccount branch = shopWaybillAccountService.getById(params.getId());
        if(branch==null){
            return AjaxResult.error("找不到电子面单账户信息");
        }
        ShopWaybillAccount account = new ShopWaybillAccount();
        account.setId(params.getId());
        account.setBranchName(params.getBranchName());
        account.setDeliverName(params.getDeliverName());
        account.setDeliverMobile(params.getDeliverMobile());
        account.setDeliverPhone(params.getDeliverPhone());
        account.setTemplateUrl(params.getTemplateUrl());
        account.setTemplateId(params.getTemplateId());
        shopWaybillAccountService.updateById(account);
        return AjaxResult.success();
    }

    /**
     * 获取快递模版
     * @param
     * @return
     * @throws Exception
     */
    @PreAuthorize("@ss.hasPermi('waybill:account:list')")
    @RequestMapping(value = "/get_waybill_template_list", method = RequestMethod.GET)
    public AjaxResult getWaybillAccountList(Integer shopType,String cpCode) throws Exception {
        log.info("======获取打印模板====={}:{}",shopType,cpCode);
        if(shopType==EnumShopType.PDD.getIndex()){
            List<PddLogisticsTemplate> pddLogisticsTemplates = pddTemplateService.queryListByWpCode(cpCode);
            return AjaxResult.success(pddLogisticsTemplates);
        }else if(shopType==EnumShopType.JD.getIndex()){
            List<PlatformLogisticsWaybillTemplate> list = platformLogisticsWaybillTemplateService.getLogisticsWaybillTemplate(shopType, cpCode);
            return AjaxResult.success(list);
        } else if (shopType==EnumShopType.DOU.getIndex()) {
            List<DouLogisticsTemplate> pddLogisticsTemplates = douTemplateService.getLogisticsTemplateByCode(cpCode);
            return AjaxResult.success(pddLogisticsTemplates);
        } else if (shopType==EnumShopType.XHS.getIndex()) {
            List<PlatformLogisticsWaybillTemplate> list = platformLogisticsWaybillTemplateService.getLogisticsWaybillTemplate(shopType, cpCode);
            return AjaxResult.success(list);
        }else if (shopType==EnumShopType.WEI.getIndex()) {
            List<WeiLogisticsTemplate> list = weiTemplateService.getByLogisticsCode(cpCode);
            if(!list.isEmpty()){
                for(WeiLogisticsTemplate weiLogisticsTemplate : list){
                    weiLogisticsTemplate.setTemplateId(weiLogisticsTemplate.getId());
                }
            }
            return AjaxResult.success(list);
        }
        return AjaxResult.error("还未支持");
    }



}
