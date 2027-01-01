package com.aierp.erp.web;

import com.aierp.common.AjaxResult;
import com.aierp.common.BusinessConflictException;
import com.aierp.common.ResultVoEnum;
import com.aierp.common.ServiceException;
import com.aierp.erp.operations.OperationsController;
import com.aierp.erp.operations.OperationsService;
import com.aierp.enums.HttpStatus;
import com.aierp.security.AuthenticationExceptionHandler;
import com.aierp.security.AccessDeniedExceptionHandler;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * L-03 / L-06 全局异常脱敏与业务码体系一致性回归。
 */
class GlobalExceptionAndBusinessCodeTest {

    public static class Payload {
        @NotBlank(message = "名称不能为空")
        private String name;
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
    }

    @RestController
    @RequestMapping("/test-l03")
    public static class ThrowingController {
        @org.springframework.security.access.prepost.PreAuthorize("@ss.hasPermi('goods:goods:list')")
        @PostMapping("/valid")
        public AjaxResult valid(@Valid @RequestBody Payload body) { return AjaxResult.success(body.getName()); }

        @org.springframework.security.access.prepost.PreAuthorize("@ss.hasPermi('goods:goods:list')")
        @GetMapping("/type")
        public AjaxResult type(@RequestParam("id") Integer id) { return AjaxResult.success(id); }

        @org.springframework.security.access.prepost.PreAuthorize("@ss.hasPermi('goods:goods:list')")
        @GetMapping("/missing")
        public AjaxResult missing(@RequestParam("requiredName") String requiredName) { return AjaxResult.success(requiredName); }

        @org.springframework.security.access.prepost.PreAuthorize("@ss.hasPermi('goods:goods:list')")
        @GetMapping("/illegal-arg")
        public AjaxResult illegalArg() { throw new IllegalArgumentException("分页页码必须大于 0"); }

        @org.springframework.security.access.prepost.PreAuthorize("@ss.hasPermi('goods:goods:list')")
        @GetMapping("/bad-type-msg")
        public AjaxResult badType() { throw new IllegalArgumentException("java.lang.NumberFormatException: For input string: \"abc\""); }

        @org.springframework.security.access.prepost.PreAuthorize("@ss.hasPermi('goods:goods:list')")
        @GetMapping("/service")
        public AjaxResult serviceErr() { throw new ServiceException("库存不足，无法出库"); }

        @org.springframework.security.access.prepost.PreAuthorize("@ss.hasPermi('goods:goods:list')")
        @GetMapping("/dup-key")
        public AjaxResult dupKey() { throw new DuplicateKeyException("Duplicate entry '100' for key 'uk_order_no' /* SQL stack */"); }

        @org.springframework.security.access.prepost.PreAuthorize("@ss.hasPermi('goods:goods:list')")
        @GetMapping("/integrity")
        public AjaxResult integrity() { throw new DataIntegrityViolationException("Cannot add or update a child row: a foreign key constraint fails (SQL: insert into ...)"); }

        @org.springframework.security.access.prepost.PreAuthorize("@ss.hasPermi('goods:goods:list')")
        @GetMapping("/unknown")
        public AjaxResult unknown() { throw new RuntimeException("SQLSyntaxErrorException: SELECT password FROM sys_user WHERE 1=1 -- com.aierp.internal"); }

        @org.springframework.security.access.prepost.PreAuthorize("@ss.hasPermi('goods:goods:list')")
        @GetMapping("/access-denied")
        public AjaxResult accessDenied() { throw new AccessDeniedException("internal permission check failed"); }

        @org.springframework.security.access.prepost.PreAuthorize("@ss.hasPermi('goods:goods:list')")
        @GetMapping("/unauthenticated")
        public AjaxResult unauthenticated() { throw new org.springframework.security.authentication.BadCredentialsException("bad creds internal"); }
    }

    private MockMvc mvc(Object handler) throws Exception {
        Object advice = Class.forName("com.aierp.erp.config.GlobalExceptionHandler").getDeclaredConstructor().newInstance();
        tools.jackson.databind.json.JsonMapper.Builder builder = tools.jackson.databind.json.JsonMapper.builder().findAndAddModules();
        new com.aierp.erp.config.JacksonLocalDateTimeConfig().lenientLocalDateTimeCustomizer().customize(builder);
        tools.jackson.databind.json.JsonMapper mapper = builder.build();
        org.springframework.http.converter.json.JacksonJsonHttpMessageConverter converter =
                new org.springframework.http.converter.json.JacksonJsonHttpMessageConverter(mapper);
        return MockMvcBuilders.standaloneSetup(handler)
                .setControllerAdvice(advice)
                .setMessageConverters(converter)
                .build();
    }

    private static int bodyCode(String json) {
        try {
            com.alibaba.fastjson2.JSONObject obj = com.alibaba.fastjson2.JSON.parseObject(json);
            Object c = obj.get("code");
            return c == null ? -999 : Integer.parseInt(String.valueOf(c));
        } catch (Exception e) {
            return -999;
        }
    }

    private static String bodyMsg(String json) {
        com.alibaba.fastjson2.JSONObject obj = com.alibaba.fastjson2.JSON.parseObject(json);
        Object m = obj.get("msg");
        return m == null ? null : String.valueOf(m);
    }

    private static void assertCleanChineseMsg(String json) {
        String msg = bodyMsg(json);
        assertNotNull(msg, "响应必须包含中文 msg: " + json);
        String lower = msg.toLowerCase(Locale.ROOT);
        for (String bad : List.of("exception", "sql", "jdbc", "select ", "from ", "com.aierp", "caused by", "at org.", "\n\t")) {
            assertFalse(lower.contains(bad), "msg 泄露了内部细节关键字 '" + bad + "': " + msg);
        }
        assertFalse(msg.startsWith("user."), "msg 泄露了未翻译的 message key: " + msg);
        assertTrue(msg.chars().anyMatch(ch -> ch >= 0x4E00 && ch <= 0x9FFF), "msg 必须包含可读中文说明: " + msg);
    }

    @Test
    void globalAdviceMapsValidationTypeAndMethodErrorsToClean400And405WithChineseMessages() throws Exception {
        MockMvc mvc = mvc(new ThrowingController());
        MediaType jsonUtf8 = new MediaType("application", "json", StandardCharsets.UTF_8);

        MvcResult r1 = mvc.perform(post("/test-l03/valid").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
                .andReturn();
        assertEquals(400, r1.getResponse().getStatus(), "Bean Validation 失败必须返回 HTTP 400");
        assertNotEquals(200, bodyCode(r1.getResponse().getContentAsString(StandardCharsets.UTF_8)));
        assertCleanChineseMsg(r1.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertTrue(bodyMsg(r1.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("名称不能为空"), "字段校验提示应透传注解上的友好 message");

        MvcResult r2 = mvc.perform(get("/test-l03/type").param("id", "not-a-number")).andReturn();
        assertEquals(400, r2.getResponse().getStatus(), "参数类型不匹配必须返回 HTTP 400");
        assertNotEquals(200, bodyCode(r2.getResponse().getContentAsString(StandardCharsets.UTF_8)));
        assertCleanChineseMsg(r2.getResponse().getContentAsString(StandardCharsets.UTF_8));

        MvcResult r3 = mvc.perform(get("/test-l03/missing")).andReturn();
        assertEquals(400, r3.getResponse().getStatus(), "缺少必填参数必须返回 HTTP 400");
        assertNotEquals(200, bodyCode(r3.getResponse().getContentAsString(StandardCharsets.UTF_8)));
        assertCleanChineseMsg(r3.getResponse().getContentAsString(StandardCharsets.UTF_8));

        MvcResult r4 = mvc.perform(post("/test-l03/type")).andReturn();
        assertEquals(405, r4.getResponse().getStatus(), "HTTP 方法不支持必须返回 405");
        assertNotEquals(200, bodyCode(r4.getResponse().getContentAsString(StandardCharsets.UTF_8)));
        assertCleanChineseMsg(r4.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void globalAdviceSanitizesServiceSqlIntegrityAndUnknownExceptionsAndSetsTraceId() throws Exception {
        MockMvc mvc = mvc(new ThrowingController());

        MvcResult rSvc = mvc.perform(get("/test-l03/service")).andReturn();
        assertNotEquals(200, bodyCode(rSvc.getResponse().getContentAsString(StandardCharsets.UTF_8)));
        assertEquals("库存不足，无法出库", bodyMsg(rSvc.getResponse().getContentAsString(StandardCharsets.UTF_8)), "业务异常友好文案保留给前端");
        assertEquals(2001, bodyCode(rSvc.getResponse().getContentAsString(StandardCharsets.UTF_8)), "业务拒绝码统一为 2001（与 L3 并发压测及前端业务提示约定一致）");

        for (String path : List.of("/test-l03/dup-key", "/test-l03/integrity")) {
            MvcResult r = mvc.perform(get(path)).andReturn();
            assertNotEquals(200, bodyCode(r.getResponse().getContentAsString(StandardCharsets.UTF_8)), path + " 必须返回非 200 业务码");
            assertCleanChineseMsg(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
        }

        MvcResult rUnknown = mvc.perform(get("/test-l03/unknown")).andReturn();
        assertNotEquals(200, bodyCode(rUnknown.getResponse().getContentAsString(StandardCharsets.UTF_8)), "未知异常绝不能返回 code=200");
        assertCleanChineseMsg(rUnknown.getResponse().getContentAsString(StandardCharsets.UTF_8));
        String msg = bodyMsg(rUnknown.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertFalse(msg.contains("password") || msg.contains("sys_user") || msg.contains("SQLSyntax"), "未知异常泄露 SQL/表名: " + msg);
        String traceId = rUnknown.getResponse().getHeader("X-Trace-Id");
        assertNotNull(traceId, "未知异常必须返回 X-Trace-Id 响应头用于日志排查");
        assertTrue(msg.contains(traceId), "错误提示中应包含 traceId 流水号便于用户反馈定位: " + msg);

        MvcResult rArg = mvc.perform(get("/test-l03/illegal-arg")).andReturn();
        assertEquals(400, rArg.getResponse().getStatus());
        assertCleanChineseMsg(rArg.getResponse().getContentAsString(StandardCharsets.UTF_8));

        MvcResult rBadArg = mvc.perform(get("/test-l03/bad-type-msg")).andReturn();
        assertEquals(400, rBadArg.getResponse().getStatus());
        assertCleanChineseMsg(rBadArg.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void globalAdviceNeverInterceptsSecurityAccessDeniedOrAuthenticationExceptionsAndSecurityHandlersStillReturn401And403() throws Exception {
        Class<?> adviceCls = Class.forName("com.aierp.erp.config.GlobalExceptionHandler");
        for (Method m : adviceCls.getDeclaredMethods()) {
            ExceptionHandler ann = m.getAnnotation(ExceptionHandler.class);
            if (ann == null) continue;
            for (Class<? extends Throwable> handled : ann.value()) {
                assertFalse(AccessDeniedException.class.isAssignableFrom(handled),
                        "GlobalExceptionHandler 拦截 AccessDeniedException 会绕过 Security 403 契约！");
                assertFalse(AuthenticationException.class.isAssignableFrom(handled),
                        "GlobalExceptionHandler 拦截 AuthenticationException 会绕过 Security 401 契约！");
            }
        }

        // 没有 Spring Security Filter 链时：advice 不应捕获它们（异常原样向容器抛出，交由 ExceptionTranslationFilter 处理）
        MockMvc mvc = mvc(new ThrowingController());
        Throwable thrownDenied = assertThrows(Throwable.class, () -> mvc.perform(get("/test-l03/access-denied")));
        assertInstanceOf(AccessDeniedException.class, rootCause(thrownDenied),
                "AccessDeniedException 必须未被全局 @RestControllerAdvice 吞掉");

        Throwable thrownAuth = assertThrows(Throwable.class, () -> mvc.perform(get("/test-l03/unauthenticated")));
        assertInstanceOf(AuthenticationException.class, rootCause(thrownAuth),
                "AuthenticationException 必须未被全局 @RestControllerAdvice 吞掉");

        // 带 Security Filter 链模拟（直接调用项目 Task #5 实现的 Handler 证明 401/403 契约自洽）
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/erp-api/order/list");
        MockHttpServletResponse r401 = new MockHttpServletResponse();
        new AuthenticationExceptionHandler().commence(req, r401, new org.springframework.security.core.AuthenticationException("x") {});
        assertEquals(401, r401.getStatus());
        assertEquals(401, bodyCode(r401.getContentAsString(StandardCharsets.UTF_8)));

        MockHttpServletResponse r403 = new MockHttpServletResponse();
        new AccessDeniedExceptionHandler().handle(req, r403, new AccessDeniedException("x"));
        assertEquals(403, r403.getStatus());
        assertEquals(403, bodyCode(r403.getContentAsString(StandardCharsets.UTF_8)));
    }

    private static Throwable rootCause(Throwable t) {
        Throwable cur = t;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        while (cur != null && seen.add(cur)) {
            Throwable next = cur.getCause();
            if (next == null) break;
            cur = next;
        }
        return cur == null ? t : cur;
    }

    @Test
    void resultVoEnumCodesAreAllUniqueAndAjaxResultIsConsistentWithIsError() throws Exception {
        Set<Integer> seen = new HashSet<>();
        for (ResultVoEnum e : ResultVoEnum.values()) {
            assertTrue(seen.add(e.getIndex()), "ResultVoEnum 业务码冲突重复: " + e.name() + "=" + e.getIndex());
            Method getCode = ResultVoEnum.class.getMethod("getCode");
            assertEquals(e.getIndex(), ((Number) getCode.invoke(e)).intValue(), "getCode() 应与 getIndex() 返回同一编码");
        }
        // 1401 保留为前端已绑定的“平台/店铺授权过期”语义
        assertEquals(1401, ResultVoEnum.UNAUTHORIZED.getIndex(), "1401 平台授权过期业务码保持不变，避免破坏前端重授权守卫");
        assertEquals(2001, ResultVoEnum.API_FAIL.getIndex(), "2001 统一业务拒绝码保持不变，兼容 L3 并发压测契约");
        assertEquals(ResultVoEnum.ParamsError.getIndex(), HttpStatus.PARAMS_ERROR,
                "HTTP/参数状态常量 PARAMS_ERROR 必须与 ResultVoEnum.ParamsError 对齐，不得 1001/1505 混用");
        assertNotEquals(200, ResultVoEnum.TokenFail.getIndex());
        assertNotEquals(401, ResultVoEnum.UNAUTHORIZED.getIndex(), "ResultVoEnum 内不得混入 HTTP 401 导致前端把业务码 401 当 HTTP 状态");

        assertTrue(AjaxResult.error("库存不足").isError(), "error(msg) 非 200 码时 isError() 必须为 true");
        assertTrue(AjaxResult.paramError("缺少参数").isError(), "paramError 时 isError() 必须为 true");
        assertTrue(AjaxResult.error(500, "内部错误").isError());
        assertFalse(AjaxResult.success("ok").isError(), "success 时 isError() 必须为 false");

        for (AjaxResult a : List.of(AjaxResult.success(), AjaxResult.error("失败"), AjaxResult.paramError("参数错"))) {
            assertTrue(a.containsKey("code") && a.containsKey("msg") && a.containsKey("data"),
                    "AjaxResult 三种 Map 键 code/msg/data 结构必须统一存在");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void operationsLocalExceptionHandlersDoNotSwallow403Into200OrEchoRawException() throws Exception {
        OperationsController controller = new OperationsController(mock(OperationsService.class));

        Object deniedOut = controller.getClass().getMethod("denied", AccessDeniedException.class)
                .invoke(controller, new AccessDeniedException("internal acl expression denied for /foo"));
        assertInstanceOf(ResponseEntity.class, deniedOut, "OperationsController.denied 必须返回带 HTTP 状态的 ResponseEntity");
        ResponseEntity<Object> deniedEntity = (ResponseEntity<Object>) deniedOut;
        assertEquals(403, deniedEntity.getStatusCode().value(), "权限拒绝必须返回 HTTP 403，不能吞成 HTTP 200");
        assertInstanceOf(AjaxResult.class, deniedEntity.getBody());
        assertEquals(403, ((Number) ((AjaxResult) deniedEntity.getBody()).get("code")).intValue(), "403 响应体 code 必须为 403");

        Object invalidOut = controller.getClass().getMethod("invalid", IllegalArgumentException.class)
                .invoke(controller, new IllegalArgumentException("SQLSyntaxErrorException: SELECT password FROM sys_user"));
        ResponseEntity<Object> invalidEntity = (ResponseEntity<Object>) invalidOut;
        assertEquals(400, invalidEntity.getStatusCode().value(), "参数错误必须返回 HTTP 400");
        AjaxResult body = (AjaxResult) invalidEntity.getBody();
        assertNotEquals(200, ((Number) body.get("code")).intValue());
        String msg = String.valueOf(body.get("msg"));
        assertFalse(msg.toLowerCase(Locale.ROOT).contains("sql") || msg.contains("sys_user"), "不能回显 SQL/异常原文: " + msg);
    }

    @Test
    @SuppressWarnings("unchecked")
    void operationsBusinessConflictMapsToHttp200Code2001WhilePlainIllegalArgumentStaysHttp400() throws Exception {
        OperationsController controller = new OperationsController(mock(OperationsService.class));
        org.springframework.web.method.annotation.ExceptionHandlerMethodResolver resolver =
                new org.springframework.web.method.annotation.ExceptionHandlerMethodResolver(OperationsController.class);

        BusinessConflictException biz = new BusinessConflictException("单据已变化，请刷新后重试");
        Method bizMethod = resolver.resolveMethodByThrowable(biz);
        assertNotNull(bizMethod, "必须能为 BusinessConflictException 找到 @ExceptionHandler 方法");
        assertNotEquals("invalid", bizMethod.getName(), "业务状态冲突不得落入参数错误 invalid(IllegalArgumentException) 处理器");
        Object bizOut = bizMethod.invoke(controller, biz);
        assertInstanceOf(ResponseEntity.class, bizOut);
        ResponseEntity<Object> bizEntity = (ResponseEntity<Object>) bizOut;
        assertEquals(200, bizEntity.getStatusCode().value(), "并发乐观锁/库存不足等业务冲突按契约返回 HTTP 200 + code=2001");
        assertInstanceOf(AjaxResult.class, bizEntity.getBody());
        AjaxResult bizBody = (AjaxResult) bizEntity.getBody();
        assertEquals(ResultVoEnum.API_FAIL.getIndex(), ((Number) bizBody.get("code")).intValue(), "业务拒绝码必须为 API_FAIL=2001");
        assertEquals("单据已变化，请刷新后重试", bizBody.get("msg"), "业务冲突友好提示文案必须保留");

        BusinessConflictException stockBiz = new BusinessConflictException("可用库存不足、解锁超量或数量超限");
        Method stockMethod = resolver.resolveMethodByThrowable(stockBiz);
        Object stockOut = stockMethod.invoke(controller, stockBiz);
        ResponseEntity<Object> stockEntity = (ResponseEntity<Object>) stockOut;
        assertEquals(200, stockEntity.getStatusCode().value());
        assertEquals(ResultVoEnum.API_FAIL.getIndex(), ((Number) ((AjaxResult) stockEntity.getBody()).get("code")).intValue());

        Method argMethod = resolver.resolveMethodByThrowable(new IllegalArgumentException("分页页码必须大于 0"));
        assertEquals("invalid", argMethod.getName(), "普通 IllegalArgumentException 参数错误仍由 invalid 处理");
        Object argOut = argMethod.invoke(controller, new IllegalArgumentException("分页页码必须大于 0"));
        ResponseEntity<Object> argEntity = (ResponseEntity<Object>) argOut;
        assertEquals(400, argEntity.getStatusCode().value(), "参数格式错误仍必须返回 HTTP 400（BUG-104 契约不回退）");
        assertEquals(400, ((Number) ((AjaxResult) argEntity.getBody()).get("code")).intValue());
    }

    @Test
    void printStackTraceAndDebugMenusJsonAreCleanedAndI18nNotReturnedAsRawKey() throws Exception {
        Path repo = Path.of(System.getProperty("user.dir")).resolve("..").normalize();
        assertFalse(Files.exists(repo.resolve("menus.json")), "零引用的根目录调试导出文件 menus.json 必须删除");
        String gitignore = Files.readString(repo.resolve(".gitignore"), StandardCharsets.UTF_8);
        assertTrue(gitignore.contains("menus.json"), ".gitignore 必须忽略根目录 menus.json 防止再次误提交");

        List<String> rels = List.of(
                "security/src/main/java/com/aierp/security/TokenService.java",
                "security/src/main/java/com/aierp/security/service/SysLoginService.java",
                "erp-api/src/main/java/com/aierp/erp/controller/sys/CaptchaController.java",
                "erp-api/src/main/java/com/aierp/erp/controller/sys/SysLoginController.java",
                "erp-api/src/main/java/com/aierp/erp/controller/oms/pdd/PddOAuthController.java",
                "common/src/main/java/com/aierp/common/utils/ServletUtils.java"
        );
        for (String rel : rels) {
            String text = Files.readString(repo.resolve(rel), StandardCharsets.UTF_8);
            assertFalse(text.contains("printStackTrace("), rel + " 禁止 printStackTrace()");
        }
        String captcha = Files.readString(repo.resolve(rels.get(2)), StandardCharsets.UTF_8);
        assertFalse(captcha.contains("AjaxResult.error(e.getMessage())"), "CaptchaController 禁止把 e.getMessage() 回传前端");
        String loginCtrl = Files.readString(repo.resolve(rels.get(3)), StandardCharsets.UTF_8);
        assertFalse(loginCtrl.contains("AjaxResult.error(500,e.getMessage())") || loginCtrl.contains("AjaxResult.error(500, e.getMessage())"),
                "SysLoginController 禁止把未知异常 e.getMessage() 原样回传前端");
        String pdd = Files.readString(repo.resolve(rels.get(4)), StandardCharsets.UTF_8);
        assertFalse(pdd.contains("sendJsonResponse(response, 500, e.getMessage())"),
                "PddOAuthController 禁止把内部异常原文通过 OAuth 回调页返回");
    }
}
