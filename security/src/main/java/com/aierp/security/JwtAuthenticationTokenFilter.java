package com.aierp.security;

import com.aierp.common.AjaxResult;
import com.aierp.enums.HttpStatus;
import com.aierp.enums.UserStatus;
import com.aierp.model.entity.SysUser;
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
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * token过滤器 验证token有效性
 * 匿名放行严格委托给 {@link SecurityWhitelist}（HTTP 方法 + 精确路径），与 Spring Security URL 授权保持一致。
 */
@Component
public class JwtAuthenticationTokenFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationTokenFilter.class);

    @Autowired
    private TokenService tokenService;
    @Autowired
    private ISysUserService userService;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (isAnonymous(request)) {
            chain.doFilter(request, response);
            return;
        }
        LoginUser loginUser = tokenService.getLoginUser(request);
        if (loginUser != null && accountStillActive(loginUser)) {
            tokenService.verifyToken(loginUser);
            UsernamePasswordAuthenticationToken authenticationToken = new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities());
            authenticationToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authenticationToken);
        } else {
            fallback("未登录或登录状态已失效，请重新登录", response);
            return;
        }
        chain.doFilter(request, response);
    }

    /** 委托统一白名单：仅精确 (HTTP 方法, 路径) 放行，禁止 contains、endsWith 或后缀通配。 */
    private boolean isAnonymous(HttpServletRequest request) {
        return SecurityWhitelist.isPermitted(request);
    }

    private boolean accountStillActive(LoginUser loginUser) {
        try {
            SysUser dbUser = userService.selectUserById(loginUser.getUserId());
            if (dbUser == null
                    || UserStatus.DISABLE.getCode().equals(dbUser.getStatus())
                    || UserStatus.DELETED.getCode().equals(dbUser.getDelFlag())) {
                tokenService.delLoginUser(loginUser.getToken());
                return false;
            }
            return true;
        } catch (RuntimeException ex) {
            log.warn("校验账号状态失败，拒绝本次请求: {}", ex.toString());
            return false;
        }
    }

    private void fallback(String message, HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding("UTF-8");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        AjaxResult res = AjaxResult.error(HttpStatus.UNAUTHORIZED, message);
        try {
            response.getWriter().write(JSON.toJSONString(res));
        } catch (IOException e) {
            log.error("写入过滤器 401 响应失败: {}", e.getMessage());
        }
    }
}
