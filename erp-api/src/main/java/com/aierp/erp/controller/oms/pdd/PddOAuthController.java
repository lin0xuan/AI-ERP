package com.aierp.erp.controller.oms.pdd;

import com.aierp.common.AjaxResult;
import com.aierp.enums.EnumShopType;
import com.aierp.model.entity.OShop;
import com.aierp.model.entity.OShopPlatform;
import com.aierp.erp.controller.oms.pdd.PddTokenCreateBo;
import com.aierp.open.common.ApiResultVo;
import com.aierp.open.pdd.PddTokenApiHelper;

import com.aierp.open.pdd.model.Token;
import com.aierp.erp.service.PlatformOAuthSupport;
import com.aierp.service.OShopPlatformService;
import com.aierp.service.OShopService;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;

@Slf4j
@RequestMapping("/api/oms-api/pdd")
@RestController
public class PddOAuthController {
    @Autowired
    private OShopService shopService;
    @Autowired
    private OShopPlatformService platformService;
    @Autowired
    private PlatformOAuthSupport oauth;

    @Value("${aierp.auth-redirect-url:http://localhost:88/}")
    private String authRedirectUrl;


    @PreAuthorize("@ss.hasPermi('shop:shop:edit')")
    @GetMapping("/getOauthUrl")
    public AjaxResult oauth(@RequestParam Integer shopId) {
//        String returnUrl = serverConfig.getUrl() + "/pdd_api/getToken&state="+req.getParameter("shopId");
//        var shop = shopService.selectShopById(reqData.getShopId());
        OShopPlatform platform = platformService.selectById(EnumShopType.PDD.getIndex());
        String url = "https://mms.pinduoduo.com/open.html?response_type=code&client_id=" + platform.getAppKey() + "&redirect_uri=" + URLEncoder.encode(platform.getRedirectUri())+"&state="+oauth.issueState(shopId);
        return AjaxResult.success("SUCCESS",url);
    }

    @PreAuthorize("@ss.hasPermi('shop:shop:edit')")
    @PostMapping("/getToken")
    public AjaxResult getToken(@RequestBody PddTokenCreateBo bo) throws IOException, InterruptedException {
        log.info("/**********获取拼多多授权token*********/");
        var shop = shopService.selectShopById(bo.getShopId());
        OShopPlatform platform = platformService.selectById(EnumShopType.PDD.getIndex());
        String appKey = platform.getAppKey();
        String appSecret = platform.getAppSecret();
        ApiResultVo<Token> token = PddTokenApiHelper.getToken(appKey, appSecret, bo.getCode());
        if(token.getCode()==0){
            oauth.saveSession(shop.getId(), token.getData().getAccess_token());
            return AjaxResult.success("SUCCESS");
        }else
            return AjaxResult.error(token.getMsg());
    }

    /**
     * 授权返回
     * @param request
     * @return
     * @throws IOException
     */
    @GetMapping("/oauth_callback")
    public void oauthCallback(HttpServletRequest request, HttpServletResponse response) throws IOException {
        log.info("================Pdd授权返回==========");
        Long shopId = oauth.consumeState(request.getParameter("state"));
        String code = request.getParameter("code");
        if (shopId == null) {
            sendJsonResponse(response, 500, "授权状态无效或已过期，请从店铺页面重新发起授权");
            return;
        }

        OShop shop = shopService.getById(shopId);
        log.info("========获取店铺");
        if(shop==null) {
            log.error("============店铺不存在========");
            sendJsonResponse(response, 500, "店铺不存在");
            return;
        }
        else if(shop.getType()!=EnumShopType.PDD.getIndex()) {
            log.error("============非PDD店铺========");
            sendJsonResponse(response, 500, "非PDD店铺");
            return;
        }
        String appKey="";
        String appSecret="";
        if(StringUtils.hasText(shop.getAppKey())){
            appKey = shop.getAppKey();
            appSecret = shop.getAppSecret();

        }else {
            OShopPlatform oShopPlatform = platformService.selectById(EnumShopType.PDD.getIndex());
            appKey = oShopPlatform.getAppKey();
            appSecret = oShopPlatform.getAppSecret();

        }
        if (!StringUtils.hasText(appKey)) {
            log.error("============平台参数设置错误，没有找到AppKey========");
            sendJsonResponse(response, 500, "平台参数设置错误，没有找到AppKey");
            return;
        }
        if (!StringUtils.hasText(appSecret)) {
            log.error("============平台参数设置错误，没有找到AppSecret========");
            sendJsonResponse(response, 500, "平台参数设置错误，没有找到AppSecret");
            return;
        }
//        log.info("========获取平台参数：{}",appKey);
//        PopAccessTokenClient accessTokenClient = new PopAccessTokenClient(appKey, appSecret);

        // 生成AccessToken
        try {
            ApiResultVo<Token> token = PddTokenApiHelper.getToken(appKey, appSecret, code);
//            log.info("==========获取拼多多授权token:{}", JSONObject.toJSONString(token));
            if (token.getCode() != 0) {
                log.error("===========获取拼多多授权token错误：" + token.getMsg());
                sendJsonResponse(response, 500, token.getMsg());
                return;
            }

            //保存accessToken
            oauth.saveSession(shop.getId(), token.getData().getAccess_token());
            log.info("===========获取拼多多授权token成功=====SAVE====");
        } catch (Exception e) {
            e.printStackTrace();
            log.error("=======获取拼多多AccessToken异常：{}",e.getMessage());
            sendJsonResponse(response, 500, e.getMessage());
            return;
        }
        log.info("======拼多多AccessToken获取成功=========");
        response.sendRedirect(authRedirectUrl);  // 跳转到配置的前端页面
    }

    // 返回JSON响应
    private void sendJsonResponse(HttpServletResponse response, int code, String msg) throws IOException {
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        Map<String, Object> map = new HashMap<>();
        map.put("code", code);
        map.put("msg", URLDecoder.decode(msg, "UTF-8"));
        ObjectMapper mapper = new ObjectMapper();
        String json = mapper.writeValueAsString(map);
        response.getWriter().write(json);
    }
}
