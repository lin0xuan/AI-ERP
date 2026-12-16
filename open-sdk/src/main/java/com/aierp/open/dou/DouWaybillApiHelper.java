package com.aierp.open.dou;

import com.aierp.open.common.ApiResultVo;
import com.aierp.open.common.ApiResultVoEnum;
import com.aierp.open.dou.model.WaybillCode;
import com.aierp.open.dou.model.WaybillPrintData;
import com.aierp.open.dou.request.WaybillApplyRequest;
import com.aierp.open.dou.request.WaybillCancelRequest;
import com.aierp.open.dou.request.WaybillCodeRequest;
import com.aierp.open.dou.utils.ExpressClient;
import com.aierp.open.dou.utils.HttpUtil;
import com.aierp.open.dou.utils.MD5Utils;
import com.alibaba.fastjson2.JSONObject;

import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

public class DouWaybillApiHelper {


    /**
     * 取号
     * @param appKey
     * @param appSercet
     * @param accessToken
     * @param request
     * @return
     */
    public static ApiResultVo<WaybillCode> getWaybillCode(String appKey, String appSercet, String accessToken, WaybillCodeRequest request)  {
        String method = "logistics.newCreateOrder";

        String paramJson = JSONObject.toJSONString(request);

        long timestamp = System.currentTimeMillis()/1000;
//        String timestamp = "2024-06-18 11:20:13";
        String signStr = "app_key"+appKey+"method"+method+"param_json"+paramJson+"timestamp"+timestamp+"v"+"2";
        signStr = appSercet+signStr+appSercet;
        String sign = MD5Utils.MD5Encode(signStr);

        String sendUrl = "https://openapi-fxg.jinritemai.com/logistics/newCreateOrder";

        Map<String, String> params = new HashMap<>();
        params.put("method", method);
        params.put("app_key", appKey);
        params.put("access_token", accessToken);
        params.put("timestamp", timestamp+"");
        params.put("param_json", paramJson);
        params.put("v", "2");
        params.put("sign", sign);

        try {
            String surl = sendUrl+ "?"+ HttpUtil.map2Url(params);
            HttpResponse<String> response = ExpressClient.doPost(surl, paramJson);
            if (response.statusCode() == 200) {
                String resultStr = response.body();

                JSONObject resultObj = JSONObject.parseObject(resultStr);
                if (resultObj.getInteger("code") == 10000) {
                    if(resultObj.getJSONObject("data").getJSONArray("err_infos") != null &&resultObj.getJSONObject("data").getJSONArray("err_infos").size()>0){
                        return ApiResultVo.error(ApiResultVoEnum.ApiException.getIndex(), resultObj.getJSONObject("data").getJSONArray("err_infos").getJSONObject(0).getString("err_msg"));
                    }
                    var list = resultObj.getJSONObject("data").getList("ebill_infos", WaybillCode.class);

                    return ApiResultVo.success(list.size(),list);
                }else{
                    return ApiResultVo.error(ApiResultVoEnum.Fail.getIndex(), "请求API错误："+resultObj.getString("sub_msg"));
                }
            }else{
                return  ApiResultVo.error(ApiResultVoEnum.NETWORK_ERROR.getIndex(), "网络请求错误");
            }
        } catch (Exception e) {
            return ApiResultVo.error(ApiResultVoEnum.Fail.getIndex(), "系统异常：" + e.getMessage());
        }
    }

    public static ApiResultVo<WaybillPrintData> pullWaybillPrintData(String appKey, String appSercet, String accessToken, WaybillApplyRequest request)  {
        String method = "logistics.waybillApply";

        String paramJson = JSONObject.toJSONString(request);

        long timestamp = System.currentTimeMillis()/1000;
//        String timestamp = "2024-06-18 11:20:13";
        String signStr = "app_key"+appKey+"method"+method+"param_json"+paramJson+"timestamp"+timestamp+"v"+"2";
        signStr = appSercet+signStr+appSercet;
        String sign = MD5Utils.MD5Encode(signStr);

        String sendUrl = "https://openapi-fxg.jinritemai.com/logistics/waybillApply";

        Map<String, String> params = new HashMap<>();
        params.put("method", method);
        params.put("app_key", appKey);
        params.put("access_token", accessToken);
        params.put("timestamp", timestamp+"");
        params.put("param_json", paramJson);
        params.put("v", "2");
        params.put("sign", sign);

        try {
            String surl = sendUrl+ "?"+ HttpUtil.map2Url(params);
            HttpResponse<String> response = ExpressClient.doPost(surl, paramJson);
            if (response.statusCode() == 200) {
                String resultStr = response.body();

                JSONObject resultObj = JSONObject.parseObject(resultStr);
                if (resultObj.getInteger("code") == 10000) {
                    if(resultObj.getJSONObject("data").getJSONArray("err_infos") != null &&resultObj.getJSONObject("data").getJSONArray("err_infos").size()>0){
                        return ApiResultVo.error(ApiResultVoEnum.ApiException.getIndex(), resultObj.getJSONObject("data").getJSONArray("err_infos").getJSONObject(0).getString("err_msg"));
                    }
                    var list = resultObj.getJSONObject("data").getList("waybill_infos", WaybillPrintData.class);

                    return ApiResultVo.success(list.size(),list);
                }else{
                    return ApiResultVo.error(ApiResultVoEnum.Fail.getIndex(), "请求API错误："+resultObj.getString("sub_msg"));
                }
            }else{
                return  ApiResultVo.error(ApiResultVoEnum.NETWORK_ERROR.getIndex(), "网络请求错误");
            }
        } catch (Exception e) {
            return ApiResultVo.error(ApiResultVoEnum.Fail.getIndex(), "系统异常：" + e.getMessage());
        }
    }

    /**
     * 取消已获取的电子面单号（logistics.cancelOrder）
     * 面单有任何物流轨迹之后平台不允许取消；已取消过的单号按幂等成功处理。
     */
    public static ApiResultVo<String> cancelWaybillCode(String appKey, String appSecret, String accessToken,
                                                        String logisticsCode, String trackNo) {
        String method = "logistics.cancelOrder";

        WaybillCancelRequest request = new WaybillCancelRequest();
        request.setLogistics_code(logisticsCode);
        request.setTrack_no(trackNo);
        String paramJson = JSONObject.toJSONString(request);

        long timestamp = System.currentTimeMillis() / 1000;
        String signStr = "app_key" + appKey + "method" + method + "param_json" + paramJson + "timestamp" + timestamp + "v" + "2";
        String sign = MD5Utils.MD5Encode(appSecret + signStr + appSecret);

        String sendUrl = "https://openapi-fxg.jinritemai.com/logistics/cancelOrder";

        Map<String, String> params = new HashMap<>();
        params.put("method", method);
        params.put("app_key", appKey);
        params.put("access_token", accessToken);
        params.put("timestamp", timestamp + "");
        params.put("param_json", paramJson);
        params.put("v", "2");
        params.put("sign", sign);

        try {
            String surl = sendUrl + "?" + HttpUtil.map2Url(params);
            HttpResponse<String> response = ExpressClient.doPost(surl, paramJson);
            if (response.statusCode() == 200) {
                String resultStr = response.body();
                JSONObject resultObj = JSONObject.parseObject(resultStr);
                Integer code = resultObj == null ? null : resultObj.getInteger("code");
                String subCode = resultObj == null ? null : resultObj.getString("sub_code");
                String subMsg = resultObj == null ? null : resultObj.getString("sub_msg");
                if (code != null && code == 10000) {
                    JSONObject data = resultObj.getJSONObject("data");
                    JSONObject cancelResult = data == null ? null : data.getJSONObject("cancel_result");
                    Object success = cancelResult == null ? null : cancelResult.get("success");
                    if (Boolean.TRUE.equals(success) || "true".equalsIgnoreCase(String.valueOf(success))) {
                        return ApiResultVo.success("取消成功");
                    }
                    return ApiResultVo.error(ApiResultVoEnum.Fail.getIndex(),
                            firstText(subMsg, resultObj.getString("msg"), "平台未确认取消成功"));
                }
                if (isAlreadyCancelled(subCode, subMsg)) {
                    return ApiResultVo.success("平台已取消，无需重复取消");
                }
                return ApiResultVo.error(ApiResultVoEnum.Fail.getIndex(),
                        "请求API错误：" + firstText(subMsg, resultObj == null ? null : resultObj.getString("msg")));
            } else {
                return ApiResultVo.error(ApiResultVoEnum.NETWORK_ERROR.getIndex(), "网络请求错误");
            }
        } catch (Exception e) {
            return ApiResultVo.error(ApiResultVoEnum.Fail.getIndex(), "系统异常：" + e.getMessage());
        }
    }

    /**
     * 平台返回“已取消/重复取消/已消单”时按幂等成功处理
     */
    private static boolean isAlreadyCancelled(String subCode, String subMsg) {
        if (subCode != null && (subCode.endsWith(":10901") || subCode.endsWith(":10801")
                || subCode.endsWith(":1102") || subCode.endsWith(":8037"))) {
            return true;
        }
        if (subMsg == null) {
            return false;
        }
        return subMsg.contains("已经取消") || subMsg.contains("已取消成功")
                || subMsg.contains("重复取消") || subMsg.contains("已消单");
    }

    private static String firstText(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value;
            }
        }
        return null;
    }

    /**
     * 构建抖音电子面单打印组件密文打印所需的 params
     * （对应开放平台 method=logistics.getShopKey 的签名查询串）
     */
    public static String buildPrintParams(String appKey, String appSecret, String accessToken) {
        String method = "logistics.getShopKey";
        String paramJson = "{}";
        long timestamp = System.currentTimeMillis() / 1000;
        String signStr = "app_key" + appKey + "method" + method + "param_json" + paramJson + "timestamp" + timestamp + "v" + "2";
        String sign = MD5Utils.MD5Encode(appSecret + signStr + appSecret);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("access_token", accessToken);
        params.put("app_key", appKey);
        params.put("method", method);
        params.put("param_json", paramJson);
        params.put("timestamp", timestamp + "");
        params.put("v", "2");
        params.put("sign", sign);
        try {
            return HttpUtil.map2Url(params);
        } catch (Exception e) {
            return "";
        }
    }
}
