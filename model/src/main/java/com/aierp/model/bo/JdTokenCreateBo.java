package com.aierp.model.bo;

import lombok.Data;

@Data
public class JdTokenCreateBo {
    private Long shopId;
    private Integer shopType;
    private String code;
    /** 发起授权时下发的一次性 state，回调时换回店铺。 */
    private String state;
}
