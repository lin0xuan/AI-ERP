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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.io.PrintWriter;

/**
 * token过滤器 验证token有效性
 * 
 * @author qihang
 */
@Component
public class JwtAuthenticationTokenFilter extends OncePerRequestFilter {
    @Autowired
    private TokenService tokenService;
    @Autowired
    private ISysUserService userService;
    /**
     * 需要拦截的请求头信息
     */
    @Value("${token.header:'Authorization'}")
    public String TOKEN_HEADER = "Authorization";
    private Logger log = LoggerFactory.getLogger(getClass());

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
//        String token = exchange.getRequest().getHeaders().getFirst(TOKEN_HEADER);
//        String token = request.getHeader("Authorization");
//        if(StringUtils.isEmpty(token)){
//            token = request.getParameter("token");
//        }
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
            fallback(" 授权过期！", response);
            return;
        }
        chain.doFilter(request, response);
    }

    /** 只放行精确的登录、验证码和平台回跳。不能用 contains，否则路径里带 login 或 config 就会跳过令牌。 */
    private boolean isAnonymous(HttpServletRequest request) {
        String url = request.getRequestURI();
        return "/login".equals(url)
                || "/api/sys-api/login".equals(url)
                || "/captchaImage".equals(url)
                || "/api/sys-api/captchaImage".equals(url)
                || "/favicon.ico".equals(url)
                || "/home".equals(url)
                || "/api/ops/health".equals(url)
                || "/api/ops/health/live".equals(url)
                || "/error".equals(url)
                || url.endsWith("/oauth_callback")
                || url.endsWith("/code_callback")
                || isPublicConfig(url);
    }

    private boolean isPublicConfig(String url) {
        for (String key : new String[]{"sys.name", "sys.name.mms", "sys.name.vms", "sys.account.captchaEnabled"}) {
            if (url.equals("/api/sys-api/system/config/getConfigValue/" + key)
                    || url.equals("/api/sys-api/system/config/configKey/" + key)) {
                return true;
            }
        }
        return false;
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
        PrintWriter writer = null;
        try {
            if (message == null) {
                message = "401 Forbidden";
            }
            AjaxResult res = AjaxResult.error(HttpStatus.UNAUTHORIZED, message);
            writer = response.getWriter();
            writer.append(JSON.toJSONString(res));
        } catch (IOException e) {
            log.error(e.getMessage());
        } finally {
            if (writer != null) {
                writer.close();
            }
        }
    }
}
