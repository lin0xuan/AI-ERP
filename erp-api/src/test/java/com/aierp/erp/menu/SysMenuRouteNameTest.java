package com.aierp.erp.menu;

import com.aierp.model.SysMenu;
import com.aierp.model.vo.RouterVo;
import com.aierp.service.impl.SysMenuServiceImpl;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * H-02 回归门禁：动态路由 name 必须带父级路径命名空间、全局唯一，
 * 不同目录下的 config / overview 不得互相顶掉；真实种子与迁移菜单树零冲突。
 */
class SysMenuRouteNameTest {

    private static final String[] MENU_MIGRATIONS = {
            "docs/migrations/20261121_data_center_menu.sql",
            "docs/migrations/20261121_operations_menu.sql",
            "docs/migrations/20261215_system_config_menu.sql",
            "docs/migrations/20261221_insight_menu.sql"
    };

    private static final String[] DUMP_COLS = {
            "menu_id", "menu_name", "parent_id", "order_num", "path", "component", "query",
            "is_frame", "is_cache", "menu_type", "visible", "status", "perms", "icon",
            "create_by", "create_time", "update_by", "update_time", "remark"
    };

    @Test
    void collidingLeafSegmentsGetNamespacedRouteNames() {
        SysMenu ai = dir(2177L, 0L, "/ai", "Layout");
        ai.setChildren(new ArrayList<>(List.of(menu(2178L, 2177L, "config", "ai/config"))));
        SysMenu system = dir(5L, 0L, "system", "Layout");
        system.setChildren(new ArrayList<>(List.of(menu(2201L, 5L, "config", "system/config/index"))));
        SysMenu ops = dir(2195L, 0L, "/operations", "Layout");
        ops.setChildren(new ArrayList<>(List.of(menu(2196L, 2195L, "overview", "operations/index"))));
        SysMenu dc = dir(2192L, 0L, "/data-center", "Layout");
        dc.setChildren(new ArrayList<>(List.of(menu(2193L, 2192L, "overview", "data-center/index"))));

        List<RouterVo> routers = new SysMenuServiceImpl().buildMenus(List.of(ai, system, ops, dc));
        Map<String, RouterVo> byComponent = new HashMap<>();
        for (RouterVo vo : flatten(routers)) {
            if (vo.getComponent() != null) {
                byComponent.put(vo.getComponent(), vo);
            }
        }

        assertEquals("AiConfig", byComponent.get("ai/config").getName(), "/ai/config 路由名应为 AiConfig");
        assertEquals("SystemConfig", byComponent.get("system/config/index").getName(), "/system/config 路由名应为 SystemConfig");
        assertEquals("OperationsOverview", byComponent.get("operations/index").getName(), "/operations/overview 路由名应为 OperationsOverview");
        assertEquals("DataCenterOverview", byComponent.get("data-center/index").getName(), "/data-center/overview 路由名应为 DataCenterOverview");
    }

    @Test
    void menuFrameWrapperDoesNotForceEmptyNameCollisionAndLeafNamesAreUnique() {
        SysMenu frame1 = menu(3001L, 0L, "frame_a", "frame/viewA");
        frame1.setMenuType("C");
        frame1.setIsFrame("1");
        SysMenu frame2 = menu(3002L, 0L, "frame_b", "frame/viewB");
        frame2.setMenuType("C");
        frame2.setIsFrame("1");

        SysMenu rootDir = dir(3100L, 0L, "sale", "Layout");
        rootDir.setChildren(new ArrayList<>(List.of(
                menu(3101L, 3100L, "shop_order_create", "shop/order/create"),
                menu(3102L, 3100L, "shop_list", "shop/index")
        )));
        SysMenu channelDir = dir(3200L, 0L, "channel", "Layout");
        channelDir.setChildren(new ArrayList<>(List.of(menu(3201L, 3200L, "shop_list", "shop/index2"))));

        List<RouterVo> routers = new SysMenuServiceImpl().buildMenus(List.of(frame1, frame2, rootDir, channelDir));
        List<RouterVo> all = flatten(routers);
        List<String> nonBlankNames = new ArrayList<>();
        for (RouterVo vo : all) {
            if (vo.getName() != null) {
                assertFalse(vo.getName().isBlank(), "非 null 的路由 name 不允许为空白字符串");
                nonBlankNames.add(vo.getName());
            }
            if (vo.getComponent() != null && !"Layout".equals(vo.getComponent()) && !"ParentView".equals(vo.getComponent())) {
                assertNotNull(vo.getName(), "业务页面路由必须显式设置唯一 name，否则页签缓存与命名跳转不可预测：" + vo.getComponent());
                assertFalse(vo.getName().isBlank());
            }
        }
        assertEquals(nonBlankNames.size(), new HashSet<>(nonBlankNames).size(),
                "非空路由 name 必须全局唯一，实际存在重复：" + findDuplicates(nonBlankNames));
    }

    @Test
    void realSeedAndMigrationMenusProduceUniqueNamesAndAllCriticalUrlsResolve() throws IOException {
        Path root = findRepoRoot();
        List<SysMenu> flat = loadRealMenus(root);
        assertTrue(flat.size() >= 70, "真实 M/C 菜单数量应 >= 70，实际：" + flat.size());

        SysMenuServiceImpl service = new SysMenuServiceImpl();
        List<SysMenu> tree = service.buildMenuTree(flat);
        List<RouterVo> routers = service.buildMenus(tree);

        List<String> nonBlankNames = new ArrayList<>();
        for (RouterVo vo : flatten(routers)) {
            if (vo.getName() != null && !vo.getName().isBlank()) {
                nonBlankNames.add(vo.getName());
            }
        }
        assertEquals(nonBlankNames.size(), new HashSet<>(nonBlankNames).size(),
                "真实菜单生成的非空路由 name 存在重复：" + findDuplicates(nonBlankNames));

        Map<String, String> nameByFullUrl = new LinkedHashMap<>();
        collectFullUrls(routers, "", nameByFullUrl);
        for (String requiredUrl : List.of(
                "/ai/config", "/system/config", "/operations/overview", "/data-center/overview",
                "/sale/shop_order_create", "/channel/shop_list", "/goods/create2",
                "/purchase/purchase_stock_in_list", "/purchase/supplier_list")) {
            assertTrue(nameByFullUrl.containsKey(requiredUrl), "真实菜单树中应存在完整路由 URL：" + requiredUrl);
            assertNotNull(nameByFullUrl.get(requiredUrl), "业务 URL 应映射到带 name 的路由记录：" + requiredUrl);
            assertFalse(nameByFullUrl.get(requiredUrl).isBlank(), "业务 URL 的 name 不应为空：" + requiredUrl);
        }
        List<String> criticalNames = new ArrayList<>();
        for (String url : List.of("/ai/config", "/system/config", "/operations/overview", "/data-center/overview",
                "/sale/shop_order_create", "/channel/shop_list")) {
            criticalNames.add(nameByFullUrl.get(url));
        }
        assertEquals(criticalNames.size(), new HashSet<>(criticalNames).size(), "关键业务 URL 的 name 必须互不相同");
        assertEquals("AiConfig", nameByFullUrl.get("/ai/config"));
        assertEquals("SystemConfig", nameByFullUrl.get("/system/config"));
        assertEquals("OperationsOverview", nameByFullUrl.get("/operations/overview"));
        assertEquals("DataCenterOverview", nameByFullUrl.get("/data-center/overview"));
    }

    // ---------------- 辅助方法与真实 SQL 菜单加载 ----------------

    private static SysMenu dir(Long id, Long parentId, String path, String component) {
        SysMenu m = menu(id, parentId, path, component);
        m.setMenuType("M");
        m.setChildren(new ArrayList<>());
        return m;
    }

    private static SysMenu menu(Long id, Long parentId, String path, String component) {
        SysMenu m = new SysMenu();
        m.setMenuId(id);
        m.setParentId(parentId);
        m.setMenuName("菜单" + id);
        m.setPath(path);
        m.setComponent(component);
        m.setIsFrame("1");
        m.setIsCache("1");
        m.setMenuType("C");
        m.setVisible("0");
        m.setStatus("0");
        m.setIcon("#");
        m.setOrderNum(1);
        m.setChildren(new ArrayList<>());
        return m;
    }

    private static List<RouterVo> flatten(List<RouterVo> routers) {
        List<RouterVo> out = new ArrayList<>();
        for (RouterVo r : routers) {
            out.add(r);
            if (r.getChildren() != null && !r.getChildren().isEmpty()) {
                out.addAll(flatten(r.getChildren()));
            }
        }
        return out;
    }

    private static List<String> findDuplicates(List<String> values) {
        Set<String> seen = new HashSet<>();
        Set<String> dup = new TreeSet<>();
        for (String v : values) {
            if (!seen.add(v)) dup.add(v);
        }
        return new ArrayList<>(dup);
    }

    private static void collectFullUrls(List<RouterVo> routers, String parentPath, Map<String, String> out) {
        for (RouterVo r : routers) {
            String full = resolveRoutePath(r.getPath(), parentPath);
            out.put(full, r.getName());
            if (r.getChildren() != null && !r.getChildren().isEmpty()) {
                collectFullUrls(r.getChildren(), full, out);
            }
        }
    }

    private static String resolveRoutePath(String path, String parentPath) {
        if (path == null || path.isEmpty()) return parentPath == null ? "" : cleanPath(parentPath);
        if (path.startsWith("/")) return cleanPath(path);
        String base = (parentPath == null || parentPath.isEmpty() || "/".equals(parentPath)) ? "/" : parentPath;
        return cleanPath((base.endsWith("/") ? base : base + "/") + path);
    }

    private static String cleanPath(String p) {
        String s = p;
        while (s.contains("//")) s = s.replace("//", "/");
        while (s.length() > 1 && s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static Path findRepoRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (dir != null) {
            if (Files.exists(dir.resolve("docs/qihang-erp.sql")) && Files.exists(dir.resolve("erp-api/src/main/java"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("无法定位仓库根目录");
    }

    private static List<SysMenu> loadRealMenus(Path root) throws IOException {
        List<Map<String, String>> rows = new ArrayList<>();
        long[] maxId = {0L};
        String dump = Files.readString(root.resolve("docs/qihang-erp.sql"), StandardCharsets.UTF_8);
        Matcher dm = Pattern.compile("(?m)^INSERT INTO `sys_menu` VALUES\\s*(\\(.*\\));\\s*$").matcher(dump);
        while (dm.find()) {
            List<String> vals = splitSqlValues(dm.group(1));
            Map<String, String> row = new HashMap<>();
            for (int i = 0; i < DUMP_COLS.length && i < vals.size(); i++) {
                row.put(DUMP_COLS[i], vals.get(i));
            }
            long id = Long.parseLong(row.get("menu_id"));
            maxId[0] = Math.max(maxId[0], id);
            rows.add(row);
        }

        Pattern setVarPattern = Pattern.compile("(?is)^\\s*SET\\s+@(\\w+)\\s*=\\s*(.*)$");
        Pattern insPattern = Pattern.compile("(?is)^\\s*INSERT\\s+INTO\\s+`?sys_menu`?\\s*\\(([^)]*)\\)\\s*SELECT\\s+(.*?)\\s+WHERE\\s+NOT\\s+EXISTS\\s*\\((.*)\\)\\s*$");
        Pattern condPattern = Pattern.compile("(?is)([a-zA-Z_]+)\\s*=\\s*(?:'((?:[^'\\\\]|\\\\.)*)'|(\\d+))");

        for (String rel : MENU_MIGRATIONS) {
            String sql = Files.readString(root.resolve(rel), StandardCharsets.UTF_8);
            StringBuilder cleaned = new StringBuilder();
            for (String line : sql.split("\\R")) {
                String t = line.stripLeading();
                if (t.startsWith("--")) continue;
                cleaned.append(line).append('\n');
            }
            Map<String, String> vars = new HashMap<>();
            for (String rawStmt : cleaned.toString().split(";")) {
                String stmt = rawStmt.strip();
                if (stmt.isEmpty()) continue;
                Matcher sm = setVarPattern.matcher(stmt);
                Matcher im = insPattern.matcher(stmt);
                if (sm.matches()) {
                    String var = sm.group(1);
                    String expr = sm.group(2).strip();
                    String cond;
                    String fallback = null;
                    if (expr.toUpperCase(Locale.ROOT).startsWith("COALESCE(")) {
                        String body = expr.substring(expr.indexOf('(') + 1, expr.lastIndexOf(')'));
                        int commaIdx = body.lastIndexOf(',');
                        fallback = body.substring(commaIdx + 1).strip();
                        String selectPart = body.substring(0, commaIdx);
                        cond = extractCondFromSelect(selectPart);
                    } else {
                        cond = extractCondFromSelect(expr);
                    }
                    String found = findFirstMenuId(rows, cond, condPattern);
                    if (found == null && fallback != null) found = fallback;
                    assertNotNull(found, "SET @" + var + " 未查到父菜单，条件：" + cond);
                    vars.put(var, found);
                } else if (im.matches()) {
                    String[] cols = im.group(1).split(",");
                    for (int i = 0; i < cols.length; i++) cols[i] = cols[i].strip();
                    List<String> vals = splitSqlValues("(" + im.group(2) + ")");
                    assertEquals(cols.length, vals.size(), "迁移 INSERT 列数与值数不一致：" + stmt);
                    Map<String, String> row = new HashMap<>();
                    for (int i = 0; i < cols.length; i++) {
                        String v = vals.get(i);
                        if (v != null && v.startsWith("@")) {
                            String rv = vars.get(v.substring(1));
                            assertNotNull(rv, "未解析的变量 " + v + " 于 " + rel);
                            v = rv;
                        }
                        row.put(cols[i], v);
                    }
                    if (findFirstMenuId(rows, extractWhereNotExistsCondition(im.group(3)), condPattern) != null) {
                        continue; // 幂等 WHERE NOT EXISTS 命中：已有库表中存在匹配记录则跳过
                    }
                    row.put("menu_id", String.valueOf(++maxId[0]));
                    rows.add(row);
                }
            }
        }

        List<SysMenu> out = new ArrayList<>();
        for (Map<String, String> r : rows) {
            String type = r.get("menu_type");
            if (!("M".equals(type) || "C".equals(type))) continue;
            if (r.get("status") != null && !"0".equals(r.get("status"))) continue;
            SysMenu m = new SysMenu();
            m.setMenuId(Long.parseLong(r.get("menu_id")));
            m.setParentId(Long.parseLong(r.get("parent_id")));
            m.setMenuName(r.get("menu_name"));
            m.setPath(r.get("path"));
            m.setComponent(r.get("component"));
            m.setQuery(r.get("query"));
            m.setIsFrame(r.get("is_frame") == null ? "1" : r.get("is_frame"));
            m.setIsCache(r.get("is_cache") == null ? "1" : r.get("is_cache"));
            m.setMenuType(type);
            m.setVisible(r.get("visible") == null ? "0" : r.get("visible"));
            m.setStatus(r.get("status") == null ? "0" : r.get("status"));
            m.setPerms(r.get("perms"));
            m.setIcon(r.get("icon"));
            m.setOrderNum(r.get("order_num") == null ? 0 : Integer.parseInt(r.get("order_num")));
            m.setChildren(new ArrayList<>());
            out.add(m);
        }
        return out;
    }

    private static String extractWhereNotExistsCondition(String inner) {
        Matcher m = Pattern.compile("(?is)^\\s*SELECT\\s+1\\s+FROM\\s+sys_menu\\s+WHERE\\s+(.+?)\\s*$").matcher(inner);
        assertTrue(m.find(), "未识别的 WHERE NOT EXISTS 内容：" + inner);
        return m.group(1);
    }

    private static String extractCondFromSelect(String selectSql) {
        String s = selectSql.strip();
        if (s.endsWith(")")) s = s.substring(0, s.length() - 1).strip();
        int whereIdx = s.toLowerCase(Locale.ROOT).indexOf("where");
        assertTrue(whereIdx >= 0, "SELECT 子查询缺少 WHERE：" + selectSql);
        String afterWhere = s.substring(whereIdx + 5).strip();
        int orderIdx = afterWhere.toLowerCase(Locale.ROOT).indexOf("order by");
        return (orderIdx >= 0 ? afterWhere.substring(0, orderIdx) : afterWhere).strip();
    }

    private static String findFirstMenuId(List<Map<String, String>> rows, String cond, Pattern condPattern) {
        for (Map<String, String> r : rows) {
            if (matchesCondition(r, cond, condPattern)) return r.get("menu_id");
        }
        return null;
    }

    private static boolean matchesCondition(Map<String, String> row, String cond, Pattern condPattern) {
        String[] parts = cond.split("(?i)\\s+AND\\s+");
        for (String p : parts) {
            Matcher m = condPattern.matcher(p.strip());
            if (!m.matches()) {
                throw new IllegalArgumentException("不支持的 SQL 条件表达式：" + p);
            }
            String col = m.group(1);
            String expected = m.group(2) != null ? m.group(2).replace("\\'", "'") : m.group(3);
            String actual = row.get(col);
            if (!expected.equals(actual)) return false;
        }
        return true;
    }

    private static List<String> splitSqlValues(String tuple) {
        String s = tuple.strip();
        assertTrue(s.startsWith("(") && s.endsWith(")"), "非法 VALUES 元组：" + tuple);
        String body = s.substring(1, s.length() - 1);
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (inQuote) {
                if (c == '\\' && i + 1 < body.length()) {
                    char next = body.charAt(++i);
                    cur.append(next);
                } else if (c == '\'') {
                    if (i + 1 < body.length() && body.charAt(i + 1) == '\'') {
                        cur.append('\'');
                        i++;
                    } else {
                        inQuote = false;
                    }
                } else {
                    cur.append(c);
                }
            } else {
                if (c == '\'') {
                    inQuote = true;
                } else if (c == ',') {
                    out.add(finishValue(cur.toString()));
                    cur.setLength(0);
                } else {
                    cur.append(c);
                }
            }
        }
        out.add(finishValue(cur.toString()));
        return out;
    }

    private static String finishValue(String raw) {
        String t = raw.strip();
        if (t.isEmpty()) return "";
        if ("NULL".equalsIgnoreCase(t)) return null;
        if ("NOW()".equalsIgnoreCase(t)) return "2026-12-31 00:00:00";
        return t;
    }
}
