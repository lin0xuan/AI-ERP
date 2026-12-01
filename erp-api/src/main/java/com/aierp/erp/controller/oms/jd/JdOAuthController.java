package com.aierp.erp.controller.oms.jd;

import com.aierp.common.AjaxResult;
import com.aierp.erp.service.PlatformOAuthSupport;
import com.aierp.model.bo.JdTokenCreateBo;
import com.aierp.model.entity.OShopPlatform;
import com.aierp.service.OShopPlatformService;
import com.alibaba.fastjson2.JSONObject;
import lombok.AllArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

@RequestMapping("/api/oms-api/jd")
@AllArgsConstructor
@RestController
public class JdOAuthController {
    private final OShopPlatformService platformService;
    private final PlatformOAuthSupport oauth;
    private static Logger log = LoggerFactory.getLogger(JdOAuthController.class);

    @PreAuthorize("@ss.hasPermi('shop:shop:edit')")
    @GetMapping("/oauth")
    public AjaxResult OAuth(@RequestParam Long shopId) throws IOException, InterruptedException {
        //查询店铺信息
        var shop = oauth.shop(shopId);
        var platform = oauth.platformOf(shop);

        String url = "https://open-oauth.jd.com/oauth2/to_login?app_key=" + platform.getAppKey()+
                "&response_type=code&redirect_uri=" + URLEncoder.encode(platform.getRedirectUri(), "UTF-8")+
                "&state="+oauth.issueState(shopId)+"&scope=snsapi_base";
       return AjaxResult.success("SUCCESS",url);
    }

    @PreAuthorize("@ss.hasPermi('shop:shop:edit')")
    @PostMapping("/tokenCreate")
    public AjaxResult callback(@RequestBody JdTokenCreateBo bo) throws IOException, InterruptedException {
        log.info("京东授权返回code");
        if (!StringUtils.hasText(bo.getCode())) return AjaxResult.error("code不能为空");
        Long shopId = oauth.consumeState(bo.getState());
        if (shopId == null) return AjaxResult.error("授权状态无效或已过期，请重新发起授权");
        OShopPlatform platform = platformService.getById(bo.getShopType());
        if (platform == null || !StringUtils.hasText(platform.getAppKey()) || !StringUtils.hasText(platform.getAppSecret())) {
            return AjaxResult.error("平台参数未配置");
        }

        String url = "https://open-oauth.jd.com/oauth2/access_token?app_key=" + URLEncoder.encode(platform.getAppKey(), "UTF-8")
                + "&app_secret=" + URLEncoder.encode(platform.getAppSecret(), "UTF-8")
                + "&grant_type=authorization_code&code=" + URLEncoder.encode(bo.getCode(), "UTF-8");

        HttpClient client = HttpClient.newBuilder().build();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url)).header("Content-Type", "application/json").GET()
                .build();
        HttpResponse<String> result = client.send(request, HttpResponse.BodyHandlers.ofString());
        String s = result.body();
        JSONObject resultJson = JSONObject.parse(result.body());
        if(resultJson.getInteger("code")==0){
            //保存accessToken
            String token = resultJson.getString("access_token");
            oauth.saveSession(shopId, token);
            return AjaxResult.success("SUCCESS");
        }else {
            return AjaxResult.error(resultJson.getString("msg"));
        }

    }
}
