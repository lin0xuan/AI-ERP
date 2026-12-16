package com.aierp.open.dou.request;

import lombok.Data;

/**
 * 取消已获取的电子面单号请求（logistics.cancelOrder）
 */
@Data
public class WaybillCancelRequest {

    /**
     * 物流公司编码
     */
    private String logistics_code;

    /**
     * 运单号
     */
    private String track_no;
}