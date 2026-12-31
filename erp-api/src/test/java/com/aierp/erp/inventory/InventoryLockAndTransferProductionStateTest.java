package com.aierp.erp.inventory;

import com.aierp.erp.config.MybatisPlusConfig;
import com.aierp.erp.config.SchedulerPoolConfig;
import com.aierp.mapper.GoodsInventoryLockMapper;
import com.aierp.mapper.GoodsInventoryTransferMapper;
import com.aierp.model.entity.GoodsInventoryLock;
import com.aierp.model.entity.GoodsInventoryTransfer;
import com.aierp.service.impl.GoodsInventoryLockServiceImpl;
import com.aierp.service.impl.GoodsInventoryTransferServiceImpl;
import com.aierp.common.task.SchedulingConfiguration;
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
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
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
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 7.5 库存锁定/调拨孤岛生产化（补建表 DDL + 迁移挂载 + 原子 CAS 状态机 + 过期释放 + 幂等释放），
 * 以及 7.7 动态调度孤儿骨架清理、PddOrder 死实体清理、main 源码 printStackTrace 清理。
 */
class InventoryLockAndTransferProductionStateTest {

    /** 规范化 DDL（与 GREEN 写入 docs/migrations/20261231_inventory_lock_transfer.sql 及基线 SQL 保持一致口径）。 */
    private static final String LOCK_TABLE_DDL = """
            CREATE TABLE `o_goods_inventory_lock` (
              `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
              `lock_no` varchar(64) NOT NULL COMMENT '锁定单号',
              `source_type` int NOT NULL COMMENT '来源类型：1-调拨审批锁定, 2-临时锁定',
              `source_id` bigint NOT NULL COMMENT '来源单据ID',
              `batch_id` bigint NOT NULL COMMENT '商品批次ID',
              `lock_quantity` int NOT NULL DEFAULT 0 COMMENT '锁定数量',
              `status` int NOT NULL DEFAULT 1 COMMENT '状态：1-锁定中, 2-已释放, 3-已取消/过期释放',
              `expire_time` datetime NULL DEFAULT NULL COMMENT '过期时间（临时锁默认30分钟）',
              `created_time` datetime NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
              `updated_time` datetime NULL DEFAULT NULL COMMENT '更新时间',
              PRIMARY KEY (`id`),
              UNIQUE KEY `uk_lock_no` (`lock_no`),
              KEY `idx_batch_status` (`batch_id`, `status`),
              KEY `idx_source` (`source_type`, `source_id`),
              KEY `idx_status_expire` (`status`, `expire_time`)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='库存锁定表';
            """;

    private static final String TRANSFER_TABLE_DDL = """
            CREATE TABLE `o_goods_inventory_transfer` (
              `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
              `apply_no` varchar(64) NOT NULL COMMENT '申请单号',
              `from_shop_id` bigint NULL DEFAULT NULL COMMENT '申请方门店ID（调入方）',
              `to_shop_id` bigint NULL DEFAULT NULL COMMENT '目标门店ID（调出方）',
              `batch_id` bigint NOT NULL COMMENT '申请调拨的批次ID',
              `sku_id` bigint NOT NULL COMMENT 'SKU ID',
              `apply_quantity` int NOT NULL DEFAULT 0 COMMENT '申请数量',
              `status` int NOT NULL DEFAULT 1 COMMENT '状态：1-待审批, 2-已批准待出库, 3-已驳回, 4-已出库待入库, 5-已完成, 6-已取消',
              `expected_time` datetime NULL DEFAULT NULL COMMENT '期望完成时间',
              `reason` varchar(500) NULL DEFAULT NULL COMMENT '申请理由',
              `approval_remark` varchar(500) NULL DEFAULT NULL COMMENT '审批备注',
              `approved_by` varchar(64) NULL DEFAULT NULL COMMENT '审批人',
              `approved_time` datetime NULL DEFAULT NULL COMMENT '审批时间',
              `outbound_time` datetime NULL DEFAULT NULL COMMENT '调出方出库时间',
              `inbound_time` datetime NULL DEFAULT NULL COMMENT '调入方入库时间',
              `outbound_id` bigint NULL DEFAULT NULL COMMENT '出库单ID',
              `inbound_id` bigint NULL DEFAULT NULL COMMENT '入库单ID',
              `created_by` varchar(64) NULL DEFAULT NULL COMMENT '创建人',
              `created_time` datetime NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
              `updated_time` datetime NULL DEFAULT NULL COMMENT '更新时间',
              PRIMARY KEY (`id`),
              UNIQUE KEY `uk_apply_no` (`apply_no`),
              KEY `idx_from_shop_status` (`from_shop_id`, `status`),
              KEY `idx_to_shop_status` (`to_shop_id`, `status`),
              KEY `idx_sku_status` (`sku_id`, `status`),
              KEY `idx_batch_id` (`batch_id`)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='跨门店库存调拨申请表';
            """;

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("docs/qihang-erp.sql"))) {
            dir = dir.getParent();
        }
        assertNotNull(dir, "找不到仓库根目录");
        return dir;
    }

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
                 .replaceAll("(?i)\\btinyint\\s*\\(\\s*\\d+\\s*\\)", "INT")
                 .replaceAll("(?i)\\bint\\s*\\(\\s*\\d+\\s*\\)", "INT")
                 .replaceAll("(?i)\\bbigint\\s*\\(\\s*\\d+\\s*\\)", "BIGINT")
                 .replaceAll("(?i)\\bsmallint\\s*\\(\\s*\\d+\\s*\\)", "SMALLINT")
                 .replaceAll("(?i)\\s+(ASC|DESC)(?=\\))", "");
            rows.add(s);
        }
        return "CREATE TABLE `" + table + "` (\n  " + String.join(",\n  ", rows) + "\n)";
    }

    private record InvEnv(JdbcTemplate jdbc, GoodsInventoryLockServiceImpl lockService,
                          GoodsInventoryTransferServiceImpl transferService) {}

    private static InvEnv realEnv() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:inv_lock_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=15000",
                "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute(localH2Create(LOCK_TABLE_DDL, "o_goods_inventory_lock"));
        jdbc.execute(localH2Create(TRANSFER_TABLE_DDL, "o_goods_inventory_transfer"));

        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(GoodsInventoryLockMapper.class);
        configuration.addMapper(GoodsInventoryTransferMapper.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), GoodsInventoryLock.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), GoodsInventoryTransfer.class);
        MybatisSqlSessionFactoryBean fb = new MybatisSqlSessionFactoryBean();
        fb.setDataSource(ds);
        fb.setConfiguration(configuration);
        fb.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor());
        SqlSessionFactory factory = fb.getObject();
        SqlSessionTemplate tpl = new SqlSessionTemplate(factory);
        GoodsInventoryLockMapper lockMapper = tpl.getMapper(GoodsInventoryLockMapper.class);
        GoodsInventoryTransferMapper transferMapper = tpl.getMapper(GoodsInventoryTransferMapper.class);

        GoodsInventoryLockServiceImpl lockSvc = new GoodsInventoryLockServiceImpl();
        injectField(lockSvc, "baseMapper", lockMapper);
        GoodsInventoryTransferServiceImpl transferSvc = new GoodsInventoryTransferServiceImpl(lockSvc);
        injectField(transferSvc, "baseMapper", transferMapper);
        return new InvEnv(jdbc, lockSvc, transferSvc);
    }

    private static void injectField(Object target, String fieldName, Object value) throws Exception {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                f.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new IllegalStateException("字段不存在: " + fieldName + " on " + target.getClass());
    }

    private static int constOf(String name) throws Exception {
        try {
            Field f = GoodsInventoryTransfer.class.getField(name);
            return f.getInt(null);
        } catch (NoSuchFieldException e) {
            return fail("GoodsInventoryTransfer 缺少状态常量 " + name + "（状态码冲突治理必须显式定义统一常量）", e);
        }
    }

    private static GoodsInventoryTransfer newTransfer(int qty) {
        GoodsInventoryTransfer t = new GoodsInventoryTransfer();
        t.setFromShopId(101L);
        t.setToShopId(102L);
        t.setBatchId(5001L);
        t.setSkuId(7001L);
        t.setApplyQuantity(qty);
        t.setReason("门店补货调拨");
        t.setCreatedBy("shop-keeper");
        return t;
    }

    private static boolean callApply(GoodsInventoryTransferServiceImpl svc, GoodsInventoryTransfer t) {
        try {
            return svc.applyTransfer(t);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static int statusOf(InvEnv env, Long id) {
        Integer s = env.jdbc().queryForObject("SELECT status FROM o_goods_inventory_transfer WHERE id = ?", Integer.class, id);
        return s == null ? -999 : s;
    }

    private static long activeLocksFor(InvEnv env, Long transferId) {
        Long n = env.jdbc().queryForObject(
                "SELECT COUNT(*) FROM o_goods_inventory_lock WHERE source_id = ? AND source_type = 1 AND status = 1",
                Long.class, transferId);
        return n == null ? 0L : n;
    }

    @Test
    void orphanPollableInterfaceRemovedSchedulingConfigHasNoSchedulerBeansAndPrintStackTraceCleaned() throws Exception {
        List<String> problems = new ArrayList<>();
        try {
            Class.forName("com.aierp.common.task.IPollableService");
            problems.add("孤儿动态调度接口 IPollableService 仍然存在（全仓 0 实现 0 调用）");
        } catch (ClassNotFoundException expected) {
            // GREEN 期望已删除
        }

        Set<String> beanNames = Arrays.stream(SchedulingConfiguration.class.getDeclaredMethods())
                .map(Method::getName).collect(Collectors.toSet());
        for (String bad : List.of("taskExecutor", "taskScheduler", "threadPoolTaskExecutor", "threadPoolTaskScheduler")) {
            if (beanNames.contains(bad)) {
                problems.add("SchedulingConfiguration 仍声明 Bean 方法 " + bad + "，与 SchedulerPoolConfig 冲突");
            }
        }
        if (AnnotatedElementUtils.hasAnnotation(SchedulingConfiguration.class, EnableAsync.class) == false) {
            problems.add("精简后的 SchedulingConfiguration 必须保留 @EnableAsync");
        }
        if (AnnotatedElementUtils.hasAnnotation(SchedulingConfiguration.class, EnableScheduling.class) == false) {
            problems.add("SchedulingConfiguration 必须保留 @EnableScheduling");
        }

        // 真实 Spring 容器同时加载 common SchedulingConfiguration + erp SchedulerPoolConfig 且禁止 Bean 覆盖
        try {
            AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
            ctx.setAllowBeanDefinitionOverriding(false);
            ctx.register(SchedulingConfiguration.class, SchedulerPoolConfig.class);
            try {
                ctx.refresh();
                ThreadPoolTaskScheduler ts = ctx.getBean("taskScheduler", ThreadPoolTaskScheduler.class);
                if (!"erp-scheduler-".equals(ts.getThreadNamePrefix())) {
                    problems.add("主 taskScheduler 必须来自 SchedulerPoolConfig（prefix=erp-scheduler-），实际=" + ts.getThreadNamePrefix());
                }
            } catch (Exception ex) {
                problems.add("SchedulingConfiguration 与 SchedulerPoolConfig 同时注册发生 Bean 冲突: " + ex.getMessage());
            } finally {
                ctx.close();
            }
        } catch (Exception e) {
            problems.add("检查 Spring 容器 Bean 冲突时发生异常: " + e.getMessage());
        }

        Path pdd = repoRoot().resolve("model/src/main/java/com/aierp/model/entity/PddOrder.java");
        if (Files.exists(pdd)) {
            problems.add("无调用孤儿实体 PddOrder.java 仍然存在（oms_pdd_order 未接线死模型）");
        }

        for (String rel : List.of(
                "erp-api/src/main/java/com/aierp/erp/serviceImpl/InventorySalesAnalyzer.java",
                "service/src/main/java/com/aierp/service/utils/poi/ExcelUtil.java")) {
            String src = Files.readString(repoRoot().resolve(rel), StandardCharsets.UTF_8);
            if (src.contains(".printStackTrace(")) {
                problems.add(rel + " 仍残留 printStackTrace 调用（应改 SLF4J 日志）");
            }
        }

        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void lockAndTransferTablesPresentInBaselineMigrationAndComposeAndMatchEntities() throws Exception {
        Map<String, String> raw;
        try {
            raw = TestSchemaLoader.loadCreateTables(Set.of("o_goods_inventory_lock", "o_goods_inventory_transfer"));
        } catch (IllegalArgumentException e) {
            fail("docs/qihang-erp.sql 缺少库存锁/调拨正式建表 DDL: " + e.getMessage(), e);
            return;
        }

        // 生产基线 DDL 经 TestSchemaLoader 转换后在 H2 直接建表成功，且 lock_no / apply_no 唯一约束生效
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:ddl_chk_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", ""));
        for (String t : List.of("o_goods_inventory_lock", "o_goods_inventory_transfer")) {
            try {
                jdbc.execute(TestSchemaLoader.toH2CreateTable(raw.get(t), t));
            } catch (Exception ex) {
                fail("基线 DDL " + t + " 无法经 TestSchemaLoader 在 H2 建表: " + ex.getMessage(), ex);
            }
        }
        jdbc.update("INSERT INTO o_goods_inventory_lock (lock_no, source_type, source_id, batch_id, lock_quantity, status) VALUES ('LK1', 1, 1, 1, 1, 1)");
        assertThrows(DataAccessException.class, () ->
                jdbc.update("INSERT INTO o_goods_inventory_lock (lock_no, source_type, source_id, batch_id, lock_quantity, status) VALUES ('LK1', 1, 1, 1, 1, 1)"),
                "lock_no 必须有数据库唯一约束防重复锁单");
        jdbc.update("INSERT INTO o_goods_inventory_transfer (apply_no, batch_id, sku_id, apply_quantity, status) VALUES ('AP1', 1, 1, 1, 1)");
        assertThrows(DataAccessException.class, () ->
                jdbc.update("INSERT INTO o_goods_inventory_transfer (apply_no, batch_id, sku_id, apply_quantity, status) VALUES ('AP1', 1, 1, 1, 1)"),
                "apply_no 必须有数据库唯一约束");

        // 迁移文件存在且挂入 docker-compose
        List<Path> migrations;
        try (Stream<Path> s = Files.list(repoRoot().resolve("docs/migrations"))) {
            migrations = s.filter(p -> p.toString().endsWith(".sql")).collect(Collectors.toList());
        }
        Path foundMigration = null;
        for (Path m : migrations) {
            String txt = Files.readString(m, StandardCharsets.UTF_8);
            if (txt.contains("CREATE TABLE IF NOT EXISTS `o_goods_inventory_lock`")
                    && txt.contains("CREATE TABLE IF NOT EXISTS `o_goods_inventory_transfer`")) {
                foundMigration = m;
                break;
            }
        }
        assertNotNull(foundMigration, "docs/migrations 中必须有幂等创建两张表的迁移 SQL（CREATE TABLE IF NOT EXISTS）");
        String compose = Files.readString(repoRoot().resolve("docker-compose.yml"), StandardCharsets.UTF_8);
        assertTrue(compose.contains(foundMigration.getFileName().toString()),
                "docker-compose.yml 必须挂载该迁移 SQL，实际文件名=" + foundMigration.getFileName());

        // 实体映射列与真实 DDL 完全一致
        Set<String> lockDdlCols = TestSchemaLoader.parseColumns(raw.get("o_goods_inventory_lock")).keySet();
        Set<String> transferDdlCols = TestSchemaLoader.parseColumns(raw.get("o_goods_inventory_transfer")).keySet();
        assertEntityColsMatchTable(GoodsInventoryLock.class, lockDdlCols);
        assertEntityColsMatchTable(GoodsInventoryTransfer.class, transferDdlCols);
    }

    private static void assertEntityColsMatchTable(Class<?> cls, Set<String> ddlCols) {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), cls);
        TableInfo info = TableInfoHelper.getTableInfo(cls);
        Set<String> cols = new HashSet<>();
        cols.add(info.getKeyColumn());
        for (TableFieldInfo f : info.getFieldList()) cols.add(f.getColumn());
        Set<String> diff = new HashSet<>(cols);
        diff.removeAll(ddlCols);
        assertTrue(diff.isEmpty(), cls.getSimpleName() + " 映射了 DDL 不存在的列: " + diff);
    }

    @Test
    void lockValidationTemporaryTtlReleaseIdempotencyAndExpiredAutoReleaseWorkOnH2() throws Exception {
        InvEnv env = realEnv();
        GoodsInventoryLockServiceImpl svc = env.lockService();

        assertThrows(IllegalArgumentException.class, () -> svc.lockInventory(1L, 0, 10L, 2),
                "锁定数量 0 必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> svc.lockInventory(1L, -5, 10L, 2),
                "锁定数量为负必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> svc.lockInventory(1L, null, 10L, 2),
                "锁定数量为 null 必须拒绝");

        String tmpNo = svc.lockInventory(1L, 5, 10L, 2);
        assertNotNull(tmpNo);
        Map<String, Object> tmpRow = env.jdbc().queryForMap("SELECT * FROM o_goods_inventory_lock WHERE lock_no = ?", tmpNo);
        assertEquals(1, ((Number) tmpRow.get("status")).intValue());
        assertNotNull(tmpRow.get("expire_time"), "临时锁（sourceType=2）必须设置默认过期时间，不能永久占用库存");
        LocalDateTime exp = ((Timestamp) tmpRow.get("expire_time")).toLocalDateTime();
        LocalDateTime now = LocalDateTime.now();
        assertTrue(exp.isAfter(now.plusMinutes(20)) && exp.isBefore(now.plusMinutes(40)),
                "临时锁默认有效期应为约 30 分钟，实际 expire_time=" + exp);
        assertNotNull(tmpRow.get("created_time"), "created_time 必须落库");

        String formalNo = svc.lockInventory(1L, 3, 11L, 1);
        Map<String, Object> formalRow = env.jdbc().queryForMap("SELECT * FROM o_goods_inventory_lock WHERE lock_no = ?", formalNo);
        assertNull(formalRow.get("expire_time"), "调拨正式锁（sourceType=1）绑定审批单据，不应 30 分钟自动过期");
        assertNotNull(formalRow.get("created_time"));

        assertTrue(svc.releaseLock(tmpNo), "首次释放锁定中的临时锁应成功");
        assertEquals(2, env.jdbc().queryForObject("SELECT status FROM o_goods_inventory_lock WHERE lock_no = ?", Integer.class, tmpNo));
        assertFalse(svc.releaseLock(tmpNo), "已释放的锁重复释放必须返回 false（原子条件更新幂等），不能重复成功");
        assertFalse(svc.releaseLock("NO-SUCH-LOCK"));

        // 过期自动释放必须真正执行 SQL：过期 status=1 -> 3（取消/过期释放），未过期保持 1，已释放保持 2
        env.jdbc().update("INSERT INTO o_goods_inventory_lock (lock_no, source_type, source_id, batch_id, lock_quantity, status, expire_time, created_time) VALUES (?,2,99,1,2,1,?,?)",
                "EXP-OLD", Timestamp.valueOf(now.minusMinutes(5)), Timestamp.valueOf(now.minusHours(1)));
        env.jdbc().update("INSERT INTO o_goods_inventory_lock (lock_no, source_type, source_id, batch_id, lock_quantity, status, expire_time, created_time) VALUES (?,2,98,1,2,1,?,?)",
                "EXP-KEEP", Timestamp.valueOf(now.plusMinutes(15)), Timestamp.valueOf(now));
        svc.autoReleaseExpiredLocks();
        assertEquals(3, env.jdbc().queryForObject("SELECT status FROM o_goods_inventory_lock WHERE lock_no = 'EXP-OLD'", Integer.class),
                "autoReleaseExpiredLocks 必须实际更新过期锁定记录状态为 3，不能构造 wrapper 后空操作");
        assertEquals(1, env.jdbc().queryForObject("SELECT status FROM o_goods_inventory_lock WHERE lock_no = 'EXP-KEEP'", Integer.class));
        assertEquals(2, env.jdbc().queryForObject("SELECT status FROM o_goods_inventory_lock WHERE lock_no = ?", Integer.class, tmpNo));

        GoodsInventoryLock manual = new GoodsInventoryLock();
        manual.setBatchId(88L);
        manual.setLockQuantity(2);
        manual.setSourceType(2);
        manual.setSourceId(88L);
        assertTrue(svc.addLock(manual));
        assertNotNull(env.jdbc().queryForObject("SELECT created_time FROM o_goods_inventory_lock WHERE id = ?", Timestamp.class, manual.getId()),
                "addLock 也必须写 created_time");
    }

    @Test
    void lockReleaseIsAtomicAcrossEightConcurrentReleasers() throws Exception {
        InvEnv env = realEnv();
        GoodsInventoryLockServiceImpl svc = env.lockService();
        String no = svc.lockInventory(2L, 4, 20L, 2);
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        ConcurrentLinkedQueue<Boolean> results = new ConcurrentLinkedQueue<>();
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    try { go.await(3, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    results.add(svc.releaseLock(no));
                });
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1L, results.stream().filter(Boolean::booleanValue).count(),
                "8 线程并发释放同一把锁只能有 1 个线程成功");
        assertEquals(2, env.jdbc().queryForObject("SELECT status FROM o_goods_inventory_lock WHERE lock_no = ?", Integer.class, no));
    }

    @Test
    void transferStateMachineStatusesAreDistinctGuardsEnforcedAndConcurrentApprovalLocksOnce() throws Exception {
        int pending = constOf("STATUS_PENDING");
        int approved = constOf("STATUS_APPROVED");
        int rejected = constOf("STATUS_REJECTED");
        int outbound = constOf("STATUS_OUTBOUND");
        int completed = constOf("STATUS_COMPLETED");
        int cancelled = constOf("STATUS_CANCELLED");
        assertEquals(6, Set.of(pending, approved, rejected, outbound, completed, cancelled).size(),
                "待审批/已批准/已驳回/已出库/已完成/已取消 六个状态码必须互不冲突（原 5 同时表示已完成和已取消）");
        assertEquals(5, completed, "向后兼容：已完成沿用历史码 5，取消改用新码 6");
        assertEquals(6, cancelled);

        InvEnv env = realEnv();
        GoodsInventoryTransferServiceImpl svc = env.transferService();

        assertFalse(callApply(svc, newTransfer(0)), "申请数量为 0 的调拨单不得受理");
        assertFalse(callApply(svc, newTransfer(-3)), "申请数量为负的调拨单不得受理");
        Long initialCount = env.jdbc().queryForObject("SELECT COUNT(*) FROM o_goods_inventory_transfer", Long.class);
        assertEquals(0L, initialCount, "非法申请不得落库");

        // 1. 正常全生命周期 + 重复审批拒绝 + 出库释放锁
        GoodsInventoryTransfer t1 = newTransfer(5);
        assertTrue(svc.applyTransfer(t1));
        assertEquals(pending, statusOf(env, t1.getId()));
        assertNotNull(t1.getApplyNo(), "apply_no 必须生成");

        assertTrue(svc.approveTransfer(t1.getId(), true, "同意调拨", "leader-a"));
        assertEquals(approved, statusOf(env, t1.getId()));
        assertEquals(1L, activeLocksFor(env, t1.getId()), "审批通过后必须生成 1 条库存锁定记录");
        Map<String, Object> t1Row = env.jdbc().queryForMap("SELECT * FROM o_goods_inventory_transfer WHERE id = ?", t1.getId());
        assertEquals("leader-a", t1Row.get("approved_by"));
        assertEquals("同意调拨", t1Row.get("approval_remark"));
        assertNotNull(t1Row.get("approved_time"));

        assertFalse(svc.approveTransfer(t1.getId(), true, "重复审批", "leader-b"),
                "已批准的调拨单不得重复审批通过并重复锁库存");
        assertEquals(1L, activeLocksFor(env, t1.getId()), "重复审批不得再生成额外库存锁");

        assertTrue(svc.confirmOutbound(t1.getId(), "out-op"));
        assertEquals(outbound, statusOf(env, t1.getId()));
        assertNotNull(env.jdbc().queryForObject("SELECT outbound_time FROM o_goods_inventory_transfer WHERE id = ?", Timestamp.class, t1.getId()));
        assertEquals(0L, activeLocksFor(env, t1.getId()), "出库完成后原调拨库存锁必须释放（出库完成）");
        assertEquals(1, env.jdbc().queryForObject("SELECT COUNT(*) FROM o_goods_inventory_lock WHERE source_id = ? AND source_type = 1 AND status = 2", Integer.class, t1.getId()).intValue(),
                "出库后该调拨单的 1 条锁记录应转为 status=2 已释放");

        assertTrue(svc.confirmInbound(t1.getId(), "in-op"));
        assertEquals(completed, statusOf(env, t1.getId()));
        assertNotNull(env.jdbc().queryForObject("SELECT inbound_time FROM o_goods_inventory_transfer WHERE id = ?", Timestamp.class, t1.getId()));
        assertFalse(svc.cancelTransfer(t1.getId()), "已完成的调拨单不得被取消");
        assertEquals(completed, statusOf(env, t1.getId()));

        // 2. 驳回流程不得取消，取消使用独立状态码 6 而非 5
        GoodsInventoryTransfer t2 = newTransfer(4);
        assertTrue(svc.applyTransfer(t2));
        assertTrue(svc.approveTransfer(t2.getId(), false, "库存不足驳回", "leader-c"));
        assertEquals(rejected, statusOf(env, t2.getId()));
        assertEquals(0L, activeLocksFor(env, t2.getId()), "审批驳回不得锁库存");
        assertFalse(svc.cancelTransfer(t2.getId()), "已驳回单据不在可取消状态集合（1/2）内，必须拒绝取消");
        assertEquals(rejected, statusOf(env, t2.getId()));

        // 3. 待审批取消与已批准取消（释放库存锁）
        GoodsInventoryTransfer t3 = newTransfer(2);
        assertTrue(svc.applyTransfer(t3));
        assertTrue(svc.cancelTransfer(t3.getId()), "待审批单允许取消");
        assertEquals(cancelled, statusOf(env, t3.getId()), "取消必须落到 STATUS_CANCELLED=6，不能与已完成 5 撞码");

        GoodsInventoryTransfer t4 = newTransfer(2);
        assertTrue(svc.applyTransfer(t4));
        assertTrue(svc.approveTransfer(t4.getId(), true, "同意", "leader"));
        assertEquals(1L, activeLocksFor(env, t4.getId()));
        assertTrue(svc.cancelTransfer(t4.getId()));
        assertEquals(cancelled, statusOf(env, t4.getId()));
        assertEquals(0L, activeLocksFor(env, t4.getId()), "取消已批准调拨必须释放全部该单据有效库存锁");

        // 4. 已出库在途单据严禁取消
        GoodsInventoryTransfer t5 = newTransfer(2);
        assertTrue(svc.applyTransfer(t5));
        assertTrue(svc.approveTransfer(t5.getId(), true, "同意", "leader"));
        assertTrue(svc.confirmOutbound(t5.getId(), "out"));
        assertFalse(svc.cancelTransfer(t5.getId()), "已出库在途（status=4）调拨严禁直接取消，避免货已出库但单被取消");
        assertEquals(outbound, statusOf(env, t5.getId()));

        // 5. 8 线程并发审批同一待审批调拨：只能 1 次成功、只锁 1 次库存
        GoodsInventoryTransfer race = newTransfer(3);
        assertTrue(svc.applyTransfer(race));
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
                    try { go.await(3, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    results.add(svc.approveTransfer(race.getId(), true, "并发审批", "approver-" + idx));
                });
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1L, results.stream().filter(Boolean::booleanValue).count(),
                "并发审批同一调拨单只能有一个 CAS 成功");
        assertEquals(approved, statusOf(env, race.getId()));
        assertEquals(1L, activeLocksFor(env, race.getId()), "并发审批只能产生 1 条有效库存锁");
    }
}
