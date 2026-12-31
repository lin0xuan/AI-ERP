package com.aierp.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归：健康检查接口必须免 JWT 令牌（曾因未加入白名单导致 /api/ops/health 返回 401）。
 * 同时锁定匿名白名单的精确匹配语义：不能用 contains/前缀，否则路径里带 login/config 的接口会被绕过鉴权。
 */
class JwtAnonymousPathsTest {
    private final JwtAuthenticationTokenFilter filter = new JwtAuthenticationTokenFilter();

    private boolean anonymous(String uri) {
        return anonymous("GET", uri);
    }

    private boolean anonymous(String method, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        Boolean result = ReflectionTestUtils.invokeMethod(filter, "isAnonymous", request);
        return Boolean.TRUE.equals(result);
    }

    @Test
    void opsHealthEndpointsAreAnonymousButNotTheirSubPaths() {
        assertTrue(anonymous("/api/ops/health"));
        assertTrue(anonymous("/api/ops/health/live"));
        assertFalse(anonymous("/api/ops/health/extra"));
        assertFalse(anonymous("/api/ops/health2"));
    }

    @Test
    void loginCaptchaAndPlatformCallbacksStayAnonymous() {
        assertTrue(anonymous("POST", "/login"));
        assertFalse(anonymous("GET", "/login"));
        assertTrue(anonymous("POST", "/api/sys-api/login"));
        assertFalse(anonymous("GET", "/api/sys-api/login"));
        assertTrue(anonymous("/captchaImage"));
        assertTrue(anonymous("/api/sys-api/captchaImage"));
        assertTrue(anonymous("/favicon.ico"));
        assertTrue(anonymous("/home"));
        assertTrue(anonymous("/error"));
        assertTrue(anonymous("/api/oauth/oauth_callback"));
        assertTrue(anonymous("/api/oauth/code_callback"));
        assertFalse(anonymous("/api/oauth/oauth_callback/extra"));
    }

    @Test
    void onlyWhiteListedPublicConfigKeysAreAnonymous() {
        assertTrue(anonymous("/api/sys-api/system/config/getConfigValue/sys.name"));
        assertTrue(anonymous("/api/sys-api/system/config/configKey/sys.name"));
        assertTrue(anonymous("/api/sys-api/system/config/configKey/sys.account.captchaEnabled"));
        assertFalse(anonymous("/api/sys-api/system/config/configKey/sys.account.secret"));
        assertFalse(anonymous("/api/sys-api/system/config/getConfigValue/sys.name.extra"));
    }

    @Test
    void pathsMerelyContainingLoginOrConfigDoNotBypassToken() {
        assertFalse(anonymous("/api/sys-api/login-log"));
        assertFalse(anonymous("/api/order/loginHistory"));
        assertFalse(anonymous("/api/sys-api/system/config/configKey/sys.name/extra"));
        assertFalse(anonymous("/api/ops/health/login"));
    }
}