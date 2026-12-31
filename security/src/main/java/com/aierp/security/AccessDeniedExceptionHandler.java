package com.aierp.security;

import com.aierp.common.AjaxResult;
import com.aierp.enums.HttpStatus;
import com.alibaba.fastjson2.JSON;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 已认证但无权限统一入口：直接由 ExceptionTranslationFilter 写回 HTTP 403 中文 JSON，
 * 不走容器 /error 转发，避免 403 被错误页二次包装成 HTTP 200 或泄露英文异常栈。
 */
@Component
public class AccessDeniedExceptionHandler implements AccessDeniedHandler {

    private static final Logger log = LoggerFactory.getLogger(AccessDeniedExceptionHandler.class);
    private static final String FORBIDDEN_MSG = "无权限执行此操作，请联系管理员授权";

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException accessDeniedException) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        AjaxResult body = AjaxResult.error(HttpStatus.FORBIDDEN, FORBIDDEN_MSG);
        try {
            response.getWriter().write(JSON.toJSONString(body));
        } catch (IOException e) {
            log.warn("写入 403 响应失败: {}", e.toString());
            throw e;
        }
    }
}
