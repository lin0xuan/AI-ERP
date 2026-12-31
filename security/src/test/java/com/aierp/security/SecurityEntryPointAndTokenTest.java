package com.aierp.security;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * H-03 / M-03 / L-04 / L-05：认证入口、权限拒绝入口、匿名白名单、Token 前缀剥离与 CORS 安全契约。
 */
class SecurityEntryPointAndTokenTest {

    @Test
    void entryPointReturnsHttp401JsonWithoutLeakingExceptionMessage() throws Exception {
        AuthenticationExceptionHandler entryPoint = new AuthenticationExceptionHandler();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/erp-api/order/list");
        MockHttpServletResponse response = new MockHttpServletResponse();

        entryPoint.commence(request, response, new BadCredentialsException("user.not.exists"));

        assertEquals(401, response.getStatus(), "未认证请求必须返回真实 HTTP 401，而不是 HTTP 200");
        assertTrue(response.getContentType().contains("application/json"));
        JSONObject body = JSON.parseObject(response.getContentAsString(StandardCharsets.UTF_8));
        assertEquals(401, body.getIntValue("code"));
        assertNotNull(body.getString("msg"));
        assertFalse(body.getString("msg").contains("user.not.exists"), "严禁向客户端透出原始异常 key/消息");
        assertFalse(body.getString("msg").isBlank());
    }

    @Test
    void accessDeniedHandlerReturnsHttp403ChineseJson() throws Exception {
        AccessDeniedHandler handler;
        try {
            Class<?> cls = Class.forName("com.aierp.security.AccessDeniedExceptionHandler");
            handler = (AccessDeniedHandler) cls.getDeclaredConstructor().newInstance();
        } catch (ClassNotFoundException e) {
            fail("缺少 AccessDeniedExceptionHandler：403 必须返回中文 JSON 且不被 /error 覆盖");
            return;
        }
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/erp-api/stockOut/out");
        MockHttpServletResponse response = new MockHttpServletResponse();

        handler.handle(request, response, new AccessDeniedException("Access is denied"));

        assertEquals(403, response.getStatus(), "已登录但无权限必须返回真实 HTTP 403");
        assertTrue(response.getContentType().contains("application/json"));
        JSONObject body = JSON.parseObject(response.getContentAsString(StandardCharsets.UTF_8));
        assertEquals(403, body.getIntValue("code"));
        assertTrue(body.getString("msg").contains("无权限"), "403 提示必须明确告知用户缺少权限而非暴露英文堆栈");
    }

    @Test
    void jwtFilterAnonymousCheckIsMethodAwareAndDoesNotUseSuffixMatching() {
        JwtAuthenticationTokenFilter filter = new JwtAuthenticationTokenFilter();
        assertFalse(invokeIsAnonymous(filter, "GET", "/login"), "GET /login 不应绕过 JWT 校验");
        assertTrue(invokeIsAnonymous(filter, "POST", "/login"), "POST /login 必须匿名放行");
        assertFalse(invokeIsAnonymous(filter, "PUT", "/login"));
        assertFalse(invokeIsAnonymous(filter, "GET", "/api/sys-api/login"));
        assertTrue(invokeIsAnonymous(filter, "POST", "/api/sys-api/login"));
        assertFalse(invokeIsAnonymous(filter, "PUT", "/api/sys-api/login"));

        assertTrue(invokeIsAnonymous(filter, "GET", "/captchaImage"));
        assertFalse(invokeIsAnonymous(filter, "POST", "/captchaImage"));
        assertTrue(invokeIsAnonymous(filter, "GET", "/api/ops/health"));
        assertFalse(invokeIsAnonymous(filter, "POST", "/api/ops/health"));

        assertTrue(invokeIsAnonymous(filter, "GET", "/api/oms-api/pdd/oauth_callback"));
        assertTrue(invokeIsAnonymous(filter, "GET", "/api/oms-api/tao/oauth_callback"));
        assertTrue(invokeIsAnonymous(filter, "POST", "/api/oms-api/tao/code_callback"));
        assertFalse(invokeIsAnonymous(filter, "DELETE", "/api/oms-api/tao/code_callback"));

        assertFalse(invokeIsAnonymous(filter, "GET", "/api/evil/oauth_callback"), "禁止 endsWith 后缀放行任意 oauth_callback");
        assertFalse(invokeIsAnonymous(filter, "GET", "/api/evil/code_callback"), "禁止 endsWith 后缀放行任意 code_callback");
        assertFalse(invokeIsAnonymous(filter, "GET", "/api/oms-api/pdd/oauth_callback/extra"));
    }

    private boolean invokeIsAnonymous(JwtAuthenticationTokenFilter filter, String method, String uri) {
        Boolean result = ReflectionTestUtils.invokeMethod(filter, "isAnonymous",
                new MockHttpServletRequest(method, uri));
        return Boolean.TRUE.equals(result);
    }

    @Test
    void tokenServiceDeclaresConfigurableHeaderField() {
        Field headerField = null;
        for (Field f : TokenService.class.getDeclaredFields()) {
            if (f.getName().equals("header")) headerField = f;
        }
        assertNotNull(headerField, "TokenService 应恢复 @Value(\"${token.header:Authorization}\") private String header 字段");
        Value valueAnn = headerField.getAnnotation(Value.class);
        assertNotNull(valueAnn, "header 字段必须有 @Value 注解");
        assertTrue(valueAnn.value().contains("token.header"), "@Value 必须指向 token.header 配置项");
    }

    @Test
    void tokenServiceStripsOnlyLeadingBearerPrefixNotMiddleOccurrences() {
        TokenService tokenService = new TokenService();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/erp-api/order/list");
        request.addHeader("Authorization", "Bearer Bearer abc123");
        String token = ReflectionTestUtils.invokeMethod(tokenService, "getToken", request);
        assertEquals("Bearer abc123", token, "应使用 substring 只剥离开头一个 Bearer 前缀，不能 replace 全局替换");
    }

    @Test
    void tokenServiceRejectsNonBearerAuthorizationHeader() {
        TokenService tokenService = new TokenService();
        MockHttpServletRequest bare = new MockHttpServletRequest("GET", "/api/erp-api/order/list");
        bare.addHeader("Authorization", "abc123");
        assertNull(ReflectionTestUtils.invokeMethod(tokenService, "getToken", bare), "裸 Token 请求头必须拒绝");
        MockHttpServletRequest emptyCred = new MockHttpServletRequest("GET", "/api/erp-api/order/list");
        emptyCred.addHeader("Authorization", "Bearer ");
        assertNull(ReflectionTestUtils.invokeMethod(tokenService, "getToken", emptyCred), "空 Bearer 凭证必须拒绝");
        MockHttpServletRequest valid = new MockHttpServletRequest("GET", "/api/erp-api/order/list");
        valid.addHeader("Authorization", "Bearer abc123");
        assertEquals("abc123", ReflectionTestUtils.invokeMethod(tokenService, "getToken", valid));
        MockHttpServletRequest sse = new MockHttpServletRequest("GET", "/api/erp-api/sse/notify_msg");
        sse.setParameter("token", "sse-uuid-1");
        assertNull(ReflectionTestUtils.invokeMethod(tokenService, "getToken", sse), "M-02 已上线 SSE 一次性短期票据，URL ?token= 回退必须彻底移除（替换原过渡断言，收紧而非放宽）");
    }

    @Test
    void corsUsesExplicitAllowedOriginsAndDisablesCredentialsAndWildcard() {
        SecurityConfig config = new SecurityConfig();
        CorsConfigurationSource source = config.corsConfigurationSource();
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/erp-api/goods/list");
        CorsConfiguration cors = source.getCorsConfiguration(req);
        assertNotNull(cors);
        assertTrue(cors.getAllowedOriginPatterns() == null || cors.getAllowedOriginPatterns().isEmpty(),
                "禁止使用 allowedOriginPatterns 通配符");
        assertEquals(Boolean.FALSE, cors.getAllowCredentials(),
                "系统通过 Authorization 头鉴权而非 Cookie，禁止 setAllowCredentials(true)");
        assertNull(cors.checkOrigin("https://evil.example.com"), "非白名单来源必须被拒绝");
        assertEquals("http://localhost:88", cors.checkOrigin("http://localhost:88"), "前端本地开发端口 88 应放行");
        assertNotNull(cors.checkOrigin("http://localhost:88"));
    }
}
