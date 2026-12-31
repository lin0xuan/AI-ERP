package com.aierp.common;

import com.baomidou.mybatisplus.core.metadata.OrderItem;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * M-06：PageQuery 排序参数解析健壮性回归（数组越界、大小写敏感、尾逗号静默复用、非法列注入与驼峰列名）。
 */
class PageQueryOrderTest {

    @Test
    void moreColumnsThanDirectionsThrowsServiceExceptionInsteadOfArrayIndexOutOfBounds() {
        PageQuery pq = new PageQuery();
        pq.setOrderByColumn("a,b,c");
        pq.setIsAsc("asc,desc");
        ServiceException ex = assertThrows(ServiceException.class, pq::build,
                "orderByColumn 多于 isAsc 且 isAsc 非单个时必须抛明确 ServiceException 而不是裸下标越界 500");
        assertTrue(ex.getMessage().contains("排序"), ex.getMessage());
    }

    @Test
    void trailingCommaOrBlankDirectionIsRejectedInsteadOfSilentReuse() {
        PageQuery pq = new PageQuery();
        pq.setOrderByColumn("a,b");
        pq.setIsAsc("asc,");
        assertThrows(ServiceException.class, pq::build, "尾逗号产生空方向必须报错，不得被 split 吞掉后当成单方向静默复用");

        pq.setIsAsc("asc, ");
        assertThrows(ServiceException.class, pq::build, "纯空白方向必须报错");
    }

    @Test
    void uppercaseAndPaddedDirectionTokensAreNormalizedCaseInsensitively() {
        PageQuery pq = new PageQuery();
        pq.setOrderByColumn(" order_time , id ");
        pq.setIsAsc(" DESC , ASC ");
        Page<Object> page = pq.build();
        List<OrderItem> orders = page.orders();
        assertEquals(2, orders.size());
        assertEquals("order_time", orders.get(0).getColumn());
        assertFalse(orders.get(0).isAsc());
        assertEquals("id", orders.get(1).getColumn());
        assertTrue(orders.get(1).isAsc());
    }

    @Test
    void camelCaseSortColumnIsMappedToSnakeCaseColumnName() {
        PageQuery pq = new PageQuery();
        pq.setOrderByColumn("createTime, shopId, o.orderTime");
        pq.setIsAsc("desc");
        Page<Object> page = pq.build();
        List<OrderItem> orders = page.orders();
        assertEquals(3, orders.size());
        assertEquals("create_time", orders.get(0).getColumn(), "OrderItem 原样拼 SQL 列名，必须将驼峰转下划线避免 Unknown column");
        assertEquals("shop_id", orders.get(1).getColumn());
        assertEquals("o.order_time", orders.get(2).getColumn());
    }

    @Test
    void illegalCharactersOrSqlFragmentsInSortColumnAreRejectedExplicitly() {
        for (String bad : new String[]{"id; DROP TABLE o_order", "id desc, (SELECT 1)", "id`", "a--b"}) {
            PageQuery pq = new PageQuery();
            pq.setOrderByColumn(bad);
            pq.setIsAsc("asc");
            assertThrows(ServiceException.class, pq::build, "非法排序字段必须显式报错而非静默丢弃或透传：" + bad);
        }
    }

    @Test
    void singleDirectionAppliesToAllColumnsAndDefaultsRemainIntact() {
        PageQuery pq = new PageQuery();
        pq.setOrderByColumn("order_time,id");
        pq.setIsAsc("desc");
        Page<Object> page = pq.build();
        assertEquals(2, page.orders().size());
        assertEquals("order_time", page.orders().get(0).getColumn());
        assertEquals("id", page.orders().get(1).getColumn());
        assertFalse(page.orders().get(1).isAsc());

        PageQuery def = new PageQuery();
        def.setPageNum(0);
        def.setPageSize(500);
        Page<Object> defaultPage = def.build();
        assertEquals(1, defaultPage.getCurrent());
        assertEquals(200, defaultPage.getSize());
        assertEquals(1, defaultPage.orders().size());
        assertEquals("id", defaultPage.orders().get(0).getColumn());
        assertFalse(defaultPage.orders().get(0).isAsc());
    }
}
