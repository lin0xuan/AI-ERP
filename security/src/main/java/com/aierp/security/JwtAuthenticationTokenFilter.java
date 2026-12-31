package com.aierp.security;

import com.aierp.common.AjaxResult;
import com.aierp.enums.HttpStatus;
import com.aierp.enums.UserStatus;
import com.aierp.model.entity.SysUser;
import com.aierp.security.service.SseTicketService;
import com.aierp.service.ISysUserService;
import com.alibaba.fastjson2.JSON;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * token 过滤器：仅接受 Authorization Bearer 请求头；SSE 订阅精确路径额外支持一次性短期票据 ?ticket=。
 * 匿名放行严格委托给 {@link SecurityWhitelist}。
 * 生命周期约束：本过滤器不标注 @Component，仅由 {@link SecurityConfig} 单一 @Bean 提供并加入 Spring Security 链，
 * 同时通过禁用的 FilterRegistrationBean 关闭 Tomcat 外层 Servlet 链自动注册，保证每个请求只执行一次。
 */
public class JwtAuthenticationTokenFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationTokenFilter.class);
    private static final String SSE_SUBSCRIBE_SUFFIX = "/api/erp-api/sse/notify_msg";

    @Autowired
    private TokenService tokenService;
    @Autowired
    private ISysUserService userService;
    @Autowired
    private SseTicketService sseTicketService;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (isAnonymous(request)) {
            chain.doFilter(request, response);
            return;
        }

        // M-02：SSE 订阅路径支持一次性短期票据鉴权（票据单次消费，且不会写入长期 login_tokens）
        String ticketParam = request.getParameter("ticket");
        if (ticketParam != null && isSseSubscribePath(request)) {
            LoginUser ticketUser = sseTicketService != null ? sseTicketService.consumeAndLoadUser(ticketParam) : null;
            if (ticketUser != null) {
                UsernamePasswordAuthenticationToken authToken =
                        new UsernamePasswordAuthenticationToken(ticketUser, null, ticketUser.getAuthorities());
                authToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authToken);
                log.info("SSE 一次性票据认证通过: userId={}", ticketUser.getUserId());
                chain.doFilter(request, response);
                return;
            }
        }

        LoginUser loginUser = tokenService.getLoginUser(request);
        if (loginUser == null) {
            SecurityContextHolder.clearContext();
            fallback("未登录或登录状态已失效，请重新登录", response);
            return;
        }

        Integer dbStatus = checkAccountStatus(loginUser.getUserId());
        if (dbStatus == null) {
            // 数据库查询瞬时异常：返回 HTTP 503 而非 401，绝不删除 Redis Token，避免用户被误登出
            SecurityContextHolder.clearContext();
            writeError(response, 503, 503, "服务暂时繁忙，请稍后重试");
            return;
        }
        if (dbStatus != 1) {
            tokenService.delLoginUser(loginUser.getToken());
            SecurityContextHolder.clearContext();
            fallback("账号已停用或登录状态已失效，请重新登录", response);
            return;
        }

        tokenService.verifyToken(loginUser);
        UsernamePasswordAuthenticationToken authenticationToken = new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities());
        authenticationToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authenticationToken);
        chain.doFilter(request, response);
    }

    /** 委托统一白名单：仅精确 (HTTP 方法, 路径) 放行，禁止 contains、endsWith 或后缀通配。 */
    private boolean isAnonymous(HttpServletRequest request) {
        return SecurityWhitelist.isPermitted(request);
    }

    private boolean isSseSubscribePath(HttpServletRequest request) {
        if (!"GET".equalsIgnoreCase(request.getMethod())) {
            return false;
        }
        String servletPath = request.getServletPath();
        String path = (servletPath != null && !servletPath.isEmpty()) ? servletPath : request.getRequestURI();
        return path != null && path.endsWith(SSE_SUBSCRIBE_SUFFIX);
    }

    /** 返回 1=账号正常；0=确认不存在/停用/删除；null=查询发生瞬时异常（不可视为账号失效）。 */
    private Integer checkAccountStatus(Long userId) {
        try {
            SysUser dbUser = userService.selectUserById(userId);
            if (dbUser == null
                    || UserStatus.DISABLE.getCode().equals(dbUser.getStatus())
                    || UserStatus.DELETED.getCode().equals(dbUser.getDelFlag())) {
                return 0;
            }
            return 1;
        } catch (RuntimeException ex) {
            log.warn("查询账号状态发生瞬时异常（将返回 503 保留会话）: {}", ex.toString());
            return null;
        }
    }

    private void fallback(String message, HttpServletResponse response) {
        writeError(response, HttpServletResponse.SC_UNAUTHORIZED, HttpStatus.UNAUTHORIZED, message);
    }

    private void writeError(HttpServletResponse response, int httpStatus, int bodyCode, String message) {
        response.setStatus(httpStatus);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        AjaxResult res = AjaxResult.error(bodyCode, message);
        try {
            response.getWriter().write(JSON.toJSONString(res));
        } catch (IOException e) {
            log.warn("写入安全响应失败: {}", e.toString());
        }
    }
}
