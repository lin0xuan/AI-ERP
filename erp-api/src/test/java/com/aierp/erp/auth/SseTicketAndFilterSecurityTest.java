package com.aierp.erp.auth;

import com.aierp.common.AjaxResult;
import com.aierp.enums.UserStatus;
import com.aierp.model.entity.SysUser;
import com.aierp.security.JwtAuthenticationTokenFilter;
import com.aierp.security.LoginUser;
import com.aierp.security.TokenService;
import com.aierp.security.annotation.AuthenticatedOnly;
import com.aierp.security.common.SecurityUtils;
import com.aierp.security.SecurityWhitelist;
import com.aierp.service.ISysUserService;
import com.aierp.service.SysPermissionService;
import com.aierp.sse.SseService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.bind.annotation.GetMapping;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * M-02 / L-05 SSE 一次性短期票据与 JWT 过滤器容错回归：
 * 移除 URL ?token= 长期凭证、票据单次消费与账号状态校验、仅精确 SSE 路径接受票据、DB 瞬时故障返回 503 不清 Token。
 */
class SseTicketAndFilterSecurityTest {

    private static final String SSE_PATH = "/api/erp-api/sse/notify_msg";
    private static final String TICKET_ENDPOINT = "/api/erp-api/sse/ticket";

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static void setFieldSafe(Object target, String field, Object value) {
        try {
            ReflectionTestUtils.setField(target, field, value);
        } catch (IllegalArgumentException e) {
            fail("缺少预期字段 " + target.getClass().getSimpleName() + "." + field + "（M-02 未实现）");
        }
    }

    private static Object invokeQuietly(Object target, String method, Class<?>[] types, Object... args) throws Exception {
        try {
            Method m = target.getClass().getMethod(method, types);
            return m.invoke(target, args == null ? new Object[]{null} : args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) throw ex;
            throw new RuntimeException(cause);
        }
    }

    private static SysUser activeUser(long id, String status, String delFlag) {
        SysUser u = new SysUser();
        u.setUserId(id);
        u.setDeptId(3L);
        u.setUserName("user" + id);
        u.setStatus(status);
        u.setDelFlag(delFlag);
        return u;
    }

    @Test
    @SuppressWarnings("unchecked")
    void sseTicketIsRandom64HexHasShortTtlSingleUseAndValidatesAccountStatus() throws Exception {
        Class<?> cls = Class.forName("com.aierp.security.service.SseTicketService");
        FakeStringRedisTemplate redis = new FakeStringRedisTemplate();
        ISysUserService userService = mock(ISysUserService.class);
        SysPermissionService permissionService = mock(SysPermissionService.class);
        when(permissionService.getMenuPermission(any())).thenReturn(Set.of("order:order:query"));

        SysUser active = activeUser(7L, "0", "0");
        SysUser disabled = activeUser(8L, "1", "0");
        when(userService.selectUserById(7L)).thenReturn(active);
        when(userService.selectUserById(8L)).thenReturn(disabled);

        Object service = cls.getConstructor(StringRedisTemplate.class, ISysUserService.class, SysPermissionService.class)
                .newInstance(redis, userService, permissionService);

        String t1 = (String) invokeQuietly(service, "issueTicket", new Class<?>[]{Long.class}, 7L);
        assertNotNull(t1);
        assertTrue(t1.matches("^[0-9a-f]{64}$"), "票据必须是 32 字节 SecureRandom 的 64 位十六进制字符串: " + t1);
        long expireSec = redis.getExpire("sse_ticket:" + t1, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(expireSec > 0 && expireSec <= 120, "票据 TTL 必须在 60~120 秒短窗口内，实际: " + expireSec);

        String t2 = (String) invokeQuietly(service, "issueTicket", new Class<?>[]{Long.class}, 7L);
        assertNotEquals(t1, t2, "每次签发必须是独立随机票据");

        LoginUser lu1 = (LoginUser) invokeQuietly(service, "consumeAndLoadUser", new Class<?>[]{String.class}, t1);
        assertNotNull(lu1, "第一次消费合法票据应成功返回 LoginUser");
        assertEquals(7L, lu1.getUserId());
        assertTrue(lu1.getAuthorities() != null);

        LoginUser lu2 = (LoginUser) invokeQuietly(service, "consumeAndLoadUser", new Class<?>[]{String.class}, t1);
        assertNull(lu2, "同一票据第二次消费（重放）必须失败返回 null");

        LoginUser luOther = (LoginUser) invokeQuietly(service, "consumeAndLoadUser", new Class<?>[]{String.class}, t2);
        assertNotNull(luOther, "未消费的第二张票据不受影响");

        String tDisabled = (String) invokeQuietly(service, "issueTicket", new Class<?>[]{Long.class}, 8L);
        assertNull(invokeQuietly(service, "consumeAndLoadUser", new Class<?>[]{String.class}, tDisabled),
                "已停用账号持有的票据即使用法正确也必须拒绝");

        String deletedTicket = (String) invokeQuietly(service, "issueTicket", new Class<?>[]{Long.class}, 9L);
        when(userService.selectUserById(9L)).thenReturn(activeUser(9L, "0", "2"));
        assertNull(invokeQuietly(service, "consumeAndLoadUser", new Class<?>[]{String.class}, deletedTicket),
                "已删除（del_flag=2）账号持有的票据必须拒绝");

        int before = redis.scriptExecutions.get();
        assertNull(invokeQuietly(service, "consumeAndLoadUser", new Class<?>[]{String.class}, (Object) null));
        assertNull(invokeQuietly(service, "consumeAndLoadUser", new Class<?>[]{String.class}, "short"));
        assertNull(invokeQuietly(service, "consumeAndLoadUser", new Class<?>[]{String.class}, "Z".repeat(64)));
        assertEquals(before, redis.scriptExecutions.get(), "格式非法的票据必须在访问 Redis 前直接拒绝");

        String svcSrc = Files.readString(Path.of(System.getProperty("user.dir")).resolve("..")
                .resolve("security/src/main/java/com/aierp/security/service/SseTicketService.java").normalize(), StandardCharsets.UTF_8);
        assertTrue(svcSrc.contains("jwt") == false || !svcSrc.contains("tokenService.verifyToken"), "票据换取用户身份不得生成或伪造长期 JWT 会话");
    }

    @Test
    void tokenServiceNeverReadsTokenFromUrlQueryAndNeverPrintsStackTrace() throws Exception {
        TokenService tokenService = new TokenService();
        MockHttpServletRequest q = new MockHttpServletRequest("GET", SSE_PATH);
        q.setParameter("token", "long-lived-jwt-in-url");
        assertNull(ReflectionTestUtils.invokeMethod(tokenService, "getToken", q),
                "URL 查询参数 ?token= 不得再被当作登录凭证，防止 token 进入访问日志/浏览器历史/Referer");

        MockHttpServletRequest both = new MockHttpServletRequest("GET", SSE_PATH);
        both.addHeader("Authorization", "Bearer header-jwt-1");
        both.setParameter("token", "url-token-should-not-be-used");
        assertEquals("header-jwt-1", ReflectionTestUtils.invokeMethod(tokenService, "getToken", both));

        String src = Files.readString(Path.of(System.getProperty("user.dir")).resolve("..")
                .resolve("security/src/main/java/com/aierp/security/TokenService.java").normalize(), StandardCharsets.UTF_8);
        assertFalse(src.contains("getParameter(\"token\")"), "TokenService 源码不得再调用 getParameter(\"token\")");
        assertFalse(src.contains("printStackTrace("), "TokenService 解析异常禁止 printStackTrace");
        assertFalse(src.contains("System.err"), "TokenService 禁止直接写 System.err");
    }

    @Test
    void sseTicketEndpointIsAuthenticatedOnlyAndNotAnonymousWhitelist() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", TICKET_ENDPOINT);
        assertFalse(SecurityWhitelist.isPermitted(req), "SSE 票据签发端点绝不能进入匿名白名单");

        Class<?> controllerCls = Class.forName("com.aierp.erp.controller.NotifyController");
        Method ticketMethod = null;
        for (Method m : controllerCls.getDeclaredMethods()) {
            for (GetMapping gm : m.getAnnotationsByType(GetMapping.class)) {
                for (String value : gm.value()) {
                    if (TICKET_ENDPOINT.equals(value)) ticketMethod = m;
                }
            }
        }
        assertNotNull(ticketMethod, "NotifyController 必须提供 GET " + TICKET_ENDPOINT + " 端点");
        AuthenticatedOnly authOnly = ticketMethod.getAnnotation(AuthenticatedOnly.class);
        assertNotNull(authOnly, "GET /sse/ticket 必须标注 @AuthenticatedOnly 要求登录");
        assertTrue(authOnly.reason().trim().length() >= 4, "@AuthenticatedOnly reason 必须给出明确理由");

        // 通过最大参数构造器实例化 NotifyController（兼容字段注入演进）
        Constructor<?> ctor = controllerCls.getConstructors()[0];
        Object[] args = new Object[ctor.getParameterTypes().length];
        for (int i = 0; i < args.length; i++) {
            Class<?> p = ctor.getParameterTypes()[i];
            if (p == SseService.class) args[i] = mock(SseService.class);
            else {
                Class<?> svcCls = Class.forName("com.aierp.security.service.SseTicketService");
                assertEquals(svcCls, p, "未知构造参数类型: " + p);
                Object svc = mock(svcCls);
                when(((com.aierp.security.service.SseTicketService) svc).issueTicket(org.mockito.ArgumentMatchers.anyLong())).thenReturn("f".repeat(64));
                args[i] = svc;
            }
        }
        Object controller = ctor.newInstance(args);

        LoginUser current = new LoginUser(42L, 3L, activeUser(42L, "0", "0"), Set.of("sse:read"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(current, null, current.getAuthorities()));
        AjaxResult result = (AjaxResult) ticketMethod.invoke(controller);
        assertEquals(200, ((Number) result.get("code")).intValue(), "登录用户申请 SSE 票据必须返回 code=200");
        Object data = result.get("data");
        assertNotNull(data, "响应必须包含 data");
        Object ticket = data instanceof java.util.Map<?, ?> map ? map.get("ticket") : result.get("ticket");
        assertNotNull(ticket, "响应 data 中必须包含 ticket 字段");
        assertEquals(64, ticket.toString().length());
    }

    private MockHttpServletResponse runFilter(JwtAuthenticationTokenFilter filter, MockHttpServletRequest req,
                                              AtomicReference<Object> principalSeenInChain) throws Exception {
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter.doFilter(req, resp, (r, s) -> {
            principalSeenInChain.set(SecurityContextHolder.getContext().getAuthentication() != null
                    ? SecurityContextHolder.getContext().getAuthentication().getPrincipal() : null);
        });
        return resp;
    }

    @Test
    @SuppressWarnings("unchecked")
    void jwtFilterAcceptsTicketOnlyOnExactSseSubscribePathAndRejectsUrlTokenFallback() throws Exception {
        Class<?> svcCls = Class.forName("com.aierp.security.service.SseTicketService");
        Object ticketSvc = mock(svcCls);
        LoginUser ticketUser = new LoginUser(9L, 3L, activeUser(9L, "0", "0"), Set.of("sse:read"));
        when(invokeQuietly(ticketSvc, "consumeAndLoadUser", new Class<?>[]{String.class}, "ticket-ok"))
                .thenReturn(ticketUser);

        TokenService tokenService = mock(TokenService.class);
        when(tokenService.getLoginUser(any())).thenReturn(null);

        JwtAuthenticationTokenFilter filter = new JwtAuthenticationTokenFilter();
        setFieldSafe(filter, "tokenService", tokenService);
        setFieldSafe(filter, "userService", mock(ISysUserService.class));
        setFieldSafe(filter, "sseTicketService", ticketSvc);

        // 1) SSE 精确路径 + ticket：认证通过，下游能读到 LoginUser(9)
        MockHttpServletRequest sse = new MockHttpServletRequest("GET", SSE_PATH);
        sse.setParameter("ticket", "ticket-ok");
        sse.addParameter("clientId", "c1");
        AtomicReference<Object> seen = new AtomicReference<>();
        MockHttpServletResponse okResp = runFilter(filter, sse, seen);
        assertEquals(200, okResp.getStatus(), "合法 SSE 票据在精确订阅路径必须放行");
        assertTrue(seen.get() instanceof LoginUser lu && lu.getUserId() == 9L, "下游 SecurityContext 必须是票据对应的用户");
        SecurityContextHolder.clearContext();

        // 2) 非 SSE 普通接口 + 有效 ticket：绝不通用放行
        MockHttpServletRequest orderApi = new MockHttpServletRequest("GET", "/api/erp-api/order/list");
        orderApi.setParameter("ticket", "ticket-ok");
        AtomicReference<Object> orderSeen = new AtomicReference<>("UNSET");
        MockHttpServletResponse orderResp = runFilter(filter, orderApi, orderSeen);
        assertEquals(401, orderResp.getStatus(), "一次性票据绝不能作为通用 API 鉴权凭证");
        assertEquals("UNSET", orderSeen.get(), "票据在非 SSE 路径被拒绝时不得执行下游 Controller");

        // 3) SSE 路径 + 旧 ?token= 参数（filter 链不被短路）：必须拒绝（除非进入真实 TokenService 也解析失败）
        MockHttpServletRequest legacy = new MockHttpServletRequest("GET", SSE_PATH);
        legacy.setParameter("token", "url-token");
        AtomicReference<Object> legacySeen = new AtomicReference<>("UNSET");
        MockHttpServletResponse legacyResp = runFilter(filter, legacy, legacySeen);
        assertEquals(401, legacyResp.getStatus(), "无请求头时 ?token= 参数回退已移除，SSE 旧链接必须返回 401");
        assertEquals("UNSET", legacySeen.get());
    }

    @Test
    void jwtFilterDistinguishesTransientDbFailure503FromDisabledAccount401WithoutRevokingOnTransientError() throws Exception {
        TokenService tokenService = mock(TokenService.class);
        ISysUserService userService = mock(ISysUserService.class);
        JwtAuthenticationTokenFilter filter = new JwtAuthenticationTokenFilter();
        setFieldSafe(filter, "tokenService", tokenService);
        setFieldSafe(filter, "userService", userService);

        LoginUser cached = new LoginUser(5L, 3L, activeUser(5L, "0", "0"), Set.of("x:y:z"));
        when(tokenService.getLoginUser(any())).thenReturn(cached);

        // A. DB 瞬时故障：HTTP 503 JSON、不删除 Redis token、不执行下游业务
        doThrow(new RuntimeException("Communications link failure / HikariPool timeout")).when(userService).selectUserById(5L);
        AtomicReference<Object> seenTransient = new AtomicReference<>("UNSET");
        MockHttpServletResponse r503 = runFilter(filter, new MockHttpServletRequest("GET", "/api/erp-api/order/list"), seenTransient);
        assertEquals(503, r503.getStatus(), "账号状态查询 DB 瞬时异常必须返回 HTTP 503 而不是 401（避免误注销用户）: body=" + r503.getContentAsString());
        String body503 = r503.getContentAsString();
        assertTrue(body503.contains("503"), "503 响应体 code 必须明确为 503: " + body503);
        assertFalse(body503.contains("Communications link failure") || body503.contains("Hikari"), "503 响应体不得泄露底层数据库错误细节");
        verify(tokenService, never()).delLoginUser(anyString());
        assertEquals("UNSET", seenTransient.get());

        // B. 账号被停用：HTTP 401 并删除 Redis token
        SysUser disabled = activeUser(5L, "1", "0");
        doReturn(disabled).when(userService).selectUserById(5L);
        AtomicReference<Object> seenDisabled = new AtomicReference<>("UNSET");
        MockHttpServletResponse r401 = runFilter(filter, new MockHttpServletRequest("GET", "/api/erp-api/order/list"), seenDisabled);
        assertEquals(401, r401.getStatus(), "确认账号被停用/删除才返回 401");
        verify(tokenService).delLoginUser(cached.getToken());

        // C. 账号正常：HTTP 200 放行并写入 SecurityContext
        SysUser ok = activeUser(5L, "0", "0");
        doReturn(ok).when(userService).selectUserById(5L);
        AtomicReference<Object> seenOk = new AtomicReference<>();
        MockHttpServletResponse r200 = runFilter(filter, new MockHttpServletRequest("GET", "/api/erp-api/order/list"), seenOk);
        assertEquals(200, r200.getStatus(), "账号正常且 token 有效时必须正常放行");
        assertNotNull(seenOk.get());
    }

    @Test
    void frontendNavbarUsesSseTicketAndNeverAppendsLongLivedTokenToEventSourceUrl() throws Exception {
        Path repo = Path.of(System.getProperty("user.dir")).resolve("..").normalize();
        String navbar = Files.readString(repo.resolve("vue3/src/layout/components/Navbar.vue"), StandardCharsets.UTF_8);
        String messageApi = Files.readString(repo.resolve("vue3/src/api/sys/message.ts"), StandardCharsets.UTF_8);
        assertTrue(messageApi.contains(TICKET_ENDPOINT), "message.ts 必须封装 GET /api/erp-api/sse/ticket API");
        assertTrue(navbar.contains("getSseTicket"), "Navbar.vue 必须先请求一次性票据再建立 EventSource");
        assertTrue(navbar.contains("ticket="), "EventSource URL 必须携带一次性 ticket 参数");
        assertFalse(navbar.contains("&token=") || navbar.contains("'?token="), "Navbar.vue 禁止再把长期 token 拼进 SSE URL 查询参数");
    }

    @Test
    void jwtTokenFilterIsRegisteredOnceInSecurityChainOnly() throws Exception {
        // BUG-119：@Component + com.aierp.security.SecurityConfig @Bean 双声明导致两个不同实例分别注册进 Tomcat 外层 Servlet 链与 Spring Security 链，
        // 一次性票据在外层被消费后，内层链二次消费拿到 null 并返回 401（真实 18088 现场复现）。
        assertFalse(JwtAuthenticationTokenFilter.class.isAnnotationPresent(org.springframework.stereotype.Component.class),
                "JwtAuthenticationTokenFilter 只能由 com.aierp.security.SecurityConfig 单一 @Bean 管理并仅进入 Spring Security 过滤器链，禁止 @Component 再次进入 Tomcat 外层 Servlet 链");

        org.springframework.boot.web.servlet.FilterRegistrationBean<?> reg = findJwtOuterRegistrationDisabled();
        assertNotNull(reg, "com.aierp.security.SecurityConfig 必须声明 FilterRegistrationBean<JwtAuthenticationTokenFilter> 并 setEnabled(false)，显式禁止外层 Servlet 容器重复注册");
        assertFalse(reg.isEnabled(), "JwtAuthenticationTokenFilter 的外层 Servlet FilterRegistrationBean 必须 enabled=false（只走 Spring Security 链）");
        assertNotNull(reg.getFilter(), "FilterRegistrationBean 必须绑定 JwtAuthenticationTokenFilter 实例");
    }

    @Test
    void singleUseTicketReachesDownstreamOnceWithExactlyOneConsumptionAndReplayRejected() throws Exception {
        // 使用真实 Spring 容器（赋予真实 beanName 给 OncePerRequestFilter 的 ALREADY_FILTERED 键）、
        // 真实 SecurityConfig 构建的 springSecurityFilterChain，以及 Spring Boot 原生 ServletContextInitializerBeans
        // 枚举 Tomcat 外层 Servlet 链的 FilterRegistrationBean，完整复现生产请求链路。
        Class<?> svcCls = Class.forName("com.aierp.security.service.SseTicketService");
        @SuppressWarnings("unchecked")
        Object ticketSvc = mock(svcCls);
        LoginUser ticketUser = new LoginUser(9L, 3L, activeUser(9L, "0", "0"), Set.of("sse:read"));
        java.util.concurrent.atomic.AtomicBoolean consumed = new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicInteger consumeCalls = new java.util.concurrent.atomic.AtomicInteger(0);
        when(invokeQuietly(ticketSvc, "consumeAndLoadUser", new Class<?>[]{String.class}, "ticket-single"))
                .thenAnswer(inv -> {
                    consumeCalls.incrementAndGet();
                    return consumed.compareAndSet(false, true) ? ticketUser : null;
                });

        TokenService tokenService = mock(TokenService.class);
        when(tokenService.getLoginUser(any())).thenReturn(null);

        org.springframework.context.annotation.AnnotationConfigApplicationContext ctx =
                new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        org.springframework.beans.factory.support.DefaultListableBeanFactory bf = ctx.getDefaultListableBeanFactory();
        bf.registerSingleton("servletContext", new org.springframework.mock.web.MockServletContext());
        try {
            bf.registerSingleton("tokenService", tokenService);
            bf.registerSingleton("userService", mock(ISysUserService.class));
            bf.registerSingleton("sseTicketService", ticketSvc);
            bf.registerSingleton("userDetailsServiceImpl", mock(com.aierp.security.UserDetailsServiceImpl.class));
            bf.registerSingleton("invalidAuthenticationEntryPoint", mock(com.aierp.security.AuthenticationExceptionHandler.class));
            bf.registerSingleton("accessDeniedExceptionHandler", mock(com.aierp.security.AccessDeniedExceptionHandler.class));
            bf.registerSingleton("logoutSuccessHandlerImpl", mock(com.aierp.security.LogoutSuccessHandlerImpl.class));

            // 模拟 Spring Boot @SpringBootApplication 默认 @ComponentScan：@Component 存在时以其默认 beanName 注册独立实例并由 Spring 真实装配字段
            if (JwtAuthenticationTokenFilter.class.isAnnotationPresent(org.springframework.stereotype.Component.class)) {
                bf.registerBeanDefinition("jwtAuthenticationTokenFilter",
                        new org.springframework.beans.factory.support.RootBeanDefinition(JwtAuthenticationTokenFilter.class));
            }

            ctx.register(org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration.class,
                    com.aierp.security.SecurityConfig.class);
            ctx.refresh();

            jakarta.servlet.Filter springSecurityFilterChain = ctx.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class);
            // Tomcat 外层链顺序：DelegatingFilterProxyRegistrationBean("springSecurityFilterChain") 默认 order=-100，普通 Filter 自动包装默认 LOWEST_PRECEDENCE，故 securityFilterChain 在前
            List<jakarta.servlet.Filter> fullChain = new java.util.ArrayList<>();
            fullChain.add(springSecurityFilterChain);
            org.springframework.boot.web.servlet.ServletContextInitializerBeans initializers =
                    new org.springframework.boot.web.servlet.ServletContextInitializerBeans(ctx);
            for (org.springframework.boot.web.servlet.ServletContextInitializer init : initializers) {
                if (init instanceof org.springframework.boot.web.servlet.FilterRegistrationBean<?> frb) {
                    if (!frb.isEnabled()) continue;
                    jakarta.servlet.Filter f = frb.getFilter();
                    if (f != null && f != springSecurityFilterChain && !fullChain.contains(f)) {
                        fullChain.add(f);
                    }
                }
            }

            // 第一次请求：合法 ?ticket= 在整个 Tomcat 外层 + Spring Security 链路中只消费一次票据并到达业务终端
            SecurityContextHolder.clearContext();
            AtomicReference<Object> seenInBusinessChain = new AtomicReference<>("UNSET");
            MockHttpServletRequest req1 = new MockHttpServletRequest("GET", SSE_PATH);
            req1.setParameter("ticket", "ticket-single");
            MockHttpServletResponse resp1 = new MockHttpServletResponse();
            jakarta.servlet.FilterChain terminal = (r, s) -> seenInBusinessChain.set(
                    SecurityContextHolder.getContext().getAuthentication() != null
                            ? SecurityContextHolder.getContext().getAuthentication().getPrincipal() : null);

            buildChain(fullChain, 0, terminal).doFilter(req1, resp1);
            assertEquals(1, consumeCalls.get(),
                    "合法一次性票据在 Tomcat 外层链+Spring Security 链全链路必须恰好消费 1 次，实际=" + consumeCalls.get() + "，外层注册链=" + describeFilters(fullChain));
            assertEquals(200, resp1.getStatus(), "合法一次性票据 ?ticket= 首次请求应返回 HTTP 200，实际 body=" + resp1.getContentAsString());
            assertTrue(seenInBusinessChain.get() instanceof LoginUser lu && lu.getUserId() == 9L,
                    "下游业务链必须拿到票据对应的 LoginUser(9)，实际=" + seenInBusinessChain.get());

            // 第二次请求：同一票据重放必须被拦截为 401 且不进入业务链（新 MockHttpServletRequest 无 ALREADY_FILTERED 残留）
            SecurityContextHolder.clearContext();
            AtomicReference<Object> seenReplay = new AtomicReference<>("UNSET");
            MockHttpServletRequest req2 = new MockHttpServletRequest("GET", SSE_PATH);
            req2.setParameter("ticket", "ticket-single");
            MockHttpServletResponse resp2 = new MockHttpServletResponse();
            jakarta.servlet.FilterChain terminal2 = (r, s) -> seenReplay.set("REACHED");
            buildChain(fullChain, 0, terminal2).doFilter(req2, resp2);
            assertEquals(401, resp2.getStatus(), "已消费票据重放必须返回 401，实际 body=" + resp2.getContentAsString());
            assertEquals("UNSET", seenReplay.get(), "已消费票据重放不得进入下游业务链");
        } finally {
            ctx.close();
        }
    }

    @Test
    void sseConnectionSendsImmediateCommentHandshakeFrameBeforeFirstHeartbeat() throws Exception {
        // BUG-120：createConnection 建立 SSE 后必须在首个 30s 心跳之前就写入首帧，Spring MVC initialize 时立即 flush HTTP 响应头，
        // 否则 Tomcat 不提交响应头（最坏等 30s 心跳），浏览器 EventSource.onopen 延迟且上游 15s 首包超时会直接掐断连接。
        SseService sse = new SseService();
        String clientId = "sse-handshake-test-" + System.nanoTime();
        org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter = sse.createConnection(clientId, 7L);
        try {
            assertNotNull(emitter);
            @SuppressWarnings("unchecked")
            Set<org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter.DataWithMediaType> early =
                    (Set<org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter.DataWithMediaType>)
                            ReflectionTestUtils.getField(emitter, "earlySendAttempts");
            assertNotNull(early, "ResponseBodyEmitter earlySendAttempts 不应为空引用");
            assertFalse(early.isEmpty(), "SSE createConnection 必须立即写入首帧握手，不能空等最长 30 秒的心跳才提交响应头");
            StringBuilder raw = new StringBuilder();
            for (org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter.DataWithMediaType d : early) {
                raw.append(String.valueOf(d.getData()));
            }
            String serialized = raw.toString();
            assertTrue(serialized.contains(":") && serialized.contains("connected"),
                    "首帧握手应为 SSE 注释帧（含 ':' 注释），实际=" + serialized);
            assertFalse(serialized.contains("event:"),
                    "首帧握手禁止包含 event: 字段，避免触发前端具名 message 事件监听器或触发 JSON.parse 业务处理，实际=" + serialized);
            // 后续业务推送与断开清理仍然正常
            assertTrue(sse.sendMessageToClient(clientId, "message", java.util.Map.of("id", 101, "title", "test")));
        } finally {
            sse.removeConnection(clientId);
        }
        @SuppressWarnings("unchecked")
        java.util.concurrent.ConcurrentHashMap<String, org.springframework.web.servlet.mvc.method.annotation.SseEmitter> remaining =
                (java.util.concurrent.ConcurrentHashMap<String, org.springframework.web.servlet.mvc.method.annotation.SseEmitter>)
                        ReflectionTestUtils.getField(sse, "clientEmitters");
        assertNotNull(remaining);
        assertFalse(remaining.containsKey(clientId), "连接关闭后必须从活跃 emitter 表中移除");
    }

    private static org.springframework.boot.web.servlet.FilterRegistrationBean<?> findJwtOuterRegistrationDisabled() throws Exception {
        com.aierp.security.SecurityConfig config = new com.aierp.security.SecurityConfig();
        for (Method m : com.aierp.security.SecurityConfig.class.getDeclaredMethods()) {
            if (m.getAnnotation(org.springframework.context.annotation.Bean.class) == null) continue;
            if (!org.springframework.boot.web.servlet.FilterRegistrationBean.class.isAssignableFrom(m.getReturnType())) continue;
            for (Class<?> pt : m.getParameterTypes()) {
                if (pt.isAssignableFrom(JwtAuthenticationTokenFilter.class)) {
                    Object r = m.invoke(config, new JwtAuthenticationTokenFilter());
                    return (org.springframework.boot.web.servlet.FilterRegistrationBean<?>) r;
                }
            }
        }
        return null;
    }

    private static String describeFilters(List<jakarta.servlet.Filter> filters) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < filters.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(filters.get(i).getClass().getSimpleName());
        }
        return sb.append("]").toString();
    }

    private static jakarta.servlet.FilterChain buildChain(java.util.List<jakarta.servlet.Filter> filters, int index, jakarta.servlet.FilterChain terminal) {
        if (index >= filters.size()) return terminal;
        return (req, res) -> filters.get(index).doFilter((jakarta.servlet.ServletRequest) req, (jakarta.servlet.ServletResponse) res, buildChain(filters, index + 1, terminal));
    }

}
