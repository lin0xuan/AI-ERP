package com.aierp.erp.aftersale;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.erp.config.MybatisPlusConfig;
import com.aierp.mapper.ErpSalesOrderAfterMapper;
import com.aierp.mapper.OOrderMapper;
import com.aierp.model.entity.ErpSalesAfter;
import com.aierp.model.entity.OOrder;
import com.aierp.request.RefundSearchRequest;
import com.aierp.service.ErpSalesAfterService;
import com.aierp.service.OOrderService;
import com.aierp.service.ORefundService;
import com.aierp.service.ShopRefundService;
import com.aierp.service.impl.ErpSalesAfterServiceImpl;
import com.aierp.service.impl.ORefundServiceImpl;
import com.aierp.erp.testutil.TestSchemaLoader;
import com.baomidou.mybatisplus.annotation.TableName;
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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 7.3 ErpSalesAfter 映射/javadoc 契约、7.4 优惠死链清理、7.6 addSaleOrderAfter 孤儿清理与 7.1 防回归。
 */
class SalesAfterMappingAndDeadRefundApiTest {

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("docs/qihang-erp.sql"))) {
            dir = dir.getParent();
        }
        assertNotNull(dir, "找不到仓库根目录");
        return dir;
    }

    private static String readRepoFile(String rel) throws Exception {
        return Files.readString(repoRoot().resolve(rel), StandardCharsets.UTF_8).replace("\r\n", "\n");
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

    private static boolean hasMethod(Class<?> cls, String name) {
        return Arrays.stream(cls.getDeclaredMethods()).anyMatch(m -> m.getName().equals(name));
    }

    @Test
    void erpSalesAfterEntityMapsOnlyDdlColumnsUsesBigintMerchantAndLoadsFromRealH2() throws Exception {
        List<String> problems = new ArrayList<>();
        TableName tn = ErpSalesAfter.class.getAnnotation(TableName.class);
        if (tn == null || !"erp_sales_after".equals(tn.value())) {
            problems.add("ErpSalesAfter 缺少显式 @TableName(\"erp_sales_after\")，实际=" + (tn == null ? "null" : tn.value()));
        }

        Map<String, String> ddl = TestSchemaLoader.loadCreateTables(Set.of("erp_sales_after"));
        String rawDdl = ddl.get("erp_sales_after");
        Set<String> ddlCols = TestSchemaLoader.parseColumns(rawDdl).keySet();

        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), ErpSalesAfter.class);
        TableInfo info = TableInfoHelper.getTableInfo(ErpSalesAfter.class);
        Set<String> mappedCols = new HashSet<>();
        mappedCols.add(info.getKeyColumn());
        for (TableFieldInfo f : info.getFieldList()) mappedCols.add(f.getColumn());
        Set<String> extraCols = new HashSet<>(mappedCols);
        extraCols.removeAll(ddlCols);
        if (!extraCols.isEmpty()) {
            problems.add("ErpSalesAfter 持久化映射了 erp_sales_after DDL 不存在的列（须将多余展示字段标为 @TableField(exist=false)）: " + extraCols);
        }
        if (!hasField("shopType")) {
            problems.add("ErpSalesAfter 不应直接删 shopType 字段，而应标 @TableField(exist=false) 兼容展示层调用");
        }

        Field merchantField = ErpSalesAfter.class.getDeclaredField("merchantId");
        if (merchantField.getType() != Long.class) {
            problems.add("erp_sales_after.merchant_id 为 bigint NOT NULL，ErpSalesAfter.merchantId 应为 Long（现是 " + merchantField.getType().getSimpleName() + "，>21亿会溢出）");
        }

        for (String rel : List.of(
                "model/src/main/java/com/aierp/model/entity/ErpSalesAfter.java",
                "mapper/src/main/java/com/aierp/mapper/ErpSalesOrderAfterMapper.java",
                "service/src/main/java/com/aierp/service/impl/ErpSalesAfterServiceImpl.java")) {
            String src = readRepoFile(rel);
            if (src.contains("offline_refund") || src.contains("OfflineRefund")) {
                problems.add(rel + " javadoc 仍误写为 offline_refund（真实表是 erp_sales_after）");
            }
        }

        // 真实 H2 建表 + 真实 MyBatis Mapper 写入/读取验证
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:after_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=15000",
                "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute(localH2Create(rawDdl, "erp_sales_after"));
        configuration.addMapper(ErpSalesOrderAfterMapper.class);
        MybatisSqlSessionFactoryBean fb = new MybatisSqlSessionFactoryBean();
        fb.setDataSource(ds);
        fb.setConfiguration(configuration);
        fb.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor());
        SqlSessionFactory factory = fb.getObject();
        ErpSalesOrderAfterMapper mapper = new SqlSessionTemplate(factory).getMapper(ErpSalesOrderAfterMapper.class);

        ErpSalesAfter row = new ErpSalesAfter();
        row.setType(10);
        row.setShopId(9L);
        row.setRefundNum("RF-2026-1");
        row.setOrderId("ORD-1");
        row.setOrderItemId("ITEM-1");
        row.setOrderNum("ON-1");
        row.setStatus(10005);
        row.setRefundFee(12.5);
        row.setHasGoodReturn(0);
        row.setRefundQuantity(1L);
        row.setGoodsId(3L);
        row.setGoodsSkuId(4L);
        row.setSkuNum("SKU-001");
        row.setShopType(99); // 非空展示字段也不应进入 SQL 列

        boolean inserted = false;
        try {
            mapper.insert(row);
            inserted = row.getId() != null;
        } catch (Exception ex) {
            problems.add("ErpSalesAfter mapper.insert 在真实 erp_sales_after DDL 上失败（如多写 shop_type 列）: " + rootMsg(ex));
        }

        if (inserted) {
            // bigint merchant_id 超过 Integer.MAX_VALUE 的值通过 DB 写入后由 Mapper 读出
            jdbc.update("UPDATE erp_sales_after SET merchant_id = ? WHERE id = ?", 3_000_000_001L, row.getId());
            try {
                ErpSalesAfter loaded = mapper.selectById(row.getId());
                Object mv = ErpSalesAfter.class.getMethod("getMerchantId").invoke(loaded);
                if (!(mv instanceof Number n) || n.longValue() != 3_000_000_001L) {
                    problems.add("merchant_id 读取值不等于 3000000001，实际=" + mv);
                }
            } catch (Exception ex) {
                problems.add("merchant_id bigint 大于 2^31 时 Mapper 读取溢出/异常: " + rootMsg(ex));
            }

            ErpSalesAfterServiceImpl svc = new ErpSalesAfterServiceImpl(mapper);
            try {
                ErpSalesAfterService check = svc;
                RefundSearchRequest bo = new RefundSearchRequest();
                bo.setShopId(9);
                bo.setMerchantId(3_000_000_001L);
                bo.setRefundNum("RF-2026-1");
                PageResult<ErpSalesAfter> page = check.queryPageList(bo, new PageQuery());
                if (page.getTotal() != 1 || page.getRecords() == null || page.getRecords().size() != 1) {
                    problems.add("ErpSalesAfterServiceImpl.queryPageList 按条件查询未命中刚插入的真实记录，total=" + page.getTotal());
                }
            } catch (Exception ex) {
                problems.add("ErpSalesAfterServiceImpl.queryPageList 执行失败: " + rootMsg(ex));
            }
        }

        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    private static String rootMsg(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) cur = cur.getCause();
        return t.getClass().getSimpleName() + ": " + t.getMessage() + " (root: " + cur.getMessage() + ")";
    }

    private static boolean hasField(String name) {
        try {
            ErpSalesAfter.class.getDeclaredField(name);
            return true;
        } catch (NoSuchFieldException e) {
            return false;
        }
    }

    @Test
    void deadOrderDiscountChainIsRemovedWhileLiveOrderDiscountVoAndDetailQueryPreserved() throws Exception {
        List<String> problems = new ArrayList<>();
        if (hasMethod(OOrderService.class, "queryDetailAndCouponById")) {
            problems.add("OOrderService 仍保留死方法 queryDetailAndCouponById（无调用方）");
        }
        if (hasMethod(OOrderMapper.class, "getTaoOrderDiscount")) {
            problems.add("OOrderMapper 仍保留查询不存在表 oms_tao_order_promotion 的 getTaoOrderDiscount");
        }
        if (hasMethod(OOrderMapper.class, "getJdOrderDiscount")) {
            problems.add("OOrderMapper 仍保留查询不存在表 oms_jd_order_coupon 的 getJdOrderDiscount");
        }
        String xml = readRepoFile("mapper/src/main/resources/mapper/OOrderMapper.xml");
        for (String dead : List.of("oms_tao_order_promotion", "oms_jd_order_coupon", "DiscountResultMap", "getTaoOrderDiscount", "getJdOrderDiscount")) {
            if (xml.contains(dead)) {
                problems.add("OOrderMapper.xml 仍包含死查询/结果映射锚点: " + dead);
            }
        }

        // 正面保护：OrderDiscountVo 与 OOrder.discounts 及 queryDetailById 均在正常使用，不得误删
        assertNotNull(Class.forName("com.aierp.model.vo.OrderDiscountVo"));
        assertNotNull(OOrder.class.getDeclaredField("discounts"));
        assertTrue(hasMethod(OOrderService.class, "queryDetailById"), "正常详情查询 queryDetailById 必须保留");

        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void orphanAddSaleOrderAfterRemovedLiveShopRefundAddPreservedRefundIngressAbsentAndORefundStatusDocClean() throws Exception {
        List<String> problems = new ArrayList<>();
        if (hasMethod(ORefundService.class, "addSaleOrderAfter")) {
            problems.add("ORefundService 仍保留孤儿方法 addSaleOrderAfter（无 Controller 调用）");
        }
        String implSrc = Files.readString(
                Path.of(repoRoot().toString(), "service/src/main/java/com/aierp/service/impl/ORefundServiceImpl.java"),
                StandardCharsets.UTF_8);
        if (implSrc.contains("addSaleOrderAfter") || implSrc.contains("setStatus(10001)")) {
            problems.add("ORefundServiceImpl 仍包含 addSaleOrderAfter 实现或硬编码 10001 状态码");
        }
        if (implSrc.contains("erpSalesOrderMapper") || implSrc.contains("erpSalesOrderItemMapper")) {
            problems.add("ORefundServiceImpl 仍残留仅供 addSaleOrderAfter 使用的 erpSalesOrderMapper/erpSalesOrderItemMapper 字段");
        }
        String entitySrc = readRepoFile("model/src/main/java/com/aierp/model/entity/ORefund.java");
        if (entitySrc.contains("10001")) {
            problems.add("ORefund.status 注释仍包含废弃状态码 10001（实际售后状态口径为 0-4）");
        }
        String ts = readRepoFile("vue3/src/api/refund/refund.ts");
        if (ts.contains("addSaleOrderAfter")) {
            problems.add("vue3/src/api/refund/refund.ts 仍导出指向 404 死链 /refund/addSaleOrderAfter 的函数");
        }

        // 正面保护：线上售后入口 ShopRefundService.addRefund(SaleOrderAfterAddRequest) 必须存在且 DTO 不删
        Method addRefund = ShopRefundService.class.getDeclaredMethod("addRefund",
                Class.forName("com.aierp.model.request.SaleOrderAfterAddRequest"));
        assertNotNull(addRefund, "ShopRefundService.addRefund 必须保留");

        // 7.1 防回归锚点：六个平台退款孤儿 RefundIngress 类不得复活
        try (Stream<Path> walk = Files.walk(repoRoot())) {
            List<Path> ingress = walk.filter(p -> p.getFileName().toString().equals("RefundIngress.java")
                            && p.toString().contains("src" + java.io.File.separator + "main" + java.io.File.separator + "java"))
                    .collect(Collectors.toList());
            assertTrue(ingress.isEmpty(), "7.1 已删除的孤儿 RefundIngress 不得重新引入: " + ingress);
        }

        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }
}
