package com.aierp.erp.config;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.metadata.OrderItem;
import com.baomidou.mybatisplus.core.toolkit.ParameterUtils;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * MyBatis-Plus 3.5.16 分页拦截器
 * 替代已移除的 PaginationInnerInterceptor
 */
public class MyBatisPaginationInterceptor implements InnerInterceptor {

    /** 允许的排序列：列名或别名.列名，拒绝任何其它字符，避免 ORDER BY 注入 */
    private static final Pattern SAFE_ORDER_COLUMN = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?$");
    private static final Pattern HAS_ORDER_BY = Pattern.compile("(?is)\\border\\s+by\\b");
    /** 深分页延迟关联阈值：页偏移达到该值后，先用覆盖索引取出当前页主键，再回表取整行 */
    private static final long DEFERRED_JOIN_MIN_OFFSET = 2000;
    private static final Pattern SIMPLE_SELECT = Pattern.compile("(?is)^\\s*SELECT\\s+(.+?)\\s+FROM\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*(.*)$");
    private static final Pattern TRAILING_ORDER_BY = Pattern.compile("(?is)\\s+ORDER\\s+BY\\s+(.+?)\\s*$");
    private static final Pattern SIMPLE_COLUMN_LIST = Pattern.compile("^\\s*[A-Za-z_][A-Za-z0-9_]*(\\s*,\\s*[A-Za-z_][A-Za-z0-9_]*)*\\s*$");
    private static final Pattern SIMPLE_ORDER_ITEM = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)(\\s+(?i:ASC|DESC))?$");
    private static final Pattern DISALLOWED_IN_DEFERRED = Pattern.compile("(?i)\\b(SELECT|JOIN|UNION|GROUP\\s+BY|HAVING|DISTINCT|ORDER\\s+BY|LIMIT)\\b");

    @Override
    public void beforeQuery(Executor executor, MappedStatement ms, Object parameter,
                            RowBounds rowBounds, ResultHandler resultHandler, BoundSql boundSql) throws SQLException {
        IPage<?> page = ParameterUtils.findPage(parameter).orElse(null);
        if (page == null || ms.getSqlCommandType() != SqlCommandType.SELECT) {
            return;
        }
        long size = page.getSize();
        if (size <= 0 || size > 200) {
            size = 10;
            page.setSize(size);
        }

        String originalSql = boundSql.getSql();

        // 1. COUNT 查询：失败必须显式抛出 SQLException，绝不吞异常后返回 total=0 却带明细行的假分页
        String countSql = null;
        try {
            CountPlan plan = buildCountPlan(originalSql, boundSql.getParameterMappings());
            countSql = plan.sql();
            BoundSql countBoundSql = buildCountBoundSql(ms, boundSql, plan);
            Connection connection = executor.getTransaction().getConnection();
            org.apache.ibatis.executor.parameter.ParameterHandler ph = ms.getConfiguration()
                    .newParameterHandler(ms, parameter, countBoundSql);
            try (PreparedStatement ps = connection.prepareStatement(countSql)) {
                ph.setParameters(ps);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        page.setTotal(rs.getLong(1));
                    } else {
                        page.setTotal(0L);
                    }
                }
            }
        } catch (Exception e) {
            log.error("分页 COUNT 查询失败, sql={}", countSql, e);
            if (e instanceof SQLException sqlException) {
                throw sqlException;
            }
            throw new SQLException("分页 COUNT 查询失败: " + e.getMessage(), e);
        }

        // 2. 应用分页排序（PageQuery / Page.addOrder 指定的 orderByColumn）+ LIMIT
        try {
            java.lang.reflect.Field sqlField = BoundSql.class.getDeclaredField("sql");
            sqlField.setAccessible(true);
            sqlField.set(boundSql, buildPagedSql(originalSql, page));
        } catch (Exception e) {
            throw new RuntimeException("SQL分页改写失败", e);
        }
    }

    /**
     * 生成带排序与 LIMIT 的分页 SQL。
     * 原 SQL 已显式包含 ORDER BY 时不叠加，避免产生重复/冲突排序。
     */
    static String buildPagedSql(String originalSql, IPage<?> page) {
        long size = page.getSize();
        long current = page.getCurrent() > 0 ? page.getCurrent() : 1;
        long offset = (current - 1) * size;
        String orderedSql = applyPageOrders(originalSql, page);
        if (offset >= DEFERRED_JOIN_MIN_OFFSET && !HAS_ORDER_BY.matcher(originalSql).find()) {
            String deferred = tryBuildDeferredJoinSql(orderedSql, offset, size);
            if (deferred != null) {
                return deferred;
            }
        }
        return orderedSql + " LIMIT " + offset + ", " + size;
    }

    /**
     * 深分页延迟关联（仅针对单表 o_order 的简单 SELECT）：
     * 直接 LIMIT offset,size 需要扫描 index 后对每个条目回表取整行，OFFSET 越大越慢；
     * 改写为“覆盖索引 (order_time,id) 先取当前页 id → 主键回表 10 行”，结果顺序保持一致。
     * 含 JOIN / 子查询 / 表达式列 / 原生 ORDER BY / 多表时返回 null，调用方回退原 SQL。
     */
    static String tryBuildDeferredJoinSql(String orderedSql, long offset, long size) {
        java.util.regex.Matcher om = TRAILING_ORDER_BY.matcher(orderedSql);
        if (!om.find()) {
            return null;
        }
        String orderClause = om.group(1).trim();
        String baseSql = orderedSql.substring(0, om.start()).trim();
        java.util.regex.Matcher sm = SIMPLE_SELECT.matcher(baseSql);
        if (!sm.matches()) {
            return null;
        }
        String selectList = sm.group(1).trim();
        String table = sm.group(2).trim();
        String tail = sm.group(3).trim();
        if (!"o_order".equalsIgnoreCase(table) || !SIMPLE_COLUMN_LIST.matcher(selectList).matches()) {
            return null;
        }
        if (tail.length() > 0 && !tail.regionMatches(true, 0, "WHERE ", 0, 6)) {
            return null;
        }
        if (DISALLOWED_IN_DEFERRED.matcher(selectList + " " + tail).find()) {
            return null;
        }
        StringBuilder innerOrder = new StringBuilder();
        StringBuilder outerOrder = new StringBuilder();
        for (String raw : orderClause.split(",")) {
            String item = raw.trim();
            java.util.regex.Matcher im = SIMPLE_ORDER_ITEM.matcher(item);
            if (!im.matches()) {
                return null;
            }
            String column = im.group(1);
            String direction = im.group(2) == null ? "" : " " + im.group(2).trim().toUpperCase();
            if (innerOrder.length() > 0) {
                innerOrder.append(", ");
                outerOrder.append(", ");
            }
            innerOrder.append(column).append(direction);
            outerOrder.append("t.").append(column).append(direction);
        }
        StringBuilder outerColumns = new StringBuilder();
        for (String raw : selectList.split(",")) {
            String column = raw.trim();
            if (outerColumns.length() > 0) {
                outerColumns.append(", ");
            }
            outerColumns.append("t.").append(column);
        }
        String where = tail.length() > 0 ? " " + tail : "";
        return "SELECT " + outerColumns + " FROM o_order t INNER JOIN (SELECT id FROM o_order" + where
                + " ORDER BY " + innerOrder + " LIMIT " + offset + ", " + size + ") p ON t.id = p.id ORDER BY " + outerOrder;
    }

    static String applyPageOrders(String originalSql, IPage<?> page) {
        List<OrderItem> orders = page.orders();
        if (orders == null || orders.isEmpty()) {
            return originalSql;
        }
        if (HAS_ORDER_BY.matcher(originalSql).find()) {
            return originalSql;
        }
        StringBuilder orderBy = new StringBuilder();
        for (OrderItem item : orders) {
            if (item == null) {
                continue;
            }
            String column = item.getColumn();
            if (column == null) {
                continue;
            }
            column = column.trim();
            if (!SAFE_ORDER_COLUMN.matcher(column).matches()) {
                continue;
            }
            if (orderBy.length() > 0) {
                orderBy.append(", ");
            }
            orderBy.append(column).append(item.isAsc() ? " ASC" : " DESC");
        }
        if (orderBy.length() == 0) {
            return originalSql;
        }
        String baseSql = originalSql.replaceAll("\\s+$", "");
        return baseSql + " ORDER BY " + orderBy;
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(MyBatisPaginationInterceptor.class);

    private record SqlToken(String text, int start, int end) {
    }

    /** 去掉 SQL 注释并保留字符串/反引号标识符原样，注释位置以单个空格替代以免相邻词粘连。 */
    private static String stripSqlComments(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        char quote = 0;
        int n = sql.length();
        for (int i = 0; i < n; i++) {
            char c = sql.charAt(i);
            if (quote != 0) {
                out.append(c);
                if (c == '\\' && quote != '`' && i + 1 < n) {
                    out.append(sql.charAt(++i));
                } else if (c == quote) {
                    if (i + 1 < n && sql.charAt(i + 1) == quote) {
                        out.append(sql.charAt(++i));
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
                out.append(c);
            } else if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-'
                    && (i + 2 >= n || Character.isWhitespace(sql.charAt(i + 2)))) {
                while (i < n && sql.charAt(i) != '\n') {
                    i++;
                }
                out.append(' ');
                if (i < n) {
                    out.append('\n');
                }
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                int close = sql.indexOf("*/", i + 2);
                i = close >= 0 ? close + 1 : n - 1;
                out.append(' ');
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** 收集括号深度为 0 且不在字符串/反引号标识符内的单词 token。 */
    private static List<SqlToken> topLevelWords(String sql) {
        List<SqlToken> words = new java.util.ArrayList<>();
        int depth = 0;
        char quote = 0;
        int n = sql.length();
        for (int i = 0; i < n; i++) {
            char c = sql.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote != '`' && i + 1 < n) {
                    i++;
                } else if (c == quote) {
                    if (i + 1 < n && sql.charAt(i + 1) == quote) {
                        i++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0 && (Character.isLetter(c) || c == '_')) {
                int start = i;
                while (i + 1 < n && (Character.isLetterOrDigit(sql.charAt(i + 1)) || sql.charAt(i + 1) == '_' || sql.charAt(i + 1) == '$')) {
                    i++;
                }
                words.add(new SqlToken(sql.substring(start, i + 1), start, i + 1));
            }
        }
        return words;
    }

    private static int countQuestionMarks(String s) {
        int count = 0;
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote != '`' && i + 1 < s.length()) {
                    i++;
                } else if (c == quote) {
                    if (i + 1 < s.length() && s.charAt(i + 1) == quote) {
                        i++;
                    } else {
                        quote = 0;
                    }
                }
            } else if (c == '\'' || c == '"' || c == '`') {
                quote = c;
            } else if (c == '?') {
                count++;
            }
        }
        return count;
    }

    private record CountPlan(String sql, List<ParameterMapping> parameterMappings) {
    }

    /**
     * 生成 COUNT SQL 计划：
     * 1. 词法定位括号深度 0 的 LIMIT / ORDER BY 尾部并剥除（函数括号、子查询、字符串字面量与注释不误伤）；
     * 2. 若被剥除尾部含 ? 占位符，同步从参数映射列表末尾裁剪对应 ParameterMapping，保持 ? 与绑定参数数量/顺序严格对齐；
     * 3. GROUP BY / DISTINCT / UNION 或 SELECT 列表含 ? 时包装子查询计数，避免分组总数错取第一组行数。
     */
    private CountPlan buildCountPlan(String sql, List<ParameterMapping> originalMappings) {
        String commentFree = stripSqlComments(sql);
        List<SqlToken> tokens = topLevelWords(commentFree);
        int len = commentFree.length();
        int endIdx = len;

        for (int i = 0; i < tokens.size(); i++) {
            SqlToken t = tokens.get(i);
            if ("LIMIT".equalsIgnoreCase(t.text())) {
                String tail = commentFree.substring(t.start());
                String tailUpper = tail.toUpperCase(java.util.Locale.ROOT);
                if (!tailUpper.contains(" FOR ") && !tailUpper.contains(" UNION ") && !tail.trim().endsWith(";")) {
                    endIdx = t.start();
                }
                break;
            }
        }

        for (int i = 0; i < tokens.size(); i++) {
            SqlToken t = tokens.get(i);
            if (t.start() < endIdx && "ORDER".equalsIgnoreCase(t.text())
                    && i + 1 < tokens.size() && "BY".equalsIgnoreCase(tokens.get(i + 1).text())
                    && tokens.get(i + 1).start() < endIdx) {
                endIdx = t.start();
            }
        }

        String cleaned = commentFree.substring(0, endIdx).trim();
        while (cleaned.endsWith(";")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }

        List<SqlToken> cleanedTokens = topLevelWords(cleaned);
        SqlToken fromTok = null;
        boolean complex = false;
        for (SqlToken t : cleanedTokens) {
            if ("FROM".equalsIgnoreCase(t.text()) && fromTok == null) {
                fromTok = t;
            }
            String w = t.text();
            if ("GROUP".equalsIgnoreCase(w) || "HAVING".equalsIgnoreCase(w) || "UNION".equalsIgnoreCase(w)
                    || "EXCEPT".equalsIgnoreCase(w) || "INTERSECT".equalsIgnoreCase(w)) {
                complex = true;
            }
        }

        String countSql;
        int keptParamCount = countQuestionMarks(cleaned);
        if (!complex && fromTok != null) {
            String beforeFrom = cleaned.substring(0, fromTok.start());
            String afterSelect = beforeFrom.replaceFirst("(?is)^\\s*SELECT\\b", "").trim();
            boolean distinct = afterSelect.regionMatches(true, 0, "DISTINCTROW", 0, 11)
                    || afterSelect.regionMatches(true, 0, "DISTINCT", 0, 8);
            if (!distinct && countQuestionMarks(beforeFrom) == 0) {
                countSql = "SELECT COUNT(*) " + cleaned.substring(fromTok.start());
            } else {
                countSql = "SELECT COUNT(*) FROM (" + cleaned + ") tmp_count";
            }
        } else {
            countSql = "SELECT COUNT(*) FROM (" + cleaned + ") tmp_count";
        }

        // 被剥除的 ? 仅出现在末尾 ORDER BY / LIMIT 子句中，故保留下来的恰好是前 keptParamCount 个参数映射
        int safeKept = Math.min(keptParamCount, originalMappings.size());
        List<ParameterMapping> keptMappings = new java.util.ArrayList<>(originalMappings.subList(0, safeKept));
        return new CountPlan(countSql, keptMappings);
    }

    @SuppressWarnings("unchecked")
    private static BoundSql buildCountBoundSql(MappedStatement ms, BoundSql source, CountPlan plan) {
        BoundSql result = new BoundSql(ms.getConfiguration(), plan.sql(), plan.parameterMappings(), source.getParameterObject());
        try {
            java.lang.reflect.Field f = BoundSql.class.getDeclaredField("additionalParameters");
            f.setAccessible(true);
            java.util.Map<String, Object> extra = (java.util.Map<String, Object>) f.get(source);
            for (java.util.Map.Entry<String, Object> e : extra.entrySet()) {
                result.setAdditionalParameter(e.getKey(), e.getValue());
            }
        } catch (Exception ignored) {
            // additionalParameters 仅服务 <bind> 自定义属性；常规 #{} 参数不受影响
        }
        return result;
    }

    @Override public void beforePrepare(StatementHandler sh, Connection connection, Integer transactionTimeout) {}
    @Override public void setProperties(Properties properties) {}
}
