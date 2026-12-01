package com.aierp.erp.controller.oms.dou;

import com.aierp.common.AjaxResult;
import com.aierp.common.ResultVoEnum;
import com.aierp.enums.EnumShopType;
import com.aierp.enums.HttpStatus;
import com.aierp.model.entity.OShopPlatform;
import com.aierp.model.request.GoodsPullRequest;
import com.aierp.open.common.ApiResultVo;
import com.aierp.open.dou.DouTokenApiHelper;
import com.aierp.open.dou.model.Token;
import com.aierp.erp.service.PlatformOAuthSupport;
import com.aierp.service.OShopPlatformService;
import com.aierp.service.OShopService;
import lombok.AllArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

@AllArgsConstructor
@RestController
@RequestMapping("/api/oms-api/dou/oauth")
public class DouOAuthController {
    private final OShopService shopService;
    private final OShopPlatformService platformService;
    private final PlatformOAuthSupport oauth;

    @PreAuthorize("@ss.hasPermi('shop:shop:edit')")
    @PostMapping("/update_token")
    @ResponseBody
    public AjaxResult getToken(@RequestBody GoodsPullRequest req)   {
        if(req.getShopId()==null) return AjaxResult.error("缺少参数：shopId");

        var shop = shopService.getById(req.getShopId());
        if (shop == null) {
            return AjaxResult.error("没有找到店铺");
        }
        if (shop.getType() != EnumShopType.DOU.getIndex()) {
            return AjaxResult.error(HttpStatus.PARAMS_ERROR, "店铺不是抖店店铺");
        }
        if (StringUtils.isEmpty(shop.getSellerId())) {
            return AjaxResult.error("请设置抖店平台店铺ID（shopId）");
        }
        String appKey = shop.getAppKey();
        String appSecret = shop.getAppSecret();
        if(StringUtils.isEmpty(appKey) || StringUtils.isEmpty(appSecret)) {
            OShopPlatform platform = platformService.getById(EnumShopType.DOU.getIndex());
            appKey = platform.getAppKey();
            appSecret = platform.getAppSecret();
        }


        if (!StringUtils.hasText(appKey)) {
            return AjaxResult.error(HttpStatus.PARAMS_ERROR, "店铺配置错误，没有找到AppKey");
        }
        if (!StringUtils.hasText(appSecret)) {
            return AjaxResult.error(HttpStatus.PARAMS_ERROR, "店铺配置错误，没有找到AppSecret");
        }
        ApiResultVo<Token> token = DouTokenApiHelper.getToken(appKey, appSecret, shop.getId());
        if(token.getCode()!=0) {
            return AjaxResult.error(ResultVoEnum.API_FAIL.getIndex(), token.getMsg());
        }else{
            oauth.saveSession(req.getShopId(), token.getData().getAccessToken());
        }
        return AjaxResult.success();
    }
}
