package com.aierp.erp.config;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.metadata.OrderItem;
import com.baomidou.mybatisplus.core.toolkit.ParameterUtils;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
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

        // 1. COUNT 查询（使用原始SQL替换SELECT和去除ORDER BY/LIMIT）
        try {
            String countSql = buildCountSql(originalSql);
            Connection connection = executor.getTransaction().getConnection();
            try (PreparedStatement ps = connection.prepareStatement(countSql)) {
                // 复用原始SQL的参数设置方式
                org.apache.ibatis.executor.parameter.ParameterHandler ph = ms.getConfiguration()
                        .newParameterHandler(ms, parameter, boundSql);
                ph.setParameters(ps);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        page.setTotal(rs.getLong(1));
                    }
                }
            }
        } catch (Exception e) {
            // COUNT失败时不影响主查询
            System.err.println("COUNT查询失败: " + e.getMessage());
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

    private String buildCountSql(String sql) {
        // 去除末尾的 LIMIT 子句
        sql = sql.replaceAll("(?i)\\s+LIMIT\\s+\\d+(?:\\s*,\\s*\\d+)?\\s*$", "");
        // 去除 ORDER BY 子句（在子查询中 ORDER BY 无意义）
        sql = sql.replaceAll("(?i)\\s+ORDER\\s+BY\\s+[^)]+?(?=\\s*(?:LIMIT|$))", "");
        // 替换 SELECT ... FROM 为 SELECT COUNT(*) FROM
        // 处理 SELECT DISTINCT / SELECT 等
        int fromIdx = sql.toUpperCase().indexOf(" FROM ");
        if (fromIdx > 0) {
            return "SELECT COUNT(*) " + sql.substring(fromIdx);
        }
        return "SELECT COUNT(*) FROM (" + sql + ") tmp_count";
    }

    @Override public void beforePrepare(StatementHandler sh, Connection connection, Integer transactionTimeout) {}
    @Override public void setProperties(Properties properties) {}
}
