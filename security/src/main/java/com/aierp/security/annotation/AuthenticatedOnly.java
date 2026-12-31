package com.aierp.security.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 显式声明：本接口只需“已登录即可”，不要求特定菜单权限码。
 * 仅允许用于本人数据自助操作、通用下拉/地区字典、图片上传等场景，必须在 reason 中写明业务依据。
 * ControllerSecurityGateTest 会审计每个端点：未加 @PreAuthorize 的写接口除非在本门禁显式白名单或方法体内有权限守卫，否则一律失败。
 */
@Documented
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface AuthenticatedOnly {
    /** 为什么本接口允许“登录即可”而不绑定具体权限码。 */
    String reason();
}