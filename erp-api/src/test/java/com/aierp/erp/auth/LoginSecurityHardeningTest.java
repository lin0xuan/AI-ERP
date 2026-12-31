package com.aierp.erp.auth;

import com.aierp.common.AjaxResult;
import com.aierp.common.ServiceException;
import com.aierp.common.config.RedisCache;
import com.aierp.common.constant.CacheConstants;
import com.aierp.common.exception.CaptchaException;
import com.aierp.common.exception.UserException;
import com.aierp.common.utils.MessageUtils;
import com.aierp.erp.controller.sys.SysLoginController;
import com.aierp.model.LoginBody;
import com.aierp.model.entity.SysConfig;
import com.aierp.model.entity.SysUser;
import com.aierp.security.LoginUser;
import com.aierp.security.TokenService;
import com.aierp.security.UserDetailsServiceImpl;
import com.aierp.security.UserPasswordNotMatchException;
import com.aierp.security.service.SysLoginService;
import com.aierp.service.ISysUserService;
import com.aierp.service.SysConfigService;
import com.aierp.service.SysPermissionService;
import com.aierp.service.impl.SysConfigServiceImpl;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * M-01 / L-03 登录与认证安全加固回归：统一对外文案、消息资源兜底、防爆破锁定、验证码一次性消费、
 * 登录日志不阻断登录、IP 黑名单、Controller 层不透传内部异常原文、验证码默认开启。
 */
class LoginSecurityHardeningTest {

    private static final String UNIFORM_MSG = "用户不存在或密码错误";

    private static void setFieldSafe(Object target, String field, Object value) {
        try {
            ReflectionTestUtils.setField(target, field, value);
        } catch (IllegalArgumentException e) {
            fail("缺少预期字段 " + target.getClass().getSimpleName() + "." + field + "（M-01 未实现）");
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

    @Test
    void messageUtilsAndBaseExceptionNeverLeakRawMessageKeys() throws Exception {
        try (var in = getClass().getResourceAsStream("/messages.properties")) {
            assertNotNull(in, "必须提供 messages.properties 中文消息资源，避免 MissingResourceException");
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(text.contains("user.not.exists"), "messages.properties 必须包含 user.not.exists");
            assertTrue(text.contains("user.jcaptcha.error"), "messages.properties 必须包含 user.jcaptcha.error");
        }
        assertEquals(UNIFORM_MSG, MessageUtils.message("user.not.exists"), "MessageUtils 在无 Spring 容器时也必须通过资源包解析出中文，而不是返回 key 原文");
        assertEquals("验证码错误", MessageUtils.message("user.jcaptcha.error"), "验证码错误必须能独立兜底解析为中文");
        assertEquals("兜底默认文案", MessageUtils.message("missing.unknown.key.123", "兜底默认文案"),
                "未知 key 应返回调用方指定的 defaultMessage，而不是 key 字符串");

        UserException unknownCode = new UserException("missing.code.456", null, "业务校验未通过");
        assertEquals("业务校验未通过", unknownCode.getMessage(), "BaseException.getMessage 在资源包找不到 key 时必须回退 defaultMessage");
        UserException nullMessage = new UserException("missing.code.789", null, null);
        assertNotNull(nullMessage.getMessage(), "defaultMessage 为 null 时异常 message 也不应为 null");
        assertFalse(nullMessage.getMessage().startsWith("missing.code"), "异常 message 绝不能直接等于 i18n key");

        assertEquals(UNIFORM_MSG, new UserPasswordNotMatchException().getMessage(), "密码错误默认文案必须统一为防枚举话术");
    }

    @Test
    void loginPreCheckUsesUniformMessageAndAllowsPasswordsLongerThanTwentyChars() throws Exception {
        SysLoginService service = new SysLoginService();
        SysConfigService configService = mock(SysConfigService.class);
        when(configService.selectCaptchaEnabled()).thenReturn(false);
        setFieldSafe(service, "configService", configService);
        setFieldSafe(service, "redisCache", mock(RedisCache.class));

        service.loginPreCheck("admin", "a".repeat(25));
        service.loginPreCheck("a".repeat(40), "goodpassword");

        for (String[] pair : new String[][]{{"", "pass123"}, {null, "pass123"}, {"admin", ""}, {"admin", null}}) {
            Exception ex = assertThrows(Exception.class, () -> service.loginPreCheck(pair[0], pair[1]),
                    "空用户名或空密码必须拒绝");
            assertEquals(UNIFORM_MSG, ex.getMessage(), "空输入不得以‘用户不存在’或 key 区分账号是否存在: " + ex.getMessage());
        }

        Exception longPw = assertThrows(Exception.class, () -> service.loginPreCheck("admin", "x".repeat(200)));
        assertEquals(UNIFORM_MSG, longPw.getMessage(), "超长密码（>128 位 DoS 边界）拒绝时也应返回统一文案");

        String src = Files.readString(Path.of(System.getProperty("user.dir")).resolve("..").resolve("security/src/main/java/com/aierp/security/service/SysLoginService.java").normalize(), StandardCharsets.UTF_8);
        assertFalse(src.contains("new UserNotExistsException("), "SysLoginService 禁止抛出 UserNotExistsException 暴露账号不存在");
    }

    @Test
    void userDetailsServiceReturnsIdenticalMessageForMissingDeletedAndDisabledUsers() {
        ISysUserService userService = mock(ISysUserService.class);
        SysPermissionService permissionService = mock(SysPermissionService.class);
        when(permissionService.getMenuPermission(any())).thenReturn(Set.of("a:b:c"));
        UserDetailsServiceImpl uds = new UserDetailsServiceImpl();
        ReflectionTestUtils.setField(uds, "userService", userService);
        ReflectionTestUtils.setField(uds, "permissionService", permissionService);

        SysUser deleted = new SysUser();
        deleted.setUserId(2L);
        deleted.setStatus("0");
        deleted.setDelFlag("2");
        SysUser disabled = new SysUser();
        disabled.setUserId(3L);
        disabled.setStatus("1");
        disabled.setDelFlag("0");
        SysUser normal = new SysUser();
        normal.setUserId(4L);
        normal.setUserName("okuser");
        normal.setStatus("0");
        normal.setDelFlag("0");

        when(userService.selectUserByUserName("missing")).thenReturn(null);
        when(userService.selectUserByUserName("deleted")).thenReturn(deleted);
        when(userService.selectUserByUserName("disabled")).thenReturn(disabled);
        when(userService.selectUserByUserName("okuser")).thenReturn(normal);

        List<String> messages = new ArrayList<>();
        for (String name : List.of("missing", "deleted", "disabled")) {
            RuntimeException ex = assertThrows(RuntimeException.class, () -> uds.loadUserByUsername(name));
            String msg = ex.getMessage();
            assertNotNull(msg, name + " 异常 message 不能为 null（不能返回 raw key 或 NPE）");
            assertFalse(msg.contains("user.") && !msg.contains("用户"), name + " 不能抛出 message key: " + msg);
            messages.add(msg);
        }
        assertEquals(List.of(UNIFORM_MSG, UNIFORM_MSG, UNIFORM_MSG), messages, "不存在/已删除/已停用账号对外文案必须完全一致");
        assertEquals("okuser", uds.loadUserByUsername("okuser").getUsername(), "正常账号应正常返回 LoginUser");
    }

    @Test
    void validateCaptchaRejectsBlankCodeWithoutNpeAndConsumesCaptchaOnce() throws Exception {
        SysLoginService service = new SysLoginService();
        SysConfigService configService = mock(SysConfigService.class);
        RedisCache redisCache = mock(RedisCache.class);
        when(configService.selectCaptchaEnabled()).thenReturn(true);
        when(redisCache.getCacheObject("captcha_codes:u-1")).thenReturn("AbC4");
        setFieldSafe(service, "configService", configService);
        setFieldSafe(service, "redisCache", redisCache);

        assertThrows(CaptchaException.class, () -> service.validateCaptcha("admin", null, "u-1"), "code 为 null 不能抛 NPE");
        assertThrows(CaptchaException.class, () -> service.validateCaptcha("admin", "   ", "u-1"), "code 为空白不能通过校验");
        service.validateCaptcha("admin", "abc4", "u-1");

        verify(redisCache, times(3)).deleteObject("captcha_codes:u-1");

        when(redisCache.getCacheObject("captcha_codes:expired")).thenReturn(null);
        Exception ex = assertThrows(Exception.class, () -> service.validateCaptcha("admin", "1234", "expired"));
        assertNotNull(ex.getMessage());
        assertFalse(ex.getMessage().startsWith("user."), "过期提示必须翻译为中文，不能是 user.jcaptcha.expire");
    }

    private record LoginHarness(SysLoginService service, AuthenticationManager authManager,
                                FakeStringRedisTemplate redis, Object mapperMock) {}

    private LoginHarness newLoginHarness(boolean captchaEnabled) throws Exception {
        FakeStringRedisTemplate redis = new FakeStringRedisTemplate();
        Class<?> guardCls = Class.forName("com.aierp.security.service.LoginAttemptGuard");
        Object guard = guardCls.getConstructor(org.springframework.data.redis.core.StringRedisTemplate.class).newInstance(redis);

        Class<?> mapperIface = Class.forName("com.aierp.mapper.SysLogininforMapper");
        Object mapperMock = mock(mapperIface);
        Class<?> recorderCls = Class.forName("com.aierp.security.service.LoginLogRecorder");
        Object recorder = recorderCls.getConstructor(mapperIface).newInstance(mapperMock);

        SysLoginService service = new SysLoginService();
        AuthenticationManager authManager = mock(AuthenticationManager.class);
        RedisCache redisCache = mock(RedisCache.class);
        SysConfigService configService = mock(SysConfigService.class);
        com.aierp.mapper.SysConfigMapper cfgMapper = mock(com.aierp.mapper.SysConfigMapper.class);
        ISysUserService userService = mock(ISysUserService.class);
        TokenService tokenService = mock(TokenService.class);
        when(configService.selectCaptchaEnabled()).thenReturn(captchaEnabled);
        when(tokenService.createToken(any())).thenReturn("test-token-xyz");

        setFieldSafe(service, "authenticationManager", authManager);
        setFieldSafe(service, "tokenService", tokenService);
        setFieldSafe(service, "redisCache", redisCache);
        setFieldSafe(service, "configService", configService);
        setFieldSafe(service, "configMapper", cfgMapper);
        setFieldSafe(service, "userService", userService);
        setFieldSafe(service, "loginAttemptGuard", guard);
        setFieldSafe(service, "loginLogRecorder", recorder);
        return new LoginHarness(service, authManager, redis, mapperMock);
    }

    private static List<String> loginLogStatuses(Object mapperMock) {
        List<String> rows = new ArrayList<>();
        for (var inv : mockingDetails(mapperMock).getInvocations()) {
            if (!inv.getMethod().getName().equals("insert") || inv.getArguments().length != 1) continue;
            Object entity = inv.getArguments()[0];
            try {
                Object status = entity.getClass().getMethod("getStatus").invoke(entity);
                Object msg = entity.getClass().getMethod("getMsg").invoke(entity);
                rows.add(status + ":" + msg);
            } catch (Exception e) {
                rows.add("ERR:" + e);
            }
        }
        return rows;
    }

    @Test
    void loginLocksAfterFiveFailuresPreventsSixthGuessClearsOnSuccessAndRecordsAudit() throws Exception {
        LoginHarness h = newLoginHarness(false);
        doThrow(new BadCredentialsException("bad password")).when(h.authManager()).authenticate(any());

        List<String> firstFourMessages = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Exception ex = assertThrows(Exception.class, () -> h.service().login("admin", "wrong-pass", "", ""));
            firstFourMessages.add(ex.getMessage());
        }
        assertEquals(List.of(UNIFORM_MSG, UNIFORM_MSG, UNIFORM_MSG, UNIFORM_MSG), firstFourMessages,
                "前 4 次密码错误统一返回模糊话术，不泄露内部异常");

        Exception fifth = assertThrows(Exception.class, () -> h.service().login("admin", "wrong-pass", "", ""));
        assertNotNull(fifth.getMessage());
        assertTrue(fifth.getMessage().contains("分钟"), "第 5 次失败应提示锁定时间窗口: " + fifth.getMessage());
        clearInvocations(h.authManager());

        Exception sixth = assertThrows(Exception.class, () -> h.service().login("admin", "wrong-pass", "", ""));
        assertEquals(fifth.getMessage(), sixth.getMessage(), "锁定窗口内重复尝试仍返回锁定提示");
        verifyNoInteractions(h.authManager()); // 锁定期内不再调用认证管理器，真正阻断口令猜测

        List<String> logs = loginLogStatuses(h.mapperMock());
        assertTrue(logs.size() >= 5, "每次登录失败均应持久化 sys_logininfor 审计记录，实际: " + logs.size());
        assertTrue(logs.stream().allMatch(r -> r.startsWith("1:")), "失败记录 status 必须为 '1': " + logs);

        // 验证不存在用户与存在用户在认证失败阶段走完全相同的锁定路径
        LoginHarness h2 = newLoginHarness(false);
        doThrow(new BadCredentialsException("bad password")).when(h2.authManager()).authenticate(any());
        for (int i = 0; i < 5; i++) {
            Exception ex = assertThrows(Exception.class, () -> h2.service().login("ghost_user_999", "wrong-pass", "", ""));
            assertNotNull(ex.getMessage());
        }
        assertTrue(h2.redis.opsForValue().get(CacheConstants.PWD_ERR_CNT_KEY + "ghost_user_999") != null
                || h2.redis.getExpire(CacheConstants.PWD_ERR_CNT_KEY + "ghost_user_999", java.util.concurrent.TimeUnit.SECONDS) > 0, "不存在的用户名同样计数锁定，杜绝时间差枚举");

        // 验证成功后清零计数器并写成功日志、颁发 Token
        LoginHarness h3 = newLoginHarness(false);
        LoginUser lu = new LoginUser(7L, 3L, new SysUser(), Set.of("sys:user:query"));
        when(h3.authManager().authenticate(any()))
                .thenThrow(new BadCredentialsException("bad"))
                .thenReturn(new UsernamePasswordAuthenticationToken(lu, null, lu.getAuthorities()));
        assertThrows(Exception.class, () -> h3.service().login("admin", "bad", "", ""));
        assertEquals(1, Long.parseLong(h3.redis.opsForValue().get(CacheConstants.PWD_ERR_CNT_KEY + "admin")));
        String token = h3.service().login("admin", "right-pass", "", "");
        assertEquals("test-token-xyz", token);
        assertNull(h3.redis.opsForValue().get(CacheConstants.PWD_ERR_CNT_KEY + "admin"), "登录成功后必须清除失败计数器");
        assertTrue(loginLogStatuses(h3.mapperMock()).stream().anyMatch(r -> r.startsWith("0:")), "登录成功必须写 status='0' 日志");

        // 登录日志 mapper 抛错时，绝不能阻断正常登录或抛出异常
        LoginHarness h4 = newLoginHarness(false);
        when(h4.authManager().authenticate(any())).thenReturn(new UsernamePasswordAuthenticationToken(lu, null, lu.getAuthorities()));
        com.baomidou.mybatisplus.core.mapper.BaseMapper rawMapper = (com.baomidou.mybatisplus.core.mapper.BaseMapper) h4.mapperMock();
        doThrow(new RuntimeException("sys_logininfor table missing")).when(rawMapper).insert(any());
        assertEquals("test-token-xyz", h4.service().login("admin", "right-pass", "", ""), "审计日志写库失败绝不能阻断正常登录");
    }

    @Test
    void ipBlacklistAndCaptchaFailuresShortCircuitAuthenticationAndRecordAudit() throws Exception {
        LoginHarness h = newLoginHarness(true);
        com.aierp.mapper.SysConfigMapper cfg = (com.aierp.mapper.SysConfigMapper) ReflectionTestUtils.getField(h.service(), "configMapper");
        // 本用例两次 login 都在进入 maxRetry 读取前被 IP 黑名单或验证码短路，因此 configMapper 仅查询黑名单配置
        SysConfig blackCfg = new SysConfig();
        blackCfg.setConfigValue("10.77.66.55");
        when(cfg.selectList(org.mockito.ArgumentMatchers.<com.baomidou.mybatisplus.core.conditions.Wrapper<SysConfig>>any())).thenReturn(List.of(blackCfg));

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/sys-api/login");
        req.setRemoteAddr("10.77.66.55");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
        String cfgBlack = ReflectionTestUtils.invokeMethod(h.service(), "readConfigValue", "sys.login.blackIPList", "");
        Object curIpObj = ReflectionTestUtils.invokeMethod(h.service(), "currentIp");
        assertEquals("10.77.66.55", cfgBlack, "readConfigValue 必须能读取 sys.login.blackIPList 配置值");
        assertEquals("10.77.66.55", curIpObj, "currentIp 必须解析出请求来源 IP");
        try {
            Exception ex = assertThrows(Exception.class, () -> h.service().login("admin", "pass", "1", "u1"));
            assertNotNull(ex.getMessage());
            assertFalse(ex.getMessage().equals(UNIFORM_MSG), "IP 黑名单拦截应返回明确安全提示");
            verifyNoInteractions(h.authManager());
            assertTrue(loginLogStatuses(h.mapperMock()).stream().anyMatch(r -> r.startsWith("1:")), "IP 黑名单拦截必须写失败日志: ex=" + ex.getClass().getName() + "/" + ex.getMessage() + ", logs=" + loginLogStatuses(h.mapperMock()) + ", invCount=" + mockingDetails(h.mapperMock()).getInvocations().size());

            // 移出黑名单 IP 后，验证码错误同样写失败日志且不进入密码认证
            req.setRemoteAddr("10.77.66.99");
            RedisCache rc = (RedisCache) ReflectionTestUtils.getField(h.service(), "redisCache");
            when(rc.getCacheObject(anyString())).thenReturn("8888");
            int before = loginLogStatuses(h.mapperMock()).size();
            assertThrows(CaptchaException.class, () -> h.service().login("admin", "pass", "0000", "u2"));
            assertTrue(loginLogStatuses(h.mapperMock()).size() > before, "验证码错误必须写入失败登录日志");
            verifyNoInteractions(h.authManager());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void loginControllerMapsBusinessExceptionToSafeMessageAndUnknownExceptionWithoutStackAndConfigDefaultsOn() {
        SysLoginController controller = new SysLoginController();
        SysLoginService ls = mock(SysLoginService.class);
        ReflectionTestUtils.setField(controller, "loginService", ls);
        LoginBody body = new LoginBody();
        body.setUsername("admin");
        body.setPassword("pass");
        body.setCode("1234");
        body.setUuid("u");

        doThrow(new UserPasswordNotMatchException()).when(ls).login(any(), any(), any(), any());
        AjaxResult r1 = controller.login(body);
        assertNotEquals(200, ((Number) r1.get("code")).intValue());
        assertEquals(UNIFORM_MSG, r1.get("msg"));

        doThrow(new IllegalStateException("SQLSyntaxErrorException: SELECT secret_token FROM sys_config")).when(ls).login(any(), any(), any(), any());
        AjaxResult r2 = controller.login(body);
        assertNotEquals(200, ((Number) r2.get("code")).intValue());
        String msg2 = String.valueOf(r2.get("msg"));
        assertFalse(msg2.contains("SQL") || msg2.contains("secret_token") || msg2.contains("Exception"),
                "未预期异常原文绝不能透传给前端: " + msg2);

        // 验证码开关：缺行/null 默认开启 true，" true " 开启，"false" 关闭
        assertCaptchaEnabled(null, false, true);
        assertCaptchaEnabled(null, true, true);
        assertCaptchaEnabled(" true ", true, true);
        assertCaptchaEnabled("false", true, false);
    }

    private static void assertCaptchaEnabled(String value, boolean present, boolean expect) {
        com.aierp.mapper.SysConfigMapper mapper = mock(com.aierp.mapper.SysConfigMapper.class);
        List<SysConfig> rows = new ArrayList<>();
        if (present) {
            SysConfig c = new SysConfig();
            c.setConfigValue(value);
            rows.add(c);
        }
        when(mapper.selectList(org.mockito.ArgumentMatchers.<com.baomidou.mybatisplus.core.conditions.Wrapper<SysConfig>>any())).thenReturn(rows);
        SysConfigServiceImpl impl = new SysConfigServiceImpl(mapper);
        assertEquals(expect, impl.selectCaptchaEnabled(),
                "selectCaptchaEnabled 默认值/解析与预期不一致: present=" + present + ", value=" + value);
    }
}
