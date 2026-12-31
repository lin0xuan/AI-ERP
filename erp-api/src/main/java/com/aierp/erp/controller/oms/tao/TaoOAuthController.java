package com.aierp.erp.controller.oms.tao;

import com.aierp.common.AjaxResult;
import com.aierp.common.utils.StringUtils;
import com.aierp.erp.service.PlatformOAuthSupport;
import com.aierp.model.bo.TaoTokenSaveBo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;

/**
 * 淘宝回调地址
 */
@RequestMapping("/api/oms-api/tao")
@AllArgsConstructor
@RestController
public class TaoOAuthController {

    private final PlatformOAuthSupport oauth;
    private static Logger log = LoggerFactory.getLogger(TaoOAuthController.class);
    /**
     * 淘宝授权url
     *
     * @param shopId
     * @return
     * @throws IOException
     * @throws InterruptedException
     */
    @PreAuthorize("@ss.hasPermi('shop:shop:edit')")
    @GetMapping("/oauth")
    public AjaxResult OAuth(@RequestParam Long shopId) throws IOException, InterruptedException {
        //查询店铺信息
        var shop = oauth.shop(shopId);
        var platform = oauth.platformOf(shop);


//        var entity = thirdSettingService.getEntity(shop.getType());
        String url = "http://container.open.taobao.com/container?appkey=" + platform.getAppKey() + "&state=" + oauth.issueState(shopId);
        //https://oauth.taobao.com/authorize?response_type=token&force_auth=true&from_site=fuwu&client_id=28181872
        return AjaxResult.success("SUCCESS",url);
    }

    /**
     * 淘宝授权回调
     * @param model
     * @param request
     * @return
     */
    @RequestMapping(value = {"/oauth_callback", "/code_callback"}, method = {org.springframework.web.bind.annotation.RequestMethod.GET, org.springframework.web.bind.annotation.RequestMethod.POST})
    public String callback(Model model, HttpServletRequest request) {
        log.info("淘系店铺授权回调开始");

        String sessionKey = request.getParameter("top_session");
        String state = request.getParameter("state");
        if(StringUtils.isEmpty(state) ){
            return "错误：授权状态无效或已过期，请从店铺页面重新发起授权";
        }
        if(StringUtils.isEmpty(sessionKey) ){
            return "错误：没有top_session参数，top_session参数就是access_token";
        }
        try {
            Long shopId = oauth.consumeState(state);
            if (shopId == null) {
                return "错误：授权状态无效或已过期，请从店铺页面重新发起授权";
            }
            var shop = oauth.shop(shopId);
            if(shop == null) {
                return "错误：没有找到店铺"+shopId;
            }
            oauth.saveSession(shopId, sessionKey);
            return "成功：请关闭此页面";
        } catch (Exception e) {
            return "异常："+e.getMessage();
        }
    }
    @PreAuthorize("@ss.hasPermi('shop:shop:edit')")
    @PostMapping("/saveSessionKey")
    public AjaxResult saveSessionKey(@RequestBody TaoTokenSaveBo bo){
        log.info("保存淘宝开放平台SessionKey");
        if (!org.springframework.util.StringUtils.hasText(bo.getCode())) return AjaxResult.error("code不能为空");
        if (bo.getShopId()==null) return AjaxResult.error("shopId不能为空");
        var shop = oauth.shop(bo.getShopId());
        if(shop == null) {
            return AjaxResult.error("没有找到店铺");
        }
        oauth.saveSession(bo.getShopId(), bo.getCode());
        return AjaxResult.success();
    }

}
