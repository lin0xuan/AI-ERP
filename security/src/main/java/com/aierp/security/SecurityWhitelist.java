package com.aierp.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 匿名放行白名单的唯一事实来源：同时供 SecurityConfig 的 URL 授权规则与 JwtAuthenticationTokenFilter 使用。
 * 严格按 (HTTP 方法, 精确路径) 匹配，禁止 contains、endsWith 或通配符绕过令牌校验。
 */
public final class SecurityWhitelist {

    public static final Set<String> PUBLIC_CONFIG_KEYS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "sys.name", "sys.name.mms", "sys.name.vms", "sys.account.captchaEnabled")));

    private static final List<RequestMatcher> MATCHERS;

    static {
        List<RequestMatcher> list = new ArrayList<>();
        // 登录与验证码（登录仅 POST，GET 不得匿名绕过）
        list.add(post("/login"));
        list.add(post("/api/sys-api/login"));
        list.add(get("/captchaImage"));
        list.add(get("/api/sys-api/captchaImage"));
        // 静态图标、首页提示与运维健康探针
        list.add(get("/favicon.ico"));
        list.add(get("/home"));
        list.add(get("/api/ops/health"));
        list.add(get("/api/ops/health/live"));
        // 容器内部错误分发
        list.add(PathPatternRequestMatcher.pathPattern("/error"));
        // 平台 OAuth 回调：只放行精确的回调入口路径，禁止 endsWith 通配
        list.add(get("/pdd/oauth_callback"));
        list.add(get("/api/oms-api/pdd/oauth_callback"));
        for (String path : new String[]{"/api/oms-api/tao/oauth_callback", "/api/oms-api/tao/code_callback",
                "/api/oauth/oauth_callback", "/api/oauth/code_callback"}) {
            list.add(get(path));
            list.add(post(path));
        }
        // 4 个公开参数键：仅 GET 可匿名读取，其余参数键必须登录且具备 system:config:list
        for (String key : PUBLIC_CONFIG_KEYS) {
            list.add(get("/api/sys-api/system/config/getConfigValue/" + key));
            list.add(get("/api/sys-api/system/config/configKey/" + key));
        }
        MATCHERS = Collections.unmodifiableList(list);
    }

    private SecurityWhitelist() {
    }

    private static RequestMatcher get(String pattern) {
        return PathPatternRequestMatcher.pathPattern(HttpMethod.GET, pattern);
    }

    private static RequestMatcher post(String pattern) {
        return PathPatternRequestMatcher.pathPattern(HttpMethod.POST, pattern);
    }

    /** Spring Security requestMatchers(RequestMatcher...) 与 JwtAuthenticationTokenFilter 共用同一组匹配器。 */
    public static List<RequestMatcher> permitAllMatchers() {
        return MATCHERS;
    }

    public static boolean isPermitted(HttpServletRequest request) {
        for (RequestMatcher matcher : MATCHERS) {
            if (matcher.matches(request)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isPublicConfigKey(String key) {
        return key != null && PUBLIC_CONFIG_KEYS.contains(key);
    }
}