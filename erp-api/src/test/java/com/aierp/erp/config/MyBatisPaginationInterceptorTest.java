package com.aierp.erp.config;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.metadata.OrderItem;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 历史 Bug 回归（BUG-072）：PageQuery 通过 Page.addOrder 设置的排序条件从未写入 SQL，
 * 导致 /order/list 实际按主键顺序返回而不是 order_time DESC。
 */
class MyBatisPaginationInterceptorTest {

    private static final String BASE_SQL = "SELECT id, order_num, order_time FROM o_order WHERE shop_id = ?";

    @Test
    void pageOrderFromPageQueryIsWrittenIntoPagedSql() {
        Page<Object> page = new Page<>(3, 10);
        page.addOrder(OrderItem.desc("order_time"));

        String sql = MyBatisPaginationInterceptor.buildPagedSql(BASE_SQL, page);

        assertTrue(sql.contains("ORDER BY order_time DESC"), "分页 SQL 必须包含 PageQuery 设置的排序：" + sql);
        assertTrue(sql.endsWith("LIMIT 20, 10"), "LIMIT 必须保持在第 3 页（offset=20,size=10）：" + sql);
        assertEquals(BASE_SQL + " ORDER BY order_time DESC LIMIT 20, 10", sql);
    }

    @Test
    void multipleOrdersKeepGivenColumnAndDirection() {
        Page<Object> page = new Page<>(1, 20);
        page.addOrder(OrderItem.asc("shop_id"), OrderItem.desc("order_time"));

        String sql = MyBatisPaginationInterceptor.buildPagedSql(BASE_SQL, page);

        assertTrue(sql.contains("ORDER BY shop_id ASC, order_time DESC"), sql);
        assertTrue(sql.endsWith("LIMIT 0, 20"), sql);
    }

    @Test
    void existingOrderByInOriginalSqlIsNotDuplicated() {
        String sqlWithOrder = BASE_SQL + " ORDER BY id DESC";
        Page<Object> page = new Page<>(1, 10);
        page.addOrder(OrderItem.desc("order_time"));

        String sql = MyBatisPaginationInterceptor.buildPagedSql(sqlWithOrder, page);

        assertEquals(sqlWithOrder + " LIMIT 0, 10", sql);
        assertFalse(sql.toUpperCase().contains("ORDER BY ORDER_TIME"), "原 SQL 已有 ORDER BY 时不应再叠加排序：" + sql);
    }

    @Test
    void unsafeOrderColumnIsIgnored() {
        Page<Object> page = new Page<>(1, 10);
        page.addOrder(OrderItem.withExpression("order_time; DROP TABLE o_order"));

        String sql = MyBatisPaginationInterceptor.buildPagedSql(BASE_SQL, page);

        assertEquals(BASE_SQL + " LIMIT 0, 10", sql);
        assertFalse(sql.toUpperCase().contains("ORDER BY"), sql);
        assertFalse(sql.toUpperCase().contains("DROP TABLE"), sql);
    }

    @Test
    void qualifiedColumnAliasIsAllowed() {
        String sqlWithAlias = "SELECT o.id FROM o_order o WHERE o.shop_id = ?";
        Page<Object> page = new Page<>(2, 5);
        page.addOrder(OrderItem.desc("o.order_time"));

        String sql = MyBatisPaginationInterceptor.buildPagedSql(sqlWithAlias, page);

        assertEquals(sqlWithAlias + " ORDER BY o.order_time DESC LIMIT 5, 5", sql);
    }

    @Test
    void pageWithoutOrdersIsUnchangedExceptLimit() {
        Page<Object> page = new Page<>(1, 10);
        String sql = MyBatisPaginationInterceptor.buildPagedSql(BASE_SQL, page);
        assertEquals(BASE_SQL + " LIMIT 0, 10", sql);
    }

    @Test
    void orderTimeTieBreakUsesIdDescForStablePaging() {
        com.aierp.common.PageQuery pq = new com.aierp.common.PageQuery();
        pq.setOrderByColumn("order_time,id");
        pq.setIsAsc("desc");
        Page<Object> page = pq.build();

        String sql = MyBatisPaginationInterceptor.buildPagedSql(BASE_SQL, page);

        assertEquals(BASE_SQL + " ORDER BY order_time DESC, id DESC LIMIT 0, 10", sql);
    }

    @Test
    void shallowOrderPageKeepsPlainLimitButDeepPageUsesDeferredJoin() {
        Page<Object> shallow = new Page<>(3, 10);
        shallow.addOrder(OrderItem.desc("order_time"), OrderItem.desc("id"));
        String shallowSql = MyBatisPaginationInterceptor.buildPagedSql(BASE_SQL, shallow);
        assertEquals(BASE_SQL + " ORDER BY order_time DESC, id DESC LIMIT 20, 10", shallowSql,
                "浅页不触发延迟关联，保持简单 LIMIT");

        Page<Object> deep = new Page<>(1001, 10);
        deep.addOrder(OrderItem.desc("order_time"), OrderItem.desc("id"));
        String deepSql = MyBatisPaginationInterceptor.buildPagedSql(BASE_SQL, deep);
        assertEquals("SELECT t.id, t.order_num, t.order_time FROM o_order t INNER JOIN ("
                        + "SELECT id FROM o_order WHERE shop_id = ? ORDER BY order_time DESC, id DESC LIMIT 10000, 10"
                        + ") p ON t.id = p.id ORDER BY t.order_time DESC, t.id DESC",
                deepSql, "深分页必须先经 (order_time,id) 覆盖索引取当前页主键，再回表取整行：" + deepSql);
    }

    @Test
    void deepPageWithJoinExpressionOrExplicitOrderFallsBackToPlainLimit() {
        Page<Object> deep = new Page<>(1001, 10);
        deep.addOrder(OrderItem.desc("order_time"), OrderItem.desc("id"));

        String joinSql = "SELECT o.id FROM o_order o JOIN o_shop s ON s.id = o.shop_id WHERE o.shop_id = ?";
        String joined = MyBatisPaginationInterceptor.buildPagedSql(joinSql, deep);
        assertEquals(joinSql + " ORDER BY order_time DESC, id DESC LIMIT 10000, 10", joined,
                "含 JOIN/表别名的复杂 SQL 必须回退原分页 SQL，不得错误改写");

        String exprSql = "SELECT id, COUNT(*) AS cnt FROM o_order GROUP BY id";
        String expr = MyBatisPaginationInterceptor.buildPagedSql(exprSql, deep);
        assertFalse(expr.contains("INNER JOIN"), "含聚合/表达式的 SQL 不得走延迟关联：" + expr);

        String explicitOrder = BASE_SQL + " ORDER BY order_time DESC, id DESC";
        String explicit = MyBatisPaginationInterceptor.buildPagedSql(explicitOrder, deep);
        assertEquals(explicitOrder + " LIMIT 10000, 10", explicit, "原 SQL 自带 ORDER BY 时保持原行为");
    }
}