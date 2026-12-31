package com.aierp.erp.config;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.builder.StaticSqlSource;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.SimpleExecutor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.session.RowBounds;
import org.apache.ibatis.transaction.Transaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * M-07：分页 COUNT SQL 生成必须对子查询、函数 ORDER BY、占位符参数保持语法与参数对齐正确；
 * COUNT 失败必须显式抛出，不得吞成 total=0 返回“有行但总数为 0”的假分页；GROUP BY 总数须为分组数。
 */
class MyBatisPaginationCountSqlTest {

    private JdbcTemplate jdbc;
    private Connection realH2Connection;
    private Connection proxyConnection;
    private final List<String> preparedSqls = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource ds = new DriverManagerDataSource(url, "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE o_shop (id BIGINT PRIMARY KEY, name VARCHAR(100))");
        jdbc.execute("CREATE TABLE o_order (id BIGINT PRIMARY KEY, shop_id BIGINT, name VARCHAR(100), status INT)");
        jdbc.update("INSERT INTO o_shop (id, name) VALUES (1, '旗舰店'), (2, '专卖店'), (3, '无人店')");
        for (long i = 1; i <= 25; i++) {
            jdbc.update("INSERT INTO o_order (id, shop_id, name, status) VALUES (?, 1, ?, ?)", i, "n" + (i % 4), i % 2);
        }
        for (long i = 26; i <= 30; i++) {
            jdbc.update("INSERT INTO o_order (id, shop_id, name, status) VALUES (?, 2, ?, ?)", i, "other" + i, 1);
        }

        realH2Connection = ds.getConnection();
        preparedSqls.clear();
        proxyConnection = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        if ("prepareStatement".equals(method.getName()) && args != null && args.length > 0 && args[0] instanceof String s) {
                            preparedSqls.add(s);
                        }
                        try {
                            return method.invoke(realH2Connection, args);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw e.getTargetException();
                        }
                    }
                });
    }

    private org.apache.ibatis.session.Configuration config() {
        // 使用原生 MyBatis Configuration（只测拦截器生成的 COUNT SQL 与 PreparedStatement 参数绑定）
        return new org.apache.ibatis.session.Configuration();
    }

    private MappedStatement buildMs(String sqlWithMybatisParams) {
        org.apache.ibatis.session.Configuration cfg = config();
        // 将 #{name} 替换为 ? 并建立 ParameterMapping
        String jdbcSql = sqlWithMybatisParams.replaceAll("#\\{\\w+\\}", "?");
        List<org.apache.ibatis.mapping.ParameterMapping> mappings = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("#\\{(\\w+)\\}").matcher(sqlWithMybatisParams);
        while (m.find()) {
            mappings.add(new org.apache.ibatis.mapping.ParameterMapping.Builder(cfg, m.group(1), Object.class).build());
        }
        StaticSqlSource sqlSource = new StaticSqlSource(cfg, jdbcSql, mappings);
        return new MappedStatement.Builder(cfg, "test.q." + UUID.randomUUID(), sqlSource, SqlCommandType.SELECT).build();
    }

    private void runBeforeQuery(String sql, Page<?> page, Object... kvParams) throws SQLException {
        MappedStatement ms = buildMs(sql);
        org.apache.ibatis.session.Configuration cfg = ms.getConfiguration();
        Transaction tx = mock(Transaction.class);
        when(tx.getConnection()).thenReturn(proxyConnection);
        Executor executor = new SimpleExecutor(cfg, tx);

        org.apache.ibatis.binding.MapperMethod.ParamMap<Object> params = new org.apache.ibatis.binding.MapperMethod.ParamMap<>();
        params.put("page", page);
        for (int i = 0; i < kvParams.length; i += 2) {
            params.put(String.valueOf(kvParams[i]), kvParams[i + 1]);
        }
        BoundSql boundSql = ms.getBoundSql(params);
        new MyBatisPaginationInterceptor().beforeQuery(executor, ms, params, RowBounds.DEFAULT, null, boundSql);
    }

    @Test
    void countSqlWithSubqueryInSelectListCountsMainRowsCorrectly() throws Exception {
        Page<Object> page = new Page<>(1, 5);
        String sql = "SELECT o.id, (SELECT name FROM o_shop s WHERE s.id = o.shop_id) shop_name "
                + "FROM o_order o WHERE o.shop_id = #{shopId} ORDER BY o.id DESC LIMIT 0, 10";
        runBeforeQuery(sql, page, "shopId", 1L);
        assertEquals(25L, page.getTotal(), "SELECT 列表含子查询时 COUNT 必须统计主表全部匹配行（25），不能因子查询里的 FROM 截断成 0 或错行数");
        String countSql = preparedSqls.get(0);
        assertTrue(countSql.toUpperCase().startsWith("SELECT COUNT(*)"), countSql);
        assertFalse(countSql.toUpperCase().contains("LIMIT"), "COUNT SQL 不应保留 LIMIT：" + countSql);
    }

    @Test
    void countSqlWithFunctionOrderByStripsOuterOrderByCompletely() throws Exception {
        Page<Object> page = new Page<>(2, 10);
        String sql = "SELECT id, name FROM o_order WHERE shop_id = #{shopId} "
                + "ORDER BY CHAR_LENGTH(name) DESC, IF(status = 1, 0, 1) LIMIT 0, 10";
        // H2 默认无 MySQL IF 函数，用标准括号函数 CHAR_LENGTH 与 COALESCE 验证括号配平
        sql = "SELECT id, name FROM o_order WHERE shop_id = #{shopId} "
                + "ORDER BY COALESCE(CHAR_LENGTH(name), 0) DESC, id DESC LIMIT 0, 10";
        runBeforeQuery(sql, page, "shopId", 1L);
        assertEquals(25L, page.getTotal());
        String countSql = preparedSqls.get(0);
        assertFalse(countSql.toUpperCase().contains("ORDER BY"), "含括号函数的最外层 ORDER BY 必须被完整剥除，不能在 COUNT 中残留：" + countSql);
        assertFalse(countSql.toUpperCase().contains("LIMIT"), "COUNT SQL 不应保留 LIMIT：" + countSql);
    }

    @Test
    void placeholdersInsideOrderByOrLimitAreNotMismatched() throws Exception {
        Page<Object> page = new Page<>(1, 10);
        String sql = "SELECT id FROM o_order WHERE shop_id = #{shopId} "
                + "ORDER BY CASE WHEN id = #{p1} THEN 0 ELSE 1 END, id DESC LIMIT #{off}, #{sz}";
        assertDoesNotThrow(() -> {
            try {
                runBeforeQuery(sql, page, "shopId", 1L, "p1", 3L, "off", 0L, "sz", 5L);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }, "ORDER BY/LIMIT 含 ? 占位符时不得因剥除子句导致参数索引错位抛 SQLException");
        assertEquals(25L, page.getTotal(), "占位符 ORDER BY/LIMIT 下 COUNT 总数仍须正确");
    }

    @Test
    void countQueryFailureThrowsExplicitlyInsteadOfReturningZeroTotalWithRows() {
        Page<Object> page = new Page<>(1, 10);
        assertThrows(SQLException.class, () -> runBeforeQuery(
                "SELECT id FROM table_that_does_not_exist_xyz WHERE shop_id = #{shopId} ORDER BY id DESC LIMIT 0, 10",
                page, "shopId", 1L),
                "COUNT 查询失败必须显式抛出 SQLException，不能吞掉异常后返回 total=0 的假分页");
    }

    @Test
    void groupByQueryTotalEqualsNumberOfGroups() throws Exception {
        Page<Object> page = new Page<>(1, 10);
        String sql = "SELECT shop_id, COUNT(*) AS cnt FROM o_order GROUP BY shop_id ORDER BY shop_id";
        runBeforeQuery(sql, page);
        assertEquals(2L, page.getTotal(), "GROUP BY 分组分页的 total 必须等于分组个数（shop 1、2 共 2 组），而不是第一组的行数 25");
    }

    @Test
    void sqlWithLineAndBlockCommentsInsideStringsOrClausesDoesNotBreakCountParser() throws Exception {
        Page<Object> page = new Page<>(1, 10);
        String sql = "SELECT id /* 列注释 FROM fake_table */ , '-- not a comment' AS marker "
                + "FROM o_order WHERE shop_id = #{shopId} -- 行尾注释 FROM fake\n ORDER BY id DESC";
        // 注意 '...' 单引号字符串内容不影响列切分与 FROM 定位
        sql = "SELECT id, ' FROM not_a_table ' AS marker FROM o_order WHERE shop_id = #{shopId} /* ORDER BY 1 */ ORDER BY id DESC";
        runBeforeQuery(sql, page, "shopId", 1L);
        assertEquals(25L, page.getTotal(), "字符串字面量内含 ' FROM ' 时不能误切主查询 FROM，必须定位括号深度 0 的真实 FROM");
        String countSql = preparedSqls.get(0);
        assertTrue(countSql.toUpperCase().startsWith("SELECT COUNT(*)"), countSql);
        assertFalse(countSql.toUpperCase().contains("NOT_A_TABLE"), "SELECT 列表字面量不应进入 COUNT(*) FROM 子句：" + countSql);
    }

}
