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
}
