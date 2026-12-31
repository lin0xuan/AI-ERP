package com.aierp.security;

import com.aierp.common.AjaxResult;
import com.aierp.enums.HttpStatus;
import com.alibaba.fastjson2.JSON;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 未认证统一入口：返回真实 HTTP 401 + JSON，严禁将内部异常消息（如 user.not.exists）透给客户端。
 */
@Component
public class AuthenticationExceptionHandler implements AuthenticationEntryPoint {

    private static final Logger log = LoggerFactory.getLogger(AuthenticationExceptionHandler.class);
    private static final String UNAUTHORIZED_MSG = "未登录或登录状态已失效，请重新登录";

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException authException) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        AjaxResult body = AjaxResult.error(HttpStatus.UNAUTHORIZED, UNAUTHORIZED_MSG);
        try {
            response.getWriter().write(JSON.toJSONString(body));
        } catch (IOException e) {
            log.warn("写入 401 响应失败: {}", e.toString());
            throw e;
        }
    }
}
