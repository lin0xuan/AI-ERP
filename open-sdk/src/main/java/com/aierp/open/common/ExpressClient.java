package com.aierp.open.common;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;

import java.net.http.HttpResponse;
import java.util.Map;

/** @deprecated 平台 HTTP 与签名逻辑统一由 {@link com.aierp.open.dou.utils.ExpressClient} 提供。 */
@Deprecated
public final class ExpressClient {
    private ExpressClient() {}

    public static HttpResponse<String> doPost(String sendUrl, String params) {
        return com.aierp.open.dou.utils.ExpressClient.doPost(sendUrl, params);
    }

    public static String sendGet(String url, String param) {
        return com.aierp.open.dou.utils.ExpressClient.sendGet(url, param);
    }

    public static String buildSign(Map<String, String> params, String charset) {
        return com.aierp.open.dou.utils.ExpressClient.buildSign(params, charset);
    }

    public static String buildSignObj(Map<String, Object> params, String charset) {
        return com.aierp.open.dou.utils.ExpressClient.buildSignObj(params, charset);
    }

    public static String buildSign2(Map<String, Object> params, String clientSecret) {
        return com.aierp.open.dou.utils.ExpressClient.buildSign2(params, clientSecret);
    }

    public static StringBuffer getJSONArray(JSONArray json, Map<String, Object> map) {
        return com.aierp.open.dou.utils.ExpressClient.getJSONArray(json, map);
    }

    public static StringBuffer getJSONObject(JSONObject json, Map<String, Object> map) {
        return com.aierp.open.dou.utils.ExpressClient.getJSONObject(json, map);
    }
}
