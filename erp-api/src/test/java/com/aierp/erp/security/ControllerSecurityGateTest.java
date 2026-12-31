package com.aierp.erp.security;

import com.aierp.security.SecurityWhitelist;
import com.aierp.security.annotation.AuthenticatedOnly;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * H-03 防复发门禁：
 * 1. 每个 Controller Mapping 端点必须有 @PreAuthorize、合规的 @AuthenticatedOnly(reason)、经核实的方法内权限守卫，或命中精确 (HTTP 方法, 路径) 匿名白名单；
 * 2. 非 GET 写接口除本人自助写显式白名单（10 个）和方法内权限守卫外一律强制 @PreAuthorize；
 * 3. 所有 @PreAuthorize 与前端 v-hasPermi 引用的权限码必须是迁移后 sys_menu.perms 集合的子集（权限树可授权）；
 * 4. A 组 9 个与 B 组 6 个高风险 Controller 的每一个端点都必须显式 @PreAuthorize，严禁用 @AuthenticatedOnly 放水。
 */
class ControllerSecurityGateTest {

    private static final List<String> BASE_19_PERMS = List.of(
            "ai:analysis:list", "ai:config:list", "data:center:manage", "data:center:read",
            "erp:operations:approve", "erp:operations:finance", "erp:operations:post", "erp:operations:read",
            "erp:operations:write", "insight:brief:generate", "insight:brief:read", "insight:decision:manage",
            "insight:decision:read", "report:stock:list", "system:config:add", "system:config:edit",
            "system:config:list", "system:config:query", "system:config:remove");

    /** 仅本人数据或图片上传的 9 个非 GET 自助写端点允许用 @AuthenticatedOnly（userId 隔离），其余写接口一律 @PreAuthorize。 */
    private static final Set<String> SELF_ONLY_WRITE_ENDPOINTS = Set.of(
            "ImageUploadController#uploadImage",
            "ChatController#sendMessage", "ChatController#deleteSession",
            "MemoryController#forget", "MemoryController#end",
            "SysProfileController#updateProfile", "SysProfileController#updatePwd",
            "SysMessageController#markRead", "SysMessageController#markAllRead");

    private static final Set<String> STRICT_PRE_AUTHORIZE_CONTROLLERS = Set.of(
            "StockOutController", "StockInController", "OrderController", "OrderItemController", "RefundController",
            "SysOpenAuthController", "ShopGoodsController", "ShopOrderController", "ShopRefundController",
            "GoodsCategoryController", "WarehouseController", "MerchantController", "SupplierController",
            "CrossBorderPlatformController", "PlatformEwaybillController");

    private static Path findRepoRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (dir != null) {
            if (Files.exists(dir.resolve("docs/qihang-erp.sql")) && Files.exists(dir.resolve("erp-api/src/main/java"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("找不到仓库根目录（user.dir=" + System.getProperty("user.dir") + "）");
    }

    private static SortedSet<Class<?>> loadControllers() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        scanner.addIncludeFilter(new AnnotationTypeFilter(org.springframework.stereotype.Controller.class));
        SortedSet<Class<?>> classes = new TreeSet<>(Comparator.comparing(Class::getName));
        for (BeanDefinition bd : scanner.findCandidateComponents("com.aierp")) {
            if (bd.getBeanClassName() != null) {
                Class<?> cls = Class.forName(bd.getBeanClassName());
                if (!cls.isInterface() && !java.lang.reflect.Modifier.isAbstract(cls.getModifiers())) {
                    classes.add(cls);
                }
            }
        }
        return classes;
    }

    private record EndpointMapping(List<String> httpMethods, List<String> paths) {}

    private static List<EndpointMapping> mappingOf(Class<?> cls, Method method) {
        List<EndpointMapping> result = new ArrayList<>();
        String[] base = {" "};
        RequestMapping classRm = cls.getAnnotation(RequestMapping.class);
        if (classRm != null) {
            base = nonEmptyArray(classRm.value(), classRm.path());
        }
        result.addAll(buildFor(method.getAnnotation(GetMapping.class), "GET", base));
        result.addAll(buildFor(method.getAnnotation(PostMapping.class), "POST", base));
        result.addAll(buildFor(method.getAnnotation(PutMapping.class), "PUT", base));
        result.addAll(buildFor(method.getAnnotation(DeleteMapping.class), "DELETE", base));
        result.addAll(buildFor(method.getAnnotation(PatchMapping.class), "PATCH", base));
        RequestMapping rm = method.getAnnotation(RequestMapping.class);
        if (rm != null) {
            List<String> methods = rm.method().length == 0 ? null
                    : Arrays.stream(rm.method()).map(Enum::name).toList();
            result.add(new EndpointMapping(methods, joinPaths(base, nonEmptyArray(rm.value(), rm.path()))));
        }
        return result;
    }

    private static List<EndpointMapping> buildFor(GetMapping m, String verb, String[] base) {
        return m == null ? List.of() : List.of(new EndpointMapping(List.of(verb), joinPaths(base, nonEmptyArray(m.value(), m.path()))));
    }
    private static List<EndpointMapping> buildFor(PostMapping m, String verb, String[] base) {
        return m == null ? List.of() : List.of(new EndpointMapping(List.of(verb), joinPaths(base, nonEmptyArray(m.value(), m.path()))));
    }
    private static List<EndpointMapping> buildFor(PutMapping m, String verb, String[] base) {
        return m == null ? List.of() : List.of(new EndpointMapping(List.of(verb), joinPaths(base, nonEmptyArray(m.value(), m.path()))));
    }
    private static List<EndpointMapping> buildFor(DeleteMapping m, String verb, String[] base) {
        return m == null ? List.of() : List.of(new EndpointMapping(List.of(verb), joinPaths(base, nonEmptyArray(m.value(), m.path()))));
    }
    private static List<EndpointMapping> buildFor(PatchMapping m, String verb, String[] base) {
        return m == null ? List.of() : List.of(new EndpointMapping(List.of(verb), joinPaths(base, nonEmptyArray(m.value(), m.path()))));
    }

    private static String[] nonEmptyArray(String[] a, String[] b) {
        if (a != null && a.length > 0) return a;
        if (b != null && b.length > 0) return b;
        return new String[]{""};
    }

    private static List<String> joinPaths(String[] bases, String[] subs) {
        TreeSet<String> out = new TreeSet<>();
        for (String b : bases) {
            for (String s : subs) {
                String bb = b == null ? "" : b.trim();
                String ss = s == null ? "" : s.trim();
                String full = (bb.endsWith("/") ? bb.substring(0, bb.length() - 1) : bb) + "/" + (ss.startsWith("/") ? ss.substring(1) : ss);
                while (full.contains("//")) full = full.replace("//", "/");
                if (!full.startsWith("/")) full = "/" + full;
                if (full.length() > 1 && full.endsWith("/")) full = full.substring(0, full.length() - 1);
                out.add(full);
            }
        }
        return new ArrayList<>(out);
    }

    private static String maskJava(String src) {
        char[] out = src.toCharArray();
        int i = 0, n = out.length;
        while (i < n) {
            char c = out[i];
            if (c == '/' && i + 1 < n && out[i + 1] == '/') {
                while (i < n && out[i] != '\n') { out[i] = ' '; i++; }
            } else if (c == '/' && i + 1 < n && out[i + 1] == '*') {
                out[i] = ' '; out[i + 1] = ' '; i += 2;
                while (i + 1 < n && !(out[i] == '*' && out[i + 1] == '/')) {
                    if (out[i] != '\n' && out[i] != '\r') out[i] = ' ';
                    i++;
                }
                if (i + 1 < n) { out[i] = ' '; out[i + 1] = ' '; i += 2; }
            } else if (c == '"' || c == '\'') {
                char quote = c;
                i++;
                while (i < n && out[i] != quote) {
                    if (out[i] == '\\') {
                        out[i] = ' ';
                        if (i + 1 < n && out[i + 1] != '\n') out[i + 1] = ' ';
                        i += 2;
                        continue;
                    }
                    if (out[i] != '\n' && out[i] != '\r') out[i] = ' ';
                    i++;
                }
                if (i < n) i++;
            } else {
                i++;
            }
        }
        return new String(out);
    }

    private static String extractMethodBody(String source, Method m) {
        String masked = maskJava(source);
        Matcher matcher = Pattern.compile("\\b" + Pattern.quote(m.getName()) + "\\s*\\(").matcher(masked);
        int classPos = Math.max(0, masked.indexOf("class " + m.getDeclaringClass().getSimpleName()));
        while (matcher.find()) {
            if (matcher.start() < classPos) continue;
            int before = matcher.start() - 1;
            while (before >= 0 && Character.isWhitespace(masked.charAt(before))) before--;
            if (before >= 0 && masked.charAt(before) == '.') continue; // method invocation
            String prefixWord = masked.substring(Math.max(0, before - 5), before + 1).trim();
            if (prefixWord.equals("new")) continue;

            int parenOpen = masked.indexOf('(', matcher.start());
            int d = 0, angle = 0, j = parenOpen, commas = 0;
            for (; j < masked.length(); j++) {
                char ch = masked.charAt(j);
                if (ch == '(') d++;
                else if (ch == ')') { d--; if (d == 0) { j++; break; } }
                else if (d == 1 && ch == '<') angle++;
                else if (d == 1 && ch == '>' && angle > 0) angle--;
                else if (ch == ',' && d == 1 && angle == 0) commas++;
            }
            String inner = masked.substring(parenOpen + 1, j - 1).trim();
            int paramCount = inner.isEmpty() ? 0 : commas + 1;
            if (paramCount != m.getParameterCount()) continue;
            while (j < masked.length() && Character.isWhitespace(masked.charAt(j))) j++;
            if (masked.startsWith("throws", j)) {
                int brace = masked.indexOf('{', j);
                int semi = masked.indexOf(';', j);
                if (brace < 0 || (semi >= 0 && semi < brace)) continue;
                j = brace;
            }
            if (j >= masked.length() || masked.charAt(j) != '{') continue;

            int b = 1, k = j + 1;
            while (k < masked.length() && b > 0) {
                if (masked.charAt(k) == '{') b++;
                else if (masked.charAt(k) == '}') b--;
                k++;
            }
            return source.substring(j, k);
        }
        return "";
    }

    private static Map<String, Path> indexJavaSources(Path repoRoot) throws IOException {
        Map<String, Path> map = new HashMap<>();
        Files.walkFileTree(repoRoot, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                String name = dir.getFileName().toString();
                if (name.equals(".git") || name.equals("node_modules") || name.equals("target") || name.equals("dist")) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                String norm = file.toString().replace('\\', '/');
                int idx = norm.lastIndexOf("/src/main/java/");
                if (idx >= 0 && norm.endsWith(".java")) {
                    String rel = norm.substring(idx + "/src/main/java/".length());
                    map.putIfAbsent(rel, file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return map;
    }

    private static boolean hasVerifiedBodyGuard(Class<?> cls, Method m, Map<String, Path> sources) {
        try {
            Path file = sources.get(cls.getName().replace('.', '/') + ".java");
            if (file == null || !Files.exists(file)) return false;
            String body = extractMethodBody(Files.readString(file, StandardCharsets.UTF_8), m);
            if (body.isEmpty()) return false;
            if (body.contains("InsightAccess.require(") || body.contains("DataCenterAccess.require(")) return true;
            return cls.getSimpleName().equals("OperationsController") && body.contains("actor()") && body.contains("service.");
        } catch (IOException e) {
            return false;
        }
    }

    @Test
    void everyMappingEndpointIsExplicitlyAuthorizedOrExempt() throws Exception {
        Path repoRoot = findRepoRoot();
        Map<String, Path> sources = indexJavaSources(repoRoot);
        SortedSet<Class<?>> controllers = loadControllers();
        assertTrue(controllers.size() >= 70, "应扫描到全部 76 个 Controller，实际 " + controllers.size());

        List<String> uncovered = new ArrayList<>();
        int endpointCount = 0;
        for (Class<?> cls : controllers) {
            PreAuthorize classPre = cls.getAnnotation(PreAuthorize.class);
            for (Method m : cls.getDeclaredMethods()) {
                List<EndpointMapping> mappings = mappingOf(cls, m);
                if (mappings.isEmpty()) continue;
                endpointCount++;
                PreAuthorize pre = m.getAnnotation(PreAuthorize.class) != null ? m.getAnnotation(PreAuthorize.class) : classPre;
                AuthenticatedOnly ao = m.getAnnotation(AuthenticatedOnly.class) != null
                        ? m.getAnnotation(AuthenticatedOnly.class) : cls.getAnnotation(AuthenticatedOnly.class);
                boolean aoReasonOk = ao != null && ao.reason() != null && ao.reason().trim().length() >= 4;
                boolean bodyGuard = hasVerifiedBodyGuard(cls, m, sources);

                for (EndpointMapping em : mappings) {
                    List<String> methodsToCheck = em.httpMethods() == null
                            ? List.of("GET", "POST", "PUT", "DELETE", "PATCH") : em.httpMethods();
                    for (String path : em.paths()) {
                        for (String httpMethod : methodsToCheck) {
                            boolean covered = pre != null || bodyGuard;
                            if (!covered && aoReasonOk) {
                                boolean isGet = "GET".equals(httpMethod);
                                boolean selfWrite = SELF_ONLY_WRITE_ENDPOINTS.contains(cls.getSimpleName() + "#" + m.getName());
                                if (isGet || selfWrite) covered = true;
                            }
                            if (!covered && !path.contains("{")) {
                                if (SecurityWhitelist.isPermitted(new MockHttpServletRequest(httpMethod, path))) {
                                    covered = true;
                                }
                            }
                            if (!covered) {
                                uncovered.add(cls.getSimpleName() + "#" + m.getName() + " " + httpMethod + " " + path);
                            }
                        }
                    }
                }
            }
        }
        assertTrue(endpointCount >= 300, "应覆盖至少 300 个 Mapping 方法，实际 " + endpointCount);
        assertTrue(uncovered.isEmpty(),
                () -> "发现 " + uncovered.size() + " 个未显式配置权限的端点（须加 @PreAuthorize、合规 @AuthenticatedOnly(reason) 或精确白名单）：\n"
                        + String.join("\n", uncovered));
    }

    @Test
    void selfOnlyWriteAllowlistMatchesOnlyExistingAnnotatedMethods() throws Exception {
        SortedSet<Class<?>> controllers = loadControllers();
        Set<String> seen = new HashSet<>();
        for (Class<?> cls : controllers) {
            for (Method m : cls.getDeclaredMethods()) {
                String key = cls.getSimpleName() + "#" + m.getName();
                if (!SELF_ONLY_WRITE_ENDPOINTS.contains(key)) continue;
                seen.add(key);
                assertNotNull(m.getAnnotation(AuthenticatedOnly.class),
                        key + " 在自助写白名单中但未标注 @AuthenticatedOnly");
            }
        }
        assertEquals(SELF_ONLY_WRITE_ENDPOINTS, seen, "自助写白名单中的类/方法名必须与实际 Controller 方法一一对应");
    }

    @Test
    void strictGroupControllersEveryEndpointHasPreAuthorize() throws Exception {
        Map<String, Class<?>> bySimple = new HashMap<>();
        for (Class<?> cls : loadControllers()) bySimple.put(cls.getSimpleName(), cls);
        for (String name : STRICT_PRE_AUTHORIZE_CONTROLLERS) assertTrue(bySimple.containsKey(name), "缺少控制器 " + name);

        List<String> violations = new ArrayList<>();
        for (String name : STRICT_PRE_AUTHORIZE_CONTROLLERS) {
            Class<?> cls = bySimple.get(name);
            PreAuthorize classPre = cls.getAnnotation(PreAuthorize.class);
            for (Method m : cls.getDeclaredMethods()) {
                if (mappingOf(cls, m).isEmpty()) continue;
                if (m.getAnnotation(PreAuthorize.class) == null && classPre == null) {
                    violations.add(name + "#" + m.getName());
                }
            }
        }
        assertTrue(violations.isEmpty(), "A/B 组高风险控制器禁止缺少方法级 @PreAuthorize：" + violations);
    }

    private static Set<String> preAuthorizeCodes(SortedSet<Class<?>> controllers) {
        Set<String> codes = new TreeSet<>();
        for (Class<?> cls : controllers) {
            List<AnnotatedElement> els = new ArrayList<>();
            els.add(cls);
            els.addAll(Arrays.asList(cls.getDeclaredMethods()));
            for (AnnotatedElement el : els) {
                PreAuthorize pre = el.getAnnotation(PreAuthorize.class);
                if (pre == null) continue;
                Matcher m = Pattern.compile("['\"]([^'\"]+)['\"]").matcher(pre.value());
                while (m.find()) {
                    String v = m.group(1).trim();
                    if (!v.isEmpty()) codes.add(v);
                }
            }
        }
        return codes;
    }

    private static Set<String> frontendHasPermiCodes(Path repoRoot) throws IOException {
        Set<String> codes = new TreeSet<>();
        Path src = repoRoot.resolve("vue3/src");
        // 双引号与单引号分开匹配，避免正则引号转义歧义
        Pattern pDouble = Pattern.compile("v-hasPermi\\s*=\\s*\"([^\"]+)\"");
        Pattern pSingle = Pattern.compile("v-hasPermi\\s*=\\s*'([^']+)'");
        int directiveCount = 0;
        try (var stream = Files.walk(src)) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".vue")).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                List<String> captures = new ArrayList<>();
                for (Matcher mm = pDouble.matcher(text); mm.find(); ) captures.add(mm.group(1));
                for (Matcher mm = pSingle.matcher(text); mm.find(); ) captures.add(mm.group(1));
                for (String expr : captures) {
                    directiveCount++;
                    Matcher qm = Pattern.compile("['\"]([^'\"]+)['\"]").matcher(expr);
                    if (qm.find()) {
                        qm.reset();
                        while (qm.find()) codes.add(qm.group(1).trim());
                    } else if (!expr.trim().isEmpty() && expr.trim().matches("[a-zA-Z0-9:]+")) {
                        codes.add(expr.trim());
                    }
                }
            }
        }
        assertTrue(directiveCount >= 30, "应解析到至少 30 处 v-hasPermi 指令，实际 " + directiveCount);
        return codes;
    }

    @Test
    void whitelistMatchersContainNoWildcardPatternsAndUseExactPaths() {
        assertFalse(SecurityWhitelist.permitAllMatchers().isEmpty());
        for (var matcher : SecurityWhitelist.permitAllMatchers()) {
            assertFalse(matcher.toString().contains("*"), "白名单不允许任何通配符模式：" + matcher);
        }
        assertFalse(SecurityWhitelist.isPermitted(new MockHttpServletRequest("GET", "/api/oms-api/login")));
        assertFalse(SecurityWhitelist.isPermitted(new MockHttpServletRequest("GET", "/login")));
        assertFalse(SecurityWhitelist.isPermitted(new MockHttpServletRequest("POST", "/captchaImage")));
        assertFalse(SecurityWhitelist.isPermitted(new MockHttpServletRequest("POST", "/api/ops/health")));
    }

    // ---------- SQL sys_menu perms 解析（支持 INSERT VALUES / INSERT SELECT / WHERE NOT EXISTS） ----------

    private static List<String> splitTopLevel(String text, char delimiter) {
        List<String> parts = new ArrayList<>();
        int start = 0, depth = 0;
        boolean inQ = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inQ) {
                if (c == '\\') { i++; continue; }
                if (c == '\'') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '\'') { i++; continue; }
                    inQ = false;
                }
                continue;
            }
            if (c == '\'') { inQ = true; continue; }
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == delimiter && depth == 0) { parts.add(text.substring(start, i)); start = i + 1; }
        }
        parts.add(text.substring(start));
        return parts;
    }

    private static List<String> outerTuples(String text) {
        List<String> tuples = new ArrayList<>();
        int depth = 0, start = -1;
        boolean inQ = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inQ) {
                if (c == '\\') { i++; continue; }
                if (c == '\'') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '\'') { i++; continue; }
                    inQ = false;
                }
                continue;
            }
            if (c == '\'') { inQ = true; continue; }
            if (c == '(') {
                if (depth == 0) { depth = 1; start = i + 1; continue; }
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0 && start >= 0) { tuples.add(text.substring(start, i)); start = -1; }
            }
        }
        return tuples;
    }

    private static String unquoteSql(String raw) {
        String s = raw.trim();
        if (s.equalsIgnoreCase("NULL")) return null;
        if (s.length() >= 2 && s.startsWith("'") && s.endsWith("'")) {
            s = s.substring(1, s.length() - 1).replace("''", "'").replace("\\'", "'");
        }
        return s.trim();
    }

    private static List<String> sqlStatements(String sql) {
        List<String> out = new ArrayList<>();
        int start = 0;
        boolean inQ = false, inBacktick = false;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (inBacktick) { if (c == '`') inBacktick = false; continue; }
            if (inQ) {
                if (c == '\\') { i++; continue; }
                if (c == '\'') {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') { i++; continue; }
                    inQ = false;
                }
                continue;
            }
            if (c == '`') { inBacktick = true; continue; }
            if (c == '\'') { inQ = true; continue; }
            if (c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
                int nl = sql.indexOf('\n', i);
                i = nl < 0 ? sql.length() : nl;
                continue;
            }
            if (c == ';') { out.add(sql.substring(start, i)); start = i + 1; }
        }
        out.add(sql.substring(start));
        return out;
    }

    private static Set<String> loadSysMenuPermsFromSql(Path repoRoot) throws IOException {
        Path ddlFile = repoRoot.resolve("docs/qihang-erp.sql");
        String ddl = Files.readString(ddlFile, StandardCharsets.UTF_8);
        Matcher dm = Pattern.compile("(?s)CREATE TABLE `sys_menu`\\s*\\((.*?)\\n\\)").matcher(ddl);
        assertTrue(dm.find(), "未找到 sys_menu DDL");
        List<String> ddlCols = new ArrayList<>();
        Matcher cm = Pattern.compile("(?m)^\\s*`(\\w+)`").matcher(dm.group(1));
        while (cm.find()) ddlCols.add(cm.group(1));
        assertTrue(ddlCols.contains("perms") && ddlCols.contains("menu_id"));

        List<Path> files = new ArrayList<>();
        files.add(ddlFile);
        try (var stream = Files.list(repoRoot.resolve("docs/migrations"))) {
            stream.filter(p -> p.toString().endsWith(".sql")).sorted().forEach(files::add);
        }

        Set<String> perms = new TreeSet<>();
        Pattern insertPat = Pattern.compile("(?is)\\bINSERT\\s+INTO\\s+`?sys_menu`?\\s*");
        Pattern existsPat = Pattern.compile("(?is)\\bperms\\s*=\\s*'([^']*)'");
        for (Path f : files) {
            String sql = Files.readString(f, StandardCharsets.UTF_8);
            for (String stmt : sqlStatements(sql)) {
                if (!stmt.toLowerCase(Locale.ROOT).contains("sys_menu")) continue;
                Matcher im = insertPat.matcher(stmt);
                if (im.find()) {
                    String tail = stmt.substring(im.end());
                    List<String> cols = new ArrayList<>();
                    String body = tail;
                    String trimmed = tail.stripLeading();
                    if (trimmed.startsWith("(")) {
                        int endCol = trimmed.indexOf(')');
                        for (String c : trimmed.substring(1, endCol).split(",")) {
                            cols.add(c.trim().replace("`", ""));
                        }
                        body = trimmed.substring(endCol + 1);
                    } else {
                        cols.addAll(ddlCols);
                    }
                    int pIdx = cols.indexOf("perms");
                    if (pIdx >= 0) {
                        Matcher vm = Pattern.compile("(?is)^\\s*(VALUES|SELECT)\\b").matcher(body);
                        if (vm.find()) {
                            String rest = body.substring(vm.end());
                            if ("VALUES".equalsIgnoreCase(vm.group(1))) {
                                for (String tup : outerTuples(rest)) {
                                    List<String> vals = splitTopLevel(tup, ',');
                                    if (vals.size() == cols.size()) {
                                        String pv = unquoteSql(vals.get(pIdx));
                                        if (pv != null && !pv.isEmpty()) perms.add(pv);
                                    }
                                }
                            } else {
                                // INSERT ... SELECT：取 SELECT 到第一个顶层 FROM 之间的第 pIdx 列字符串字面量
                                String up = rest.toUpperCase(Locale.ROOT);
                                int fromIdx = -1, depth = 0;
                                boolean q = false;
                                for (int k = 0; k < rest.length(); k++) {
                                    char ch = rest.charAt(k);
                                    if (q) { if (ch == '\'') { if (k + 1 < rest.length() && rest.charAt(k + 1) == '\'') k++; else q = false; } continue; }
                                    if (ch == '\'') { q = true; continue; }
                                    if (ch == '(') depth++;
                                    else if (ch == ')') depth--;
                                    else if (depth == 0 && up.startsWith("FROM", k)
                                            && (k == 0 || !Character.isLetterOrDigit(rest.charAt(k - 1)))
                                            && (k + 4 >= rest.length() || !Character.isLetterOrDigit(rest.charAt(k + 4)))) {
                                        fromIdx = k; break;
                                    }
                                }
                                String selectList = fromIdx > 0 ? rest.substring(0, fromIdx) : rest;
                                List<String> vals = splitTopLevel(selectList, ',');
                                if (vals.size() > pIdx) {
                                    Matcher lm = Pattern.compile("'([^']*)'").matcher(vals.get(pIdx));
                                    if (lm.find()) {
                                        String pv = lm.group(1).replace("''", "'").trim();
                                        if (!pv.isEmpty()) perms.add(pv);
                                    }
                                }
                            }
                        }
                    }
                }
                Matcher em = existsPat.matcher(stmt);
                while (em.find()) {
                    String v = em.group(1).trim();
                    if (!v.isEmpty()) perms.add(v);
                }
            }
        }
        return perms;
    }

    @Test
    void allPreAuthorizeAndFrontendHasPermiCodesExistInSysMenuTree() throws Exception {
        Path repoRoot = findRepoRoot();
        Set<String> menuPerms = loadSysMenuPermsFromSql(repoRoot);
        assertTrue(menuPerms.containsAll(BASE_19_PERMS),
                "SQL 解析结果必须至少包含基线+迁移的 19 个权限码，实际解析：" + menuPerms);

        SortedSet<Class<?>> controllers = loadControllers();
        Set<String> preCodes = preAuthorizeCodes(controllers);
        assertTrue(preCodes.size() >= 40, "应解析到至少 40 个 @PreAuthorize 权限码，实际 " + preCodes.size());

        Set<String> missingPre = new TreeSet<>(preCodes);
        missingPre.removeAll(menuPerms);
        Set<String> vCodes = frontendHasPermiCodes(repoRoot);
        assertTrue(vCodes.size() >= 25, "应解析到至少 25 个 v-hasPermi 权限码，实际 " + vCodes.size());
        Set<String> missingFrontend = new TreeSet<>(vCodes);
        missingFrontend.removeAll(menuPerms);

        StringBuilder msg = new StringBuilder();
        if (!missingPre.isEmpty()) msg.append("@PreAuthorize 权限码未在 sys_menu.perms 中（角色无法勾选授权，非超管必 403）：").append(missingPre).append('\n');
        if (!missingFrontend.isEmpty()) msg.append("前端 v-hasPermi 权限码未在 sys_menu.perms 中：").append(missingFrontend).append('\n');
        assertTrue(missingPre.isEmpty() && missingFrontend.isEmpty(), msg.toString());
    }
}
