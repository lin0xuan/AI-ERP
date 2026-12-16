package com.aierp.erp.ewaybill;

import com.aierp.mapper.OOrderMapper;
import com.aierp.mapper.OOrderShipWaybillMapper;
import com.aierp.model.entity.OOrder;
import com.aierp.service.PlatformEwaybillLocalService;
import com.aierp.service.impl.PlatformEwaybillLocalServiceImpl;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 取号落库事务的真实数据库集成测试（H2 MySQL 模式 + 真实 MyBatis-Plus Mapper + Spring 事务代理）：
 * - 订单回写成功、面单记录插入失败（唯一键冲突）时，订单更新必须由数据库事务完整回滚
 * - 正常路径下订单回写与面单记录写入一起提交
 * - 锁标识不匹配时条件更新 0 行，不写入面单记录
 */
class PlatformEwaybillTransactionIntegrationTest {

    private JdbcTemplate jdbc;
    private PlatformEwaybillLocalService service;

    @BeforeEach
    void setUp() throws Exception {
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:ewaybill_tx_" + System.nanoTime() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE o_order ("
                + "id VARCHAR(32) PRIMARY KEY, order_num VARCHAR(64), shop_id BIGINT, shop_type INT, merchant_id BIGINT, "
                + "ship_status INT, waybill_code VARCHAR(64), waybill_company VARCHAR(64), waybill_status INT, "
                + "waybill_lock_token VARCHAR(64), waybill_lock_time TIMESTAMP, update_time TIMESTAMP, update_by VARCHAR(64))");
        jdbc.execute("CREATE TABLE o_order_ship_waybill ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY, order_id VARCHAR(32), ship_order_id BIGINT, shop_id BIGINT, "
                + "shop_type INT, merchant_id BIGINT, waybill_order_id VARCHAR(64), waybill_code VARCHAR(64), "
                + "logistics_code VARCHAR(64), print_data VARCHAR(4000), sign VARCHAR(4000), params VARCHAR(4000), "
                + "status INT, create_time TIMESTAMP, create_by VARCHAR(64), update_time TIMESTAMP, update_by VARCHAR(64), "
                + "template_url VARCHAR(255), goods_detail CLOB, CONSTRAINT uk_waybill_code UNIQUE (waybill_code))");
        // 订单当前处于“取号中”占位状态，锁标识为 LOCK-TEST
        jdbc.update("INSERT INTO o_order (id, order_num, shop_id, shop_type, merchant_id, ship_status, waybill_status, "
                        + "waybill_lock_token, waybill_lock_time, update_by) VALUES (?,?,?,?,?,?,?,?,?,?)",
                "101", "SO101", 10L, 2, 1L, 0, 9, "LOCK-TEST", LocalDateTime.now(), "tester");

        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(OOrderMapper.class);
        configuration.addMapper(OOrderShipWaybillMapper.class);
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setConfiguration(configuration);
        SqlSessionFactory sqlSessionFactory = factoryBean.getObject();
        SqlSessionTemplate sqlSessionTemplate = new SqlSessionTemplate(sqlSessionFactory);

        PlatformEwaybillLocalServiceImpl target = new PlatformEwaybillLocalServiceImpl(
                sqlSessionTemplate.getMapper(OOrderMapper.class),
                sqlSessionTemplate.getMapper(OOrderShipWaybillMapper.class));
        DataSourceTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
        TransactionInterceptor interceptor = new TransactionInterceptor(
                transactionManager, new AnnotationTransactionAttributeSource());
        ProxyFactory proxyFactory = new ProxyFactory(target);
        proxyFactory.setInterfaces(PlatformEwaybillLocalService.class);
        proxyFactory.addAdvice(interceptor);
        service = (PlatformEwaybillLocalService) proxyFactory.getProxy();
    }

    private OOrder lockedOrder() {
        OOrder order = new OOrder();
        order.setId("101");
        order.setOrderNum("SO101");
        order.setShopId(10L);
        order.setShopType(2);
        order.setMerchantId(1L);
        return order;
    }

    @Test
    void realTransactionRollsBackOrderUpdateWhenWaybillInsertFails() {
        // 另一张历史面单已占用 YT999，触发 o_order_ship_waybill 的唯一键冲突，模拟面单记录插入失败
        jdbc.update("INSERT INTO o_order_ship_waybill (order_id, waybill_code, logistics_code, status) VALUES (?,?,?,?)",
                "999", "YT999", "YTO", 1);

        Exception ex = assertThrows(Exception.class, () -> service.commitWaybillCode(
                lockedOrder(), "YT999", "SO101", "圆通速递", "[]", "YTO", null,
                "LOCK-TEST", "tester", LocalDateTime.of(2026, 12, 17, 10, 0, 0)));
        assertTrue(ex.getMessage() != null, "应抛出真实数据库异常");

        // 订单回写在同事务中被回滚：运单号未写入、状态仍为“取号中”、锁标识保留
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT waybill_code, waybill_company, waybill_status, waybill_lock_token FROM o_order WHERE id=?", "101");
        assertNull(row.get("waybill_code"));
        assertNull(row.get("waybill_company"));
        assertEquals(9, ((Number) row.get("waybill_status")).intValue());
        assertEquals("LOCK-TEST", row.get("waybill_lock_token"));
        // 失败订单没有面单记录，预先存在的冲突记录也未受影响
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM o_order_ship_waybill WHERE order_id=?", Integer.class, "101"));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM o_order_ship_waybill WHERE order_id=?", Integer.class, "999"));
    }

    @Test
    void realTransactionCommitsOrderUpdateAndWaybillRecordTogether() {
        boolean committed = service.commitWaybillCode(
                lockedOrder(), "YT888", "SO101", "圆通速递", "[{\"name\":\"测试商品\"}]", "YTO", null,
                "LOCK-TEST", "tester", LocalDateTime.of(2026, 12, 17, 10, 0, 0));

        assertTrue(committed);
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT waybill_code, waybill_company, waybill_status, waybill_lock_token, waybill_lock_time, update_by "
                        + "FROM o_order WHERE id=?", "101");
        assertEquals("YT888", row.get("waybill_code"));
        assertEquals("圆通速递", row.get("waybill_company"));
        assertEquals(1, ((Number) row.get("waybill_status")).intValue());
        assertNull(row.get("waybill_lock_token"));
        assertNull(row.get("waybill_lock_time"));
        assertEquals("tester", row.get("update_by"));

        Map<String, Object> record = jdbc.queryForMap(
                "SELECT order_id, ship_order_id, shop_id, merchant_id, waybill_code, logistics_code, waybill_order_id, "
                        + "goods_detail, status, create_by FROM o_order_ship_waybill WHERE order_id=?", "101");
        assertEquals(0L, ((Number) record.get("ship_order_id")).longValue());
        assertEquals(10L, ((Number) record.get("shop_id")).longValue());
        assertEquals(1L, ((Number) record.get("merchant_id")).longValue());
        assertEquals("YT888", record.get("waybill_code"));
        assertEquals("YTO", record.get("logistics_code"));
        assertEquals("SO101", record.get("waybill_order_id"));
        assertEquals("[{\"name\":\"测试商品\"}]", record.get("goods_detail"));
        assertEquals(1, ((Number) record.get("status")).intValue());
        assertEquals("tester", record.get("create_by"));
    }

    @Test
    void commitReturnsFalseAndWritesNothingWhenLockTokenDoesNotMatch() {
        boolean committed = service.commitWaybillCode(
                lockedOrder(), "YT777", "SO101", "圆通速递", "[]", "YTO", null,
                "LOCK-OTHER", "tester", LocalDateTime.of(2026, 12, 17, 10, 0, 0));

        assertEquals(false, committed);
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT waybill_code, waybill_status, waybill_lock_token FROM o_order WHERE id=?", "101");
        assertNull(row.get("waybill_code"));
        assertEquals(9, ((Number) row.get("waybill_status")).intValue());
        assertEquals("LOCK-TEST", row.get("waybill_lock_token"));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM o_order_ship_waybill WHERE order_id=?", Integer.class, "101"));
    }
}