package com.aierp.erp.finance;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.erp.config.MybatisPlusConfig;
import com.aierp.mapper.FmsExpenseItemMapper;
import com.aierp.mapper.FmsExpenseMapper;
import com.aierp.model.entity.FmsExpense;
import com.aierp.model.entity.FmsExpenseItem;
import com.aierp.model.query.ExpenseApplicationQuery;
import com.aierp.service.impl.FmsExpenseServiceImpl;
import com.aierp.erp.testutil.TestSchemaLoader;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 7.2 FmsExpense 实体/DDL 契约、CRUD 明细同步与审批/支付状态原子性集成测试。
 * 真实 H2（MODE=MySQL）建表来自 docs/qihang-erp.sql 真实 DDL，不走内存 Map 假仓储。
 */
class FmsExpenseDdlAndStateIntegrationTest {

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("docs/qihang-erp.sql"))) {
            dir = dir.getParent();
        }
        assertNotNull(dir, "找不到仓库根目录");
        return dir;
    }

    private static JdbcTemplate newH2(String name) {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:" + name + "_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=15000",
                "sa", "");
        return new JdbcTemplate(ds);
    }

    /** 测试侧本地 DDL 清洗（不依赖被测的 TestSchemaLoader.toH2CreateTable），保留主键与 UNIQUE 约束。 */
    private static String localH2Create(String rawDdl, String table) {
        String[] lines = rawDdl.split("\\R");
        List<String> rows = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            String s = lines[i].strip();
            if (s.startsWith(")")) break;
            if (s.isEmpty()) continue;
            if (s.endsWith(",")) s = s.substring(0, s.length() - 1);
            String upper = s.toUpperCase();
            if (upper.startsWith("KEY ") || upper.startsWith("INDEX ")) continue;
            if (upper.startsWith("UNIQUE INDEX ") || upper.startsWith("UNIQUE KEY ")) {
                s = s.replaceFirst("(?i)^UNIQUE\\s+(INDEX|KEY)\\s+", "CONSTRAINT ");
                int open = s.indexOf('(');
                s = s.substring(0, open) + "UNIQUE " + s.substring(open);
            }
            s = s.replaceAll("(?i)\\s+CHARACTER SET\\s+\\w+", "")
                 .replaceAll("(?i)\\s+COLLATE\\s+\\w+", "")
                 .replaceAll("(?i)\\s+USING\\s+BTREE", "")
                 .replaceAll("(?i)\\s+COMMENT\\s+'(?:''|[^'])*'", "")
                 .replaceAll("(?i)\\s+ON\\s+UPDATE\\s+CURRENT_TIMESTAMP", "")
                 .replaceAll("(?i)(?<!`)\\b(longtext|mediumtext|tinytext|text|json)\\b(?!`)", "VARCHAR(10000)")
                 .replaceAll("(?i)(?<!`)\\benum\\([^)]*\\)(?!`)", "VARCHAR(64)")
                 .replaceAll("b'([01])'", "$1")
                 .replaceAll("(?i)\\btinyint\\s*\\(\\s*\\d+\\s*\\)", "INT")
                 .replaceAll("(?i)\\bint\\s*\\(\\s*\\d+\\s*\\)", "INT")
                 .replaceAll("(?i)\\bbigint\\s*\\(\\s*\\d+\\s*\\)", "BIGINT")
                 .replaceAll("(?i)\\bsmallint\\s*\\(\\s*\\d+\\s*\\)", "SMALLINT")
                 .replaceAll("(?i)\\bmediumint\\s*\\(\\s*\\d+\\s*\\)", "INT")
                 .replaceAll("(?i)\\s+(ASC|DESC)(?=\\))", "");
            rows.add(s);
        }
        return "CREATE TABLE `" + table + "` (\n  " + String.join(",\n  ", rows) + "\n)";
    }

    private record Env(JdbcTemplate jdbc, FmsExpenseServiceImpl service, FmsExpenseMapper expenseMapper) {}

    private static Env realEnv() throws Exception {
        Map<String, String> raw = TestSchemaLoader.loadCreateTables(Set.of("fms_expense", "fms_expense_item"));
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:fms_mp_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=15000",
                "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute(localH2Create(raw.get("fms_expense"), "fms_expense"));
        jdbc.execute(localH2Create(raw.get("fms_expense_item"), "fms_expense_item"));

        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(FmsExpenseMapper.class);
        configuration.addMapper(FmsExpenseItemMapper.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), FmsExpense.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), FmsExpenseItem.class);

        MybatisSqlSessionFactoryBean fb = new MybatisSqlSessionFactoryBean();
        fb.setDataSource(ds);
        fb.setConfiguration(configuration);
        fb.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor());
        SqlSessionFactory factory = fb.getObject();
        SqlSessionTemplate tpl = new SqlSessionTemplate(factory);
        FmsExpenseMapper expenseMapper = tpl.getMapper(FmsExpenseMapper.class);
        FmsExpenseItemMapper itemMapper = tpl.getMapper(FmsExpenseItemMapper.class);

        FmsExpenseServiceImpl service = new FmsExpenseServiceImpl();
        injectField(service, "baseMapper", expenseMapper);
        injectField(service, "expenseItemMapper", itemMapper);
        return new Env(jdbc, service, expenseMapper);
    }

    private static void injectField(Object target, String fieldName, Object value) throws Exception {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                f.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new IllegalStateException("字段不存在: " + fieldName + " on " + target.getClass());
    }

    @Test
    void expenseEntityColumnsMatchDdlAndTestSchemaLoaderConvertsUniqueIndexesForH2() throws Exception {
        Map<String, String> rawMap = TestSchemaLoader.loadCreateTables(Set.of("fms_expense", "fms_expense_item"));
        String rawExpense = rawMap.get("fms_expense");
        Set<String> ddlCols = TestSchemaLoader.parseColumns(rawExpense).keySet();
        Set<String> itemDdlCols = TestSchemaLoader.parseColumns(rawMap.get("fms_expense_item")).keySet();

        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), FmsExpense.class);
        TableInfo info = TableInfoHelper.getTableInfo(FmsExpense.class);
        Set<String> entityCols = new HashSet<>();
        if (info.getKeyColumn() != null) entityCols.add(info.getKeyColumn());
        for (TableFieldInfo f : info.getFieldList()) entityCols.add(f.getColumn());

        Set<String> unknown = new HashSet<>(entityCols);
        unknown.removeAll(ddlCols);
        assertTrue(unknown.isEmpty(), "FmsExpense 映射了 fms_expense DDL 中不存在的列: " + unknown);

        assertTrue(entityCols.containsAll(Set.of("create_by", "create_time", "update_time", "update_by", "approver",
                        "approval_time", "approval_remark", "payer")),
                "FmsExpense 必须映射 create_by/create_time/update_time/update_by 与审批/支付人员字段，实际映射=" + entityCols);
        assertFalse(hasField(FmsExpense.class, "createdBy") || hasField(FmsExpense.class, "createdTime")
                        || hasField(FmsExpense.class, "updatedTime"),
                "FmsExpense 不应保留 createdBy/createdTime/updatedTime 错配字段");

        TableInfo itemInfo = TableInfoHelper.getTableInfo(FmsExpenseItem.class);
        Set<String> itemEntityCols = new HashSet<>();
        itemEntityCols.add(itemInfo.getKeyColumn());
        for (TableFieldInfo f : itemInfo.getFieldList()) itemEntityCols.add(f.getColumn());
        assertTrue(itemDdlCols.containsAll(itemEntityCols), "FmsExpenseItem 映射了 DDL 不存在的列");

        // TestSchemaLoader 自身也必须能直接转换 fms_expense 的 UNIQUE INDEX 并在 H2 建表、真实执行唯一约束
        String converted = TestSchemaLoader.toH2CreateTable(rawExpense, "fms_expense");
        JdbcTemplate jdbc = newH2("tsl_unique");
        try {
            jdbc.execute(converted);
        } catch (Exception ex) {
            fail("TestSchemaLoader.toH2CreateTable 对 UNIQUE INDEX/INDEX 生成非法 H2 DDL: " + ex.getMessage(), ex);
        }
        jdbc.update("INSERT INTO fms_expense (expense_no, expense_type) VALUES ('EXP-UNIQUE-1', 1)");
        assertThrows(org.springframework.dao.DataAccessException.class, () ->
                jdbc.update("INSERT INTO fms_expense (expense_no, expense_type) VALUES ('EXP-UNIQUE-1', 1)"),
                "TestSchemaLoader 转换后必须保留 uk_expense_no 唯一约束，不能静默丢弃");

    }

    private static boolean hasField(Class<?> type, String name) {
        try {
            type.getDeclaredField(name);
            return true;
        } catch (NoSuchFieldException e) {
            return false;
        }
    }

    @Test
    void expenseCrudPersistsCreateTimeAndOrderCountAndEmptyItemListClearsOldItems() throws Exception {
        Env env = realEnv();
        FmsExpense e = new FmsExpense();
        e.setExpenseType(1); // 1 日常支出 -> 待审批 status=2
        e.setAmount(new BigDecimal("88.50"));
        e.setApplicant("张三");
        e.setPayee("某某供应商");
        e.setExpenseDate(LocalDateTime.of(2026, 12, 30, 9, 0));

        FmsExpenseItem i1 = new FmsExpenseItem();
        i1.setOrderNo("SO-1");
        i1.setAmount(new BigDecimal("50.00"));
        FmsExpenseItem i2 = new FmsExpenseItem();
        i2.setOrderNo("SO-2");
        i2.setAmount(new BigDecimal("38.50"));

        try {
            assertTrue(env.service().addExpense(e, Arrays.asList(i1, i2)));
        } catch (Exception ex) {
            fail("addExpense 写入与 DDL 不一致（如 created_time/created_by 列不存在）: " + ex.getMessage(), ex);
        }
        assertNotNull(e.getId());
        Map<String, Object> row = env.jdbc().queryForMap("SELECT * FROM fms_expense WHERE id = ?", e.getId());
        assertNotNull(row.get("create_time"), "create_time 必须真实写入数据库");
        assertEquals(2, ((Number) row.get("status")).intValue());
        assertEquals(2, ((Number) row.get("order_count")).intValue());
        assertEquals(2L, env.jdbc().queryForObject(
                "SELECT COUNT(*) FROM fms_expense_item WHERE expense_id = ?", Long.class, e.getId()));

        // 查询分页不应因 created_time 排序列名不存在而报错
        try {
            PageResult<FmsExpense> page = env.service().queryPageList(new ExpenseApplicationQuery(), new PageQuery());
            assertEquals(1, page.getTotal());
        } catch (Exception ex) {
            fail("queryPageList 排序/映射与 DDL 不符（应使用 create_time 而非 created_time）: " + ex.getMessage(), ex);
        }

        // 明细更新为空列表：必须清空旧明细，order_count 同步为 0，update_time 落库
        FmsExpense upd = new FmsExpense();
        upd.setId(e.getId());
        upd.setRemark("清空明细");
        try {
            assertTrue(env.service().updateExpense(upd, new ArrayList<>()));
        } catch (Exception ex) {
            fail("updateExpense 失败（如 updated_time 列不存在）: " + ex.getMessage(), ex);
        }
        assertEquals(0L, env.jdbc().queryForObject(
                "SELECT COUNT(*) FROM fms_expense_item WHERE expense_id = ?", Long.class, e.getId()),
                "items 传入空列表时也必须删除旧明细，不能残留孤儿明细");
        Map<String, Object> rowAfter = env.jdbc().queryForMap("SELECT * FROM fms_expense WHERE id = ?", e.getId());
        assertEquals(0, ((Number) rowAfter.get("order_count")).intValue());
        assertNotNull(rowAfter.get("update_time"), "update_time 必须写入真实数据库列");

        // items 传 null（不调整明细）时不得把 order_count 清零
        FmsExpense remarkOnly = new FmsExpense();
        remarkOnly.setId(e.getId());
        remarkOnly.setRemark("仅改备注");
        FmsExpenseItem i3 = new FmsExpenseItem();
        i3.setOrderNo("SO-3");
        i3.setAmount(new BigDecimal("10.00"));
        assertTrue(env.service().updateExpense(remarkOnly, List.of(i3)));
        assertTrue(env.service().updateExpense(remarkOnly, null));
        assertEquals(1L, env.jdbc().queryForObject(
                "SELECT COUNT(*) FROM fms_expense_item WHERE expense_id = ?", Long.class, e.getId()),
                "items 为 null 时不应清空已有明细");
        assertEquals(1, ((Number) env.jdbc().queryForObject(
                "SELECT order_count FROM fms_expense WHERE id = ?", Integer.class, e.getId())).intValue(),
                "items 为 null 时不应把 order_count 重置为 0");
    }

    @Test
    void approveAndPayPersistApproverPayerAndTransitionsAreAtomicUnderConcurrency() throws Exception {
        Env env = realEnv();
        FmsExpense e = new FmsExpense();
        e.setExpenseType(1);
        e.setAmount(new BigDecimal("199.00"));
        try {
            assertTrue(env.service().addExpense(e, List.of()));
        } catch (Exception ex) {
            fail("approve 前置 addExpense 在真实 DDL 表上写入失败（FmsExpense 列与 DDL 不一致）: " + ex.getMessage(), ex);
        }
        Long id = e.getId();

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        ConcurrentLinkedQueue<Boolean> results = new ConcurrentLinkedQueue<>();
        try {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        go.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    results.add(env.service().approveExpense(id, "approver-" + idx));
                });
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        long trueCount = results.stream().filter(Boolean::booleanValue).count();
        assertEquals(1L, trueCount, "并发审批同一待审批费用单，必须只有 1 个线程 CAS 成功");
        Map<String, Object> approved = env.jdbc().queryForMap("SELECT * FROM fms_expense WHERE id = ?", id);
        assertEquals(3, ((Number) approved.get("status")).intValue());
        assertNotNull(approved.get("approver"), "审批人姓名必须写入 approver 列，不能在参数里被丢弃");
        assertTrue(String.valueOf(approved.get("approver")).startsWith("approver-"));
        assertNotNull(approved.get("approval_time"), "approval_time 必须落库");

        // 已审批状态重复审批返回 false
        assertFalse(env.service().approveExpense(id, "second"));

        assertTrue(env.service().payExpense(id, "出纳王五"));
        Map<String, Object> paid = env.jdbc().queryForMap("SELECT * FROM fms_expense WHERE id = ?", id);
        assertEquals(5, ((Number) paid.get("status")).intValue());
        assertEquals("出纳王五", paid.get("payer"), "支付人必须写入 payer 列");
        assertNotNull(paid.get("paid_time"));
        assertFalse(env.service().payExpense(id, "重复支付"), "已支付单据不得重复支付");
        assertEquals("出纳王五", env.jdbc().queryForObject("SELECT payer FROM fms_expense WHERE id = ?", String.class, id));
    }
}
