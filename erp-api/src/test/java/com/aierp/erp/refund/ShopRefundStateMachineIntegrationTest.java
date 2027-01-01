package com.aierp.erp.refund;

import com.aierp.common.ResultVo;
import com.aierp.erp.testutil.TestDbUrlGuard;
import com.aierp.erp.testutil.TestSchemaLoader;
import com.aierp.mapper.OOrderItemMapper;
import com.aierp.mapper.OOrderMapper;
import com.aierp.mapper.OOrderStockingItemMapper;
import com.aierp.mapper.OOrderStockingMapper;
import com.aierp.mapper.ORefundMapper;
import com.aierp.mapper.*;
import com.aierp.mapper.ShopOrderItemMapper;
import com.aierp.mapper.ShopOrderMapper;
import com.aierp.mapper.ShopRefundMapper;
import com.aierp.model.entity.OOrder;
import com.aierp.model.entity.OOrderItem;
import com.aierp.model.entity.OOrderStocking;
import com.aierp.model.entity.OOrderStockingItem;
import com.aierp.model.entity.ORefund;
import com.aierp.model.entity.OShop;
import com.aierp.model.entity.ShopOrder;
import com.aierp.model.entity.ShopOrderItem;
import com.aierp.model.entity.ShopRefund;
import com.aierp.model.request.SaleOrderAfterAddRequest;
import com.aierp.service.OShopService;
import com.aierp.service.ShopGoodsSkuService;
import com.aierp.service.ShopOrderService;
import com.aierp.service.ShopRefundService;
import com.aierp.service.impl.ShopOrderServiceImpl;
import com.aierp.service.impl.ShopRefundServiceImpl;
import com.aierp.service.impl.order.ShopOrderMessageWork;
import com.aierp.service.impl.refund.ShopRefundIngress;
import com.aierp.service.msg.ErpOrderMessageService;
import com.aierp.sse.SseService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import javax.sql.DataSource;
import java.lang.reflect.Constructor;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 拉单 / 售后汇聚状态机的真实数据库集成测试（H-01 / H-05 / H-06 / M-04 / MH-01 / L-08）。
 * - 默认（L1/L2）在 H2 MySQL 模式运行，表结构直接取自 docs/qihang-erp.sql（真实 NOT NULL 约束）；
 * - L3 设置 OPERATIONS_TEST_JDBC_URL（指向隔离 operations_test 库）时，自动切换真实 MySQL 8.4 运行同一批断言。
 */
class ShopRefundStateMachineIntegrationTest {

    private static final String[] TABLES = {
            "o_shop", "oms_shop_order", "oms_shop_order_item", "oms_shop_refund",
            "o_order", "o_order_item", "o_order_stocking", "o_order_stocking_item", "o_refund", "oms_shop_goods_sku"
    };

    private DataSource dataSource;
    private JdbcTemplate jdbc;
    private AnnotationConfigApplicationContext context;
    private SqlSessionTemplate sqlSessionTemplate;
    private Map<String, Set<String>> tableColumns = new LinkedHashMap<>();

    private ShopRefundService shopRefundService;
    private ShopOrderService shopOrderServiceForSave;
    private ShopOrderMessageWork shopOrderMessageWork;
    private ShopRefundIngress shopRefundIngress;
    private boolean mysqlMode;

    @AfterEach
    void tearDown() {
        if (context != null) {
            context.close();
            context = null;
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        String url = System.getenv("OPERATIONS_TEST_JDBC_URL");
        mysqlMode = url != null;
        if (mysqlMode) {
            TestDbUrlGuard.requireIsolated(url, "operations_test");
            dataSource = new DriverManagerDataSource(url, "root", "");
        } else {
            dataSource = new DriverManagerDataSource(
                    "jdbc:h2:mem:refund_sm_" + System.nanoTime() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
                    "sa", "");
        }
        jdbc = new JdbcTemplate(dataSource);
        createTablesFromRealDdl();

        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setLogImpl(org.apache.ibatis.logging.stdout.StdOutImpl.class);
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.setLogImpl(org.apache.ibatis.logging.stdout.StdOutImpl.class);
        configuration.getTypeAliasRegistry().registerAliases("com.aierp.model.entity");
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setConfiguration(configuration);
        org.springframework.core.io.support.PathMatchingResourcePatternResolver rpr =
                new org.springframework.core.io.support.PathMatchingResourcePatternResolver();
        java.util.List<org.springframework.core.io.Resource> xmls = new java.util.ArrayList<>();
        xmls.addAll(java.util.Arrays.asList(rpr.getResources("classpath*:mapper/**/*Mapper.xml")));
        xmls.addAll(java.util.Arrays.asList(rpr.getResources("classpath*:com/aierp/mapper/*.xml")));
        factoryBean.setMapperLocations(xmls.toArray(new org.springframework.core.io.Resource[0]));
        SqlSessionFactory sqlSessionFactory = factoryBean.getObject();
        sqlSessionTemplate = new SqlSessionTemplate(sqlSessionFactory);

        context = new AnnotationConfigApplicationContext();
        DefaultListableBeanFactory bf = context.getDefaultListableBeanFactory();

        // 注册全部 Mapper 接口的真实 MyBatis-Plus 代理
        registerAllMappers(context, sqlSessionTemplate);

        // 外围非本测试重点的服务以 Mock 提供确定行为（店铺查询直接走真实 o_shop 表）
        OShopMapper oShopMapper = sqlSessionTemplate.getMapper(OShopMapper.class);
        OShopService oShopService = mock(OShopService.class);
        when(oShopService.getById(any())).thenAnswer(inv -> oShopMapper.selectById((Long) inv.getArgument(0)));
        bf.registerSingleton("oShopService", oShopService);

        ShopGoodsSkuService skuService = mock(ShopGoodsSkuService.class);
        when(skuService.selectByPlatformSkuId(any(), any())).thenReturn(null);
        bf.registerSingleton("shopGoodsSkuService", skuService);
        bf.registerSingleton("sseService", mock(SseService.class));
        bf.registerSingleton("erpOrderMessageService", mock(ErpOrderMessageService.class));
        bf.registerSingleton("shopGoodsSkuShipItemService", mock(com.aierp.service.ShopGoodsSkuShipItemService.class));
        bf.registerSingleton("stockLedger", mock(com.aierp.service.foundation.StockLedgerService.class));

        context.refresh();

        // 1. 真实 ShopOrderServiceImpl（测 saveOrder 的子单默认值与幂等）
        ShopOrderServiceImpl orderServiceTarget = createBean(ShopOrderServiceImpl.class);
        ReflectionTestUtils.setField(orderServiceTarget, "baseMapper", sqlSessionTemplate.getMapper(ShopOrderMapper.class));
        shopOrderServiceForSave = wrapTx(orderServiceTarget, ShopOrderService.class);

        // 供 ShopOrderMessageWork 使用的 ShopOrderService：委托真实 Mapper 读取，saveOrder 委托真实服务
        ShopOrderMapper shopOrderMapper = sqlSessionTemplate.getMapper(ShopOrderMapper.class);
        ShopOrderItemMapper shopOrderItemMapper = sqlSessionTemplate.getMapper(ShopOrderItemMapper.class);
        ShopOrderService shopOrderFacade = mock(ShopOrderService.class);
        when(shopOrderFacade.getById(any())).thenAnswer(inv -> shopOrderMapper.selectById((Long) inv.getArgument(0)));
        when(shopOrderFacade.queryOrderItemList(any())).thenAnswer(inv -> shopOrderItemMapper.selectList(
                new LambdaQueryWrapper<ShopOrderItem>().eq(ShopOrderItem::getShopOrderId, inv.getArgument(0))));
        when(shopOrderFacade.saveOrder(any(), any(), any(), any())).thenAnswer(inv -> shopOrderServiceForSave.saveOrder(
                inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3)));
        bf.registerSingleton("shopOrderFacade", shopOrderFacade);

        // 2. 若修复后存在统一收敛组件 OrderRefundConverger，自动注册到容器
        try {
            Class<?> convCls = Class.forName("com.aierp.service.support.OrderRefundConverger");
            Object conv = autowireConstructor(convCls, context.getAutowireCapableBeanFactory());
            bf.registerSingleton("orderRefundConverger", conv);
        } catch (ClassNotFoundException ignored) {
            // 修复前该类尚不存在，测试继续运行并暴露原实现缺陷
        }

        shopOrderMessageWork = wrapTx(autowireConstructor(ShopOrderMessageWork.class, context.getAutowireCapableBeanFactory()), ShopOrderMessageWork.class);
        shopRefundIngress = wrapTx(autowireConstructor(ShopRefundIngress.class, context.getAutowireCapableBeanFactory()), ShopRefundIngress.class);

        com.aierp.service.ORefundService oRefundServiceBridge = mock(com.aierp.service.ORefundService.class);
        when(oRefundServiceBridge.shopRefundMessage(anyLong())).thenAnswer(inv -> shopRefundIngress.shopRefundMessage(inv.getArgument(0)));
        bf.registerSingleton("oRefundService", oRefundServiceBridge);

        ShopRefundServiceImpl refundTarget = autowireConstructor(ShopRefundServiceImpl.class, context.getAutowireCapableBeanFactory());
        ReflectionTestUtils.setField(refundTarget, "baseMapper", sqlSessionTemplate.getMapper(ShopRefundMapper.class));
        shopRefundService = wrapTx(refundTarget, ShopRefundService.class);
        bf.registerSingleton("shopRefundService", shopRefundService);
    }

    private static final Class<?>[] MAPPER_TYPES = {
        AiAnalysisRecordMapper.class,
        AiConfigMapper.class,
        AiConversationHistoryMapper.class,
        DouLogisticsTemplateMapper.class,
        ErpLogisticsCompanyMapper.class,
        ErpMerchantGoodsPriceMapper.class,
        ErpMerchantMapper.class,
        ErpPurchaseLogisticsMapper.class,
        ErpPurchaseOrderItemMapper.class,
        ErpPurchaseOrderMapper.class,
        ErpPurchaseOrderShipMapper.class,
        ErpRecoveryDeductionMapper.class,
        ErpRecoveryRecordMapper.class,
        ErpSalesGoodsPackageItemMapper.class,
        ErpSalesGoodsPackageMapper.class,
        ErpSalesOrderAfterMapper.class,
        ErpSalesOrderItemMapper.class,
        ErpSalesOrderMapper.class,
        ErpSalesPersonMapper.class,
        ErpSalesSharePartyMapper.class,
        ErpSalesShareRuleMapper.class,
        ErpShipLogisticsMapper.class,
        ErpStockInItemMapper.class,
        ErpStockInMapper.class,
        ErpStockOutItemMapper.class,
        ErpStockOutItemPositionMapper.class,
        ErpStockOutMapper.class,
        ErpSupplierCustomerMapper.class,
        ErpSupplierGoodsPriceMapper.class,
        ErpSupplierMapper.class,
        ErpSupplierProductItemMapper.class,
        ErpSupplierProductMapper.class,
        ErpWarehouseGoodsStockAlertMapper.class,
        ErpWarehouseGoodsStockBatchMapper.class,
        ErpWarehouseGoodsStockMapper.class,
        ErpWarehouseMapper.class,
        ErpWarehouseMerchantMapper.class,
        ErpWarehousePositionMapper.class,
        ErpWarehouseSalesAfterMapper.class,
        ErpWarehouseShipperMapper.class,
        ErpWarehouseShopMapper.class,
        ErpWarehouseStockInItemMapper.class,
        ErpWarehouseStockInMapper.class,
        FmsExpenseItemMapper.class,
        FmsExpenseMapper.class,
        FmsFinanceLedgerMapper.class,
        FmsOrderSettlementItemMapper.class,
        FmsOrderSettlementMapper.class,
        GoodsDailyQuotationMapper.class,
        GoodsInventoryLockMapper.class,
        GoodsInventoryTransferMapper.class,
        OGoodsBrandMapper.class,
        OGoodsCategoryAttributeMapper.class,
        OGoodsCategoryAttributeValueMapper.class,
        OGoodsCategoryMapper.class,
        OGoodsInventoryBatchMapper.class,
        OGoodsInventoryMapper.class,
        OGoodsMapper.class,
        OGoodsSkuAttrMapper.class,
        OGoodsSkuMapper.class,
        OMarketingDiscountRuleMapper.class,
        OOrderItemMapper.class,
        OOrderMapper.class,
        OOrderShipWaybillMapper.class,
        OOrderStockingItemBatchMapper.class,
        OOrderStockingItemMapper.class,
        OOrderStockingMapper.class,
        ORefundAfterSaleMapper.class,
        ORefundMapper.class,
        OShipmentTraceMapper.class,
        OShopDailyDetailMapper.class,
        OShopDailyMapper.class,
        OShopGroupMapper.class,
        OShopMapper.class,
        OShopPlatformMapper.class,
        OShopPullLasttimeMapper.class,
        OShopPullLogsMapper.class,
        OShopRegionMapper.class,
        PddLogisticsTemplateMapper.class,
        PddMessageMapper.class,
        PlatformLogisticsWaybillTemplateMapper.class,
        ShopGoodsMapper.class,
        ShopGoodsSkuMapper.class,
        ShopGoodsSkuShipItemMapper.class,
        ShopMemberMapper.class,
        ShopOrderItemMapper.class,
        ShopOrderMapper.class,
        ShopOrderPromotionMapper.class,
        ShopRefundMapper.class,
        ShopWaybillAccountMapper.class,
        ShopWaybillAccountShareMapper.class,
        SysAlertChannelMapper.class,
        SysConfigMapper.class,
        SysDeptMapper.class,
        SysDictDataMapper.class,
        SysDictTypeMapper.class,
        SysMenuMapper.class,
        SysMessageMapper.class,
        SysOpenAuthMapper.class,
        SysOssMapper.class,
        SysRoleMapper.class,
        SysRoleMenuMapper.class,
        SysTaskLogsMapper.class,
        SysTaskMapper.class,
        SysThirdSystemConfigMapper.class,
        SysThirdSystemFeedbackMapper.class,
        SysThirdSystemPushMapper.class,
        SysUserMapper.class,
        SysUserRoleMapper.class,
        WeiLogisticsTemplateMapper.class,
        WeiWaybillPackageTypeMapper.class
    };

    private static void registerAllMappers(AnnotationConfigApplicationContext context, SqlSessionTemplate template) {
        MAPPER_BEANS.clear();
        DefaultListableBeanFactory bf = context.getDefaultListableBeanFactory();
        for (Class<?> cls : MAPPER_TYPES) {
            if (!template.getConfiguration().getMapperRegistry().hasMapper(cls)) {
                template.getConfiguration().addMapper(cls);
            }
            Object mapper = template.getMapper(cls);
            MAPPER_BEANS.put(cls, mapper);
            bf.registerSingleton("mapper_" + cls.getSimpleName(), mapper);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T autowireConstructor(Class<T> cls, org.springframework.beans.factory.config.AutowireCapableBeanFactory abf) {
        try {
            Constructor<?> ctor = cls.getConstructors()[0];
            Object[] args = new Object[ctor.getParameterCount()];
            Class<?>[] types = ctor.getParameterTypes();
            for (int i = 0; i < types.length; i++) {
                Object bean = resolveBean(types[i], abf);
                args[i] = bean;
            }
            Object instance = ctor.newInstance(args);
            return (T) instance;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to construct " + cls.getName() + ": " + e.getMessage(), e);
        }
    }

    private final Map<Class<?>, Object> mockCache = new LinkedHashMap<>();

    private static final Map<Class<?>, Object> MAPPER_BEANS = new java.util.concurrent.ConcurrentHashMap<>();

    private Object resolveBean(Class<?> type, org.springframework.beans.factory.config.AutowireCapableBeanFactory abf) {
        Object mapped = MAPPER_BEANS.get(type);
        if (mapped != null) return mapped;
        String[] names = context.getBeanNamesForType(type, true, false);
        if (names != null && names.length > 0) {
            return context.getBean(names[0], type);
        }
        // OrderRefundConverger 若在容器注册过但按名称不匹配，已在上层 bf 注册；其他未注册的接口用 mock 兜底
        if (type.isInterface()) {
            return mockCache.computeIfAbsent(type, t -> mock(t));
        }
        // 具体类（例如旧版某些包装服务）交给 Spring createBean 尝试
        return mockCache.computeIfAbsent(type, t -> mock(t));
    }

    private <T> T wrapTx(T target, Class<?> interfaceClass) {
        ProxyFactory pf = new ProxyFactory(target);
        pf.setProxyTargetClass(true);
        TransactionInterceptor ti = new TransactionInterceptor(
                new DataSourceTransactionManager(dataSource), new AnnotationTransactionAttributeSource());
        pf.addAdvice(ti);
        @SuppressWarnings("unchecked")
        T proxy = (T) pf.getProxy();
        return proxy;
    }

    @SuppressWarnings("unchecked")
    private <T> T createBean(Class<T> cls) {
        return (T) autowireConstructor(cls, context.getAutowireCapableBeanFactory());
    }

    private void createTablesFromRealDdl() {
        Map<String, String> raw = TestSchemaLoader.loadCreateTables(Set.of(TABLES));
        for (String table : TABLES) {
            Map<String, Map<String, Object>> cols = TestSchemaLoader.parseColumns(raw.get(table));
            tableColumns.put(table, cols.keySet());
            jdbc.execute("DROP TABLE IF EXISTS `" + table + "`");
            if (mysqlMode) {
                jdbc.execute(raw.get(table));
            } else {
                jdbc.execute(TestSchemaLoader.toH2CreateTable(raw.get(table), table));
            }
        }
    }

    private void insertRow(String table, Map<String, Object> row) {
        Set<String> valid = tableColumns.get(table);
        for (String k : row.keySet()) {
            if (!valid.contains(k)) throw new IllegalArgumentException("Column " + k + " not in DDL of " + table);
        }
        List<String> keys = new ArrayList<>(row.keySet());
        String sql = "INSERT INTO `" + table + "` (" + String.join(",", keys.stream().map(k -> "`" + k + "`").toList())
                + ") VALUES (" + String.join(",", keys.stream().map(k -> "?").toList()) + ")";
        jdbc.update(sql, (Object[]) keys.stream().map(row::get).toArray());
    }

    private void seedShop(long id, long merchantId, int shopType) {
        insertRow("o_shop", Map.of("id", id, "name", "测试店铺" + id, "type", shopType, "region_id", 1L, "merchant_id", merchantId));
    }

    private void seedOmsOrderAndItem(long shopId, long merchantId, int shopType, String orderNum, String subOrderId, String skuId, String productId, int qty, int priceFen) {
        Map<String, Object> om = new LinkedHashMap<>();
        om.put("order_id", orderNum);
        om.put("shop_id", shopId);
        om.put("shop_type", shopType);
        om.put("merchant_id", merchantId);
        om.put("goods_amount", priceFen * qty);
        om.put("order_amount", priceFen * qty);
        om.put("payment_amount", priceFen * qty);
        om.put("order_mode", 0);
        om.put("order_status", 2);
        om.put("order_time", System.currentTimeMillis() / 1000);
        om.put("update_time", System.currentTimeMillis() / 1000);
        insertRow("oms_shop_order", om);
        Long omId = jdbc.queryForObject("SELECT id FROM oms_shop_order WHERE order_id=? AND shop_id=?", Long.class, orderNum, shopId);

        Map<String, Object> it = new LinkedHashMap<>();
        it.put("shop_order_id", omId);
        it.put("order_id", orderNum);
        it.put("shop_id", shopId);
        it.put("shop_type", shopType);
        it.put("merchant_id", merchantId);
        it.put("sub_order_id", subOrderId);
        it.put("sku_id", skuId);
        it.put("product_id", productId);
        it.put("title", "测试商品" + skuId);
        it.put("sku_name", "默认规格");
        it.put("quantity", qty);
        it.put("sale_price", priceFen);
        it.put("item_amount", priceFen * qty);
        it.put("refund_status", 1);
        it.put("ship_status", 2);
        insertRow("oms_shop_order_item", it);
    }

    private void seedErpOrderAndItems(long shopId, long merchantId, int shopType, String orderNum, String[] subNums, int[] quantities) {
        insertRow("o_order", Map.of(
                "order_num", orderNum, "shop_type", shopType, "shop_id", shopId, "merchant_id", merchantId,
                "order_status", 1, "amount", 100.0));
        Long orderPk = jdbc.queryForObject("SELECT id FROM o_order WHERE order_num=? AND shop_id=?", Long.class, orderNum, shopId);
        for (int i = 0; i < subNums.length; i++) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("order_id", orderPk);
            r.put("order_num", orderNum);
            r.put("sub_order_num", subNums[i]);
            r.put("sku_id", "SKU-" + i);
            r.put("goods_price", 50.0);
            r.put("quantity", quantities[i]);
            r.put("refund_status", 1);
            r.put("refund_count", 0);
            r.put("shop_type", shopType);
            r.put("shop_id", shopId);
            r.put("merchant_id", merchantId);
            insertRow("o_order_item", r);
        }
    }

    private Long insertShopRefund(Map<String, Object> extra) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("merchant_id", 11L);
        r.put("shop_id", 101L);
        r.put("shop_type", 300);
        r.put("after_id", "RF-DEFAULT");
        r.put("order_id", "SO-DEFAULT");
        r.put("product_id", "P-1");
        r.put("sku_id", "SKU-A");
        r.put("sub_order_id", "SO-DEFAULT-A");
        r.put("sell_count", 1);
        r.put("count", 1);
        r.put("order_amount", 10000);
        r.put("refund_amount", 10000);
        r.put("order_status", "SHIPPED");
        r.put("user_ship_status", 0);
        r.put("dispute_refund_status", 0);
        r.put("refund_phase", "AFTER_SALE");
        r.put("type", 11);
        r.put("status", 2);
        r.put("create_time", System.currentTimeMillis() / 1000);
        r.put("update_time", System.currentTimeMillis() / 1000);
        r.putAll(extra);
        insertRow("oms_shop_refund", r);
        return jdbc.queryForObject("SELECT MAX(id) FROM oms_shop_refund WHERE after_id=?", Long.class, r.get("after_id"));
    }

    private int itemRefundStatus(String subOrderNum, long shopId) {
        Integer v = jdbc.queryForObject("SELECT refund_status FROM o_order_item WHERE sub_order_num=? AND shop_id=?", Integer.class, subOrderNum, shopId);
        return v == null ? -999 : v;
    }

    private int mainOrderStatus(String orderNum, long shopId) {
        Integer v = jdbc.queryForObject("SELECT order_status FROM o_order WHERE order_num=? AND shop_id=?", Integer.class, orderNum, shopId);
        return v == null ? -999 : v;
    }

    @Test
    void saveRefundFillsAllNotNullColumnsWithoutPlatformItemFields() {
        seedShop(101L, 11L, 300);
        seedOmsOrderAndItem(101L, 11L, 300, "P-1001", "P-1001-201", "201", "99", 2, 5000);

        ShopRefund r = new ShopRefund();
        r.setAfterId("RF-H05-1");
        r.setOrderId("P-1001");
        r.setType(11);
        r.setStatus(0);
        r.setSkuId("201");
        // 故意不设置 productId/orderAmount/sellCount/count/orderStatus/userShipStatus/disputeRefundStatus/refundPhase

        ResultVo<Long> res = shopRefundService.saveRefund(101L, r);
        assertEquals(0, res.getCode(), "缺少非标准平台子字段时 saveRefund 应自动富化并落库成功，msg=" + res.getMsg());
        assertNotNull(res.getData());

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM oms_shop_refund WHERE id=?", res.getData());
        for (String col : List.of("product_id", "sku_id", "order_amount", "sell_count", "count", "order_status",
                "user_ship_status", "dispute_refund_status", "refund_phase", "refund_status", "update_time")) {
            assertNotNull(row.get(col), "非空列 " + col + " 落库后不能为 null");
        }
        assertTrue(((Number) row.get("update_time")).longValue() > 0, "update_time 不能写成 0");

        // orderId 缺失必须干净返回业务错误而非抛出 1364 数据库异常
        ShopRefund bad = new ShopRefund();
        bad.setAfterId("RF-NO-ORDER");
        ResultVo<Long> badRes = assertDoesNotThrow(() -> shopRefundService.saveRefund(101L, bad),
                "缺少 orderId 必须干净返回错误，不能抛 SQLIntegrityConstraintViolationException");
        assertNotEquals(0, badRes.getCode(), "缺少 orderId 时不能返回成功");
    }

    @Test
    void saveRefundIsIdempotentWhenSkuIdNull() {
        seedShop(101L, 11L, 300);
        ShopRefund r1 = new ShopRefund();
        r1.setAfterId("RF-NULL-SKU");
        r1.setOrderId("ORD-NULL-SKU");
        r1.setType(11);
        r1.setStatus(0);
        // skuId 留 null
        ResultVo<Long> first = shopRefundService.saveRefund(101L, r1);
        assertEquals(0, first.getCode(), "skuId 为 null 时也应可保存（归一化为空串），msg=" + first.getMsg());

        ShopRefund r2 = new ShopRefund();
        r2.setAfterId("RF-NULL-SKU");
        r2.setOrderId("ORD-NULL-SKU");
        r2.setType(11);
        r2.setStatus(2);
        ResultVo<Long> second = shopRefundService.saveRefund(101L, r2);
        assertEquals(0, second.getCode(), msgOf(second));
        assertEquals(first.getData(), second.getData(), "相同 shopId+afterId 且 skuId=null 重拉必须更新原记录而非重复插入");
        assertEquals(Integer.valueOf(1), jdbc.queryForObject("SELECT COUNT(*) FROM oms_shop_refund WHERE after_id='RF-NULL-SKU'", Integer.class));
        Integer status = jdbc.queryForObject("SELECT status FROM oms_shop_refund WHERE id=?", Integer.class, first.getData());
        assertEquals(Integer.valueOf(2), status, "重复拉取时售后最新状态应更新");
    }

    private static String msgOf(ResultVo<?> r) {
        return "result msg=" + (r == null ? "null" : r.getMsg());
    }

    @Test
    void shopOrderSyncKeepsNormalOrderOpenWithDefaultsAndIsIdempotent() {
        seedShop(101L, 11L, 300);
        long now = System.currentTimeMillis() / 1000;

        ShopOrder so = new ShopOrder();
        so.setOrderId("SO-H1-NORMAL");
        so.setShopId(101L);
        so.setShopType(300);
        so.setMerchantId(11L);
        so.setOrderStatus(1);
        so.setGoodsAmount(20000);
        so.setOrderAmount(20000);
        so.setPaymentAmount(20000);
        so.setFreight(0);
        so.setOrderMode(0);
        so.setOrderTime(now);
        so.setUpdateTime(now);
        // platformDiscount / sellerDiscount / changePrice 故意留 null，验证 NPE 安全
        so.setItems(new ArrayList<>());
        ResultVo<Long> saveRes = shopOrderServiceForSave.saveOrder(101L, 11L, 300, so);
        assertEquals(0, saveRes.getCode(), msgOf(saveRes));
        Long shopOrderPk = saveRes.getData();

        // 两个子单：一个不传 subOrderId、itemAmount、refundStatus，另一个传齐
        ShopOrderItem i1 = new ShopOrderItem();
        i1.setOrderId("SO-H1-NORMAL");
        i1.setProductId("P1");
        i1.setSkuId("SKU-1");
        i1.setQuantity(2);
        i1.setSalePrice(8000);
        i1.setTitle("商品1");

        ShopOrderItem i2 = new ShopOrderItem();
        i2.setOrderId("SO-H1-NORMAL");
        i2.setSubOrderId("SO-H1-NORMAL-2");
        i2.setProductId("P2");
        i2.setSkuId("SKU-2");
        i2.setQuantity(1);
        i2.setSalePrice(4000);
        i2.setItemAmount(4000);
        i2.setTitle("商品2");

        // 直接通过子单 Mapper 插入并指定 shopOrderId，随后触发订单汇聚
        ShopOrderItemMapper itemMapper = sqlSessionTemplate.getMapper(ShopOrderItemMapper.class);
        i1.setShopOrderId(shopOrderPk);
        i1.setShopId(101L);
        i1.setMerchantId(11L);
        i1.setShopType(300);
        itemMapper.insert(i1);
        i2.setShopOrderId(shopOrderPk);
        i2.setShopId(101L);
        i2.setMerchantId(11L);
        i2.setShopType(300);
        itemMapper.insert(i2);

        ResultVo<Long> sync1 = shopOrderMessageWork.shopOrderMessage(shopOrderPk);
        assertEquals(0, sync1.getCode(), msgOf(sync1));
        assertEquals(1, mainOrderStatus("SO-H1-NORMAL", 101L), "正常未退款子单同步绝不能把主订单误置为关闭(13)");
        Integer cnt1 = jdbc.queryForObject("SELECT COUNT(*) FROM o_order_item WHERE order_num=? AND shop_id=?", Integer.class, "SO-H1-NORMAL", 101L);
        assertEquals(Integer.valueOf(2), cnt1);
        for (String sub : jdbc.queryForList("SELECT sub_order_num FROM o_order_item WHERE order_num=? AND shop_id=?", String.class, "SO-H1-NORMAL", 101L)) {
            assertNotNull(sub);
            assertEquals(1, itemRefundStatus(sub, 101L), "无售后子单 refundStatus 必须为 1（未退款）");
        }

        // 再次同步同一店铺订单：不得重复插入子单（即便原 subOrderId 为空）
        ResultVo<Long> sync2 = shopOrderMessageWork.shopOrderMessage(shopOrderPk);
        assertEquals(0, sync2.getCode(), msgOf(sync2));
        Integer cnt2 = jdbc.queryForObject("SELECT COUNT(*) FROM o_order_item WHERE order_num=? AND shop_id=?", Integer.class, "SO-H1-NORMAL", 101L);
        assertEquals(Integer.valueOf(2), cnt2, "重复同步时缺失 subOrderId 的子单也不能重复 insert");
        assertEquals(1, mainOrderStatus("SO-H1-NORMAL", 101L), "重复同步后主订单仍保持待发货(1)");
    }

    @Test
    void closedRefundRestoresItemStatusAndOnlyFullRefundClosesOrder() {
        seedShop(101L, 11L, 300);
        seedErpOrderAndItems(101L, 11L, 300, "SO-H6", new String[]{"SUB-A", "SUB-B"}, new int[]{1, 2});
        Long orderPk = jdbc.queryForObject("SELECT id FROM o_order WHERE order_num='SO-H6' AND shop_id=101", Long.class);
        List<Long> itemIds = jdbc.queryForList("SELECT id FROM o_order_item WHERE order_num='SO-H6' ORDER BY sub_order_num", Long.class);
        assertEquals(2, itemIds.size());

        // 发货单与两个发货子项
        insertRow("o_order_stocking", Map.of(
                "shipper_id", 0L, "o_order_id", orderPk, "order_num", "SO-H6", "shop_type", 300L,
                "shop_id", 101L, "order_status", 1, "merchant_id", 11L, "type", 1));
        Long shipPk = jdbc.queryForObject("SELECT id FROM o_order_stocking WHERE order_num='SO-H6'", Long.class);
        for (int i = 0; i < 2; i++) {
            Map<String, Object> si = new LinkedHashMap<>();
            si.put("ship_order_id", shipPk);
            si.put("order_num", "SO-H6");
            si.put("o_order_id", orderPk);
            si.put("o_order_item_id", itemIds.get(i));
            si.put("supplier_id", 0L);
            si.put("sku_id", "SKU-" + i);
            si.put("quantity", i == 0 ? 1 : 2);
            si.put("unshipped_quantity", i == 0 ? 1 : 2);
            si.put("merchant_id", 11L);
            si.put("refund_status", 1);
            insertRow("o_order_stocking_item", si);
        }

        // 1. 子单 A 申请售后处理中（部分/在途） -> 子单 A refundStatus=2，主订单保持 1，发货单保持 1
        Long rf1 = insertShopRefund(Map.of("after_id", "RF-H6-A", "order_id", "SO-H6", "sub_order_id", "SUB-A", "sku_id", "SKU-0", "count", 1, "status", 2));
        assertEquals(0, shopRefundIngress.shopRefundMessage(rf1).getCode());
        assertEquals(2, itemRefundStatus("SUB-A", 101L), "处理中售后应把子单 A 置为 2 售后处理中");
        assertEquals(1, mainOrderStatus("SO-H6", 101L), "部分子单在售后中主订单不能关闭");

        // 2. 子单 A 售后关闭（状态改为 1） -> 子单 A 必须恢复为 1（修复原更新分支不更新子单的问题）
        jdbc.update("UPDATE oms_shop_refund SET status=1 WHERE id=?", rf1);
        assertEquals(0, shopRefundIngress.shopRefundMessage(rf1).getCode());
        assertEquals(Integer.valueOf(1), jdbc.queryForObject("SELECT status FROM o_refund WHERE refund_num='RF-H6-A' AND shop_id=101", Integer.class));
        assertEquals(1, itemRefundStatus("SUB-A", 101L), "售后关闭后子单 A 的 refundStatus 必须回退为 1（无售后/关闭）");
        Integer shipItemAStatus = jdbc.queryForObject("SELECT refund_status FROM o_order_stocking_item WHERE o_order_item_id=?", Integer.class, itemIds.get(0));
        assertEquals(Integer.valueOf(1), shipItemAStatus, "售后关闭后对应发货子项 refundStatus 也必须回退为 1");
        assertEquals(1, jdbc.queryForObject("SELECT order_status FROM o_order_stocking WHERE id=?", Integer.class, shipPk), "发货单不能因空集误判被关闭");

        // 3. 子单 A 全额退款成功（数量 1 >= 购买 1） -> 子单 A=4，但子单 B 未退，主订单与发货单均不能关闭
        jdbc.update("UPDATE oms_shop_refund SET status=4 WHERE id=?", rf1);
        assertEquals(0, shopRefundIngress.shopRefundMessage(rf1).getCode());
        assertEquals(4, itemRefundStatus("SUB-A", 101L), "退款成功子单 A refundStatus 应为 4");
        assertEquals(1, mainOrderStatus("SO-H6", 101L), "只有子单 A 退款成功，主订单不能关闭");
        assertEquals(1, jdbc.queryForObject("SELECT order_status FROM o_order_stocking WHERE id=?", Integer.class, shipPk));

        // 4. 子单 B 只退 1 件（购买 2 件）且退款成功 -> 部分数量退款不得触发主订单/发货单关闭
        Long rf2 = insertShopRefund(Map.of("after_id", "RF-H6-B", "order_id", "SO-H6", "sub_order_id", "SUB-B", "sku_id", "SKU-1", "count", 1, "status", 4));
        assertEquals(0, shopRefundIngress.shopRefundMessage(rf2).getCode());
        assertEquals(1, mainOrderStatus("SO-H6", 101L), "子单 B 只退部分数量时主订单绝不能被置为关闭");

        // 5. 子单 B 再退足剩余数量（更新同一售后数量为 2） -> 全部子单数量均退足后主订单与发货单关闭为 13
        jdbc.update("UPDATE oms_shop_refund SET count=2 WHERE id=?", rf2);
        assertEquals(0, shopRefundIngress.shopRefundMessage(rf2).getCode());
        assertEquals(13, mainOrderStatus("SO-H6", 101L), "所有子单均全额退款后，主订单必须收敛为已关闭 CLOSED(13)");
        assertEquals(Integer.valueOf(13), jdbc.queryForObject("SELECT order_status FROM o_order_stocking WHERE id=?", Integer.class, shipPk),
                "所有发货子项均已全退时，发货单同步关闭为 13");

        // 6. 已关闭的售后取消/恢复原售后成功 -> 收敛一致
        jdbc.update("UPDATE oms_shop_refund SET status=1 WHERE id=?", rf2);
        assertEquals(0, shopRefundIngress.shopRefundMessage(rf2).getCode());
        assertEquals(1, itemRefundStatus("SUB-B", 101L), "退款成功后若售后被关闭，子单状态仍应按剩余售后记录重算");
    }

    @Test
    void crossShopSubOrderNumNeverMutatesOtherShopItems() {
        seedShop(201L, 11L, 300);
        seedShop(202L, 12L, 300);
        seedErpOrderAndItems(201L, 11L, 300, "ORD-SHARE", new String[]{"SHARED-SUB"}, new int[]{1});
        seedErpOrderAndItems(202L, 12L, 300, "ORD-SHOP-202", new String[]{"SHARED-SUB"}, new int[]{1});

        Long rf = insertShopRefund(Map.of(
                "shop_id", 201L, "merchant_id", 11L, "after_id", "RF-SHOP-201", "order_id", "ORD-SHARE",
                "sub_order_id", "SHARED-SUB", "sku_id", "SKU-0", "status", 2));
        assertEquals(0, shopRefundIngress.shopRefundMessage(rf).getCode());
        assertEquals(2, itemRefundStatus("SHARED-SUB", 201L));
        assertEquals(1, itemRefundStatus("SHARED-SUB", 202L), "相同子单号属于另一店铺(202)的子单绝不能被串改");
    }

    @Test
    void manualAddRefundPersistsOrefundAndConsistentTimestamps() {
        seedShop(101L, 11L, 300);
        seedOmsOrderAndItem(101L, 11L, 300, "SO-MANUAL-1", "SUB-M1", "SKU-M1", "PM-1", 2, 5000);
        seedErpOrderAndItems(101L, 11L, 300, "SO-MANUAL-1", new String[]{"SUB-M1"}, new int[]{2});

        ShopOrderItem item = sqlSessionTemplate.getMapper(ShopOrderItemMapper.class).selectOne(
                new LambdaQueryWrapper<ShopOrderItem>().eq(ShopOrderItem::getSubOrderId, "SUB-M1"));
        SaleOrderAfterAddRequest req = new SaleOrderAfterAddRequest();
        req.setOrderItemId(item.getId());
        req.setType(11);
        req.setRefundAmount(50.0);
        req.setReasonType("客户不想要了");
        req.setRemark("手工录入售后");

        ResultVo<Long> res = shopRefundService.addRefund(req);
        assertEquals(0, res.getCode(), msgOf(res));
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM oms_shop_refund WHERE id=?", res.getData());
        assertNotNull(row.get("create_time"));
        assertTrue(((Number) row.get("create_time")).longValue() > 0, "create_time 必须是秒级非零时间戳");
        assertNotNull(row.get("update_time"));
        assertTrue(((Number) row.get("update_time")).longValue() > 0, "update_time 不能写成 0，必须与 createTime 口径一致");
        assertNotNull(row.get("create_on"));
        assertNotNull(row.get("update_on"));
        assertNotNull(row.get("status"));

        Integer oRefundCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM o_refund WHERE refund_num=? AND shop_id=?", Integer.class, row.get("after_id"), 101L);
        assertEquals(Integer.valueOf(1), oRefundCount, "手工添加售后成功后必须同步生成对应 o_refund 记录");
        assertEquals(2, itemRefundStatus("SUB-M1", 101L), "手工售后处理中子订单 refundStatus 应为 2");
    }

    @Test
    void saveOrderNormalizesItemDefaultsAndScopesDedupeByShop() {
        seedShop(101L, 11L, 300);
        seedShop(102L, 11L, 300);
        long now = System.currentTimeMillis() / 1000;

        ShopOrderItem it = new ShopOrderItem();
        it.setOrderId("CROSS-ORD-1");
        it.setSkuId("SKU-100");
        it.setProductId("P100");
        it.setQuantity(3);
        it.setSalePrice(1000);
        // subOrderId / itemAmount / refundStatus 故意为 null

        ShopOrder so1 = new ShopOrder();
        so1.setOrderId("CROSS-ORD-1");
        so1.setOrderStatus(1);
        so1.setGoodsAmount(3000);
        so1.setOrderAmount(3000);
        so1.setPaymentAmount(3000);
        so1.setFreight(0);
        so1.setOrderTime(now);
        so1.setUpdateTime(now);
        so1.setItems(List.of(it));
        assertEquals(0, shopOrderServiceForSave.saveOrder(101L, 11L, 300, so1).getCode());

        ShopOrderItemMapper itemMapper = sqlSessionTemplate.getMapper(ShopOrderItemMapper.class);
        List<ShopOrderItem> s1Items = itemMapper.selectList(new LambdaQueryWrapper<ShopOrderItem>().eq(ShopOrderItem::getShopId, 101L));
        assertEquals(1, s1Items.size());
        ShopOrderItem saved = s1Items.get(0);
        assertNotNull(saved.getSubOrderId(), "saveOrder 必须为缺失 subOrderId 的子单生成确定性子单号");
        assertEquals(Integer.valueOf(1), saved.getRefundStatus(), "saveOrder 新增子单 refundStatus 必须默认为 1");
        assertNotNull(saved.getItemAmount(), "saveOrder 子单 itemAmount 缺失时必须按 salePrice*quantity 补齐");

        // 另一个店铺拉入相同 orderId + subOrderId 的子单，绝不能更新到 101 店铺子单上
        ShopOrderItem it2 = new ShopOrderItem();
        it2.setOrderId("CROSS-ORD-1");
        it2.setSubOrderId(saved.getSubOrderId());
        it2.setSkuId("SKU-100");
        it2.setProductId("P100");
        it2.setQuantity(1);
        it2.setSalePrice(9999);
        ShopOrder so2 = new ShopOrder();
        so2.setOrderId("CROSS-ORD-1");
        so2.setOrderStatus(1);
        so2.setGoodsAmount(9999);
        so2.setOrderAmount(9999);
        so2.setPaymentAmount(9999);
        so2.setFreight(0);
        so2.setOrderTime(now);
        so2.setUpdateTime(now);
        so2.setItems(List.of(it2));
        assertEquals(0, shopOrderServiceForSave.saveOrder(102L, 11L, 300, so2).getCode());

        ShopOrderItem after101 = itemMapper.selectById(saved.getId());
        assertEquals(Integer.valueOf(1000), after101.getSalePrice(), "跨店同子单号不得串店更新价格");
        assertEquals(Integer.valueOf(2), itemMapper.selectList(new LambdaQueryWrapper<ShopOrderItem>()
                .eq(ShopOrderItem::getOrderId, "CROSS-ORD-1")).size(), "两个店铺应各有独立的一条子单");
    }

    @Test
    void manualAddRefundRejectsInvalidTypeAmountAndProcessedStatusWithoutNpe() {
        seedShop(101L, 11L, 300);
        seedOmsOrderAndItem(101L, 11L, 300, "SO-MANUAL-2", "SUB-M2", "SKU-M2", "PM-2", 2, 5000);
        seedErpOrderAndItems(101L, 11L, 300, "SO-MANUAL-2", new String[]{"SUB-M2"}, new int[]{2});
        ShopOrderItemMapper itemMapper = sqlSessionTemplate.getMapper(ShopOrderItemMapper.class);
        ShopOrderItem item = itemMapper.selectOne(
                new LambdaQueryWrapper<ShopOrderItem>().eq(ShopOrderItem::getSubOrderId, "SUB-M2"));

        SaleOrderAfterAddRequest badType = new SaleOrderAfterAddRequest();
        badType.setOrderItemId(item.getId());
        badType.setType(999);
        badType.setRefundAmount(10.0);
        ResultVo<Long> r1 = assertDoesNotThrow(() -> shopRefundService.addRefund(badType));
        assertNotEquals(0, r1.getCode(), "非法售后类型必须返回业务错误而不是抛异常");

        SaleOrderAfterAddRequest badAmount = new SaleOrderAfterAddRequest();
        badAmount.setOrderItemId(item.getId());
        badAmount.setType(11);
        badAmount.setRefundAmount(0.0);
        ResultVo<Long> r2 = assertDoesNotThrow(() -> shopRefundService.addRefund(badAmount));
        assertNotEquals(0, r2.getCode(), "退款金额为 0 必须返回业务错误");

        jdbc.update("UPDATE oms_shop_order_item SET refund_status=2 WHERE id=?", item.getId());
        SaleOrderAfterAddRequest dup = new SaleOrderAfterAddRequest();
        dup.setOrderItemId(item.getId());
        dup.setType(11);
        dup.setRefundAmount(10.0);
        ResultVo<Long> r3 = assertDoesNotThrow(() -> shopRefundService.addRefund(dup));
        assertNotEquals(0, r3.getCode());

        Integer refundsCount = jdbc.queryForObject("SELECT COUNT(*) FROM oms_shop_refund WHERE order_id='SO-MANUAL-2'", Integer.class);
        assertEquals(Integer.valueOf(0), refundsCount, "被拒绝的手动售后绝不能落库");
    }

    @Test
    void orderLevelAdjustmentRefundDoesNotHijackItemQuantityOrCloseOrder() {
        seedShop(101L, 11L, 850);
        // 购买 2 件（单价 50 元），仅 1 件发生部分退款 50 元，另有 10 元运费/订单级调整退款
        seedOmsOrderAndItem(101L, 11L, 850, "SO-SHIP-ADJ", "SUB-501", "SKU-A", "PM-1", 2, 5000);
        seedErpOrderAndItems(101L, 11L, 850, "SO-SHIP-ADJ", new String[]{"SUB-501"}, new int[]{2});

        ShopRefund lineRefund = new ShopRefund();
        lineRefund.setMerchantId(11L);
        lineRefund.setShopId(101L);
        lineRefund.setShopType(850);
        lineRefund.setPlatformType("SHOPIFY");
        lineRefund.setAfterId("R9001-7001");
        lineRefund.setOrderId("SO-SHIP-ADJ");
        lineRefund.setSubOrderId("SUB-501");
        lineRefund.setSkuId("SKU-A");
        lineRefund.setProductId("PM-1");
        lineRefund.setCount(1);
        lineRefund.setSellCount(1);
        lineRefund.setOrderAmount(10000);
        lineRefund.setRefundAmount(5000);
        lineRefund.setStatus(4);
        lineRefund.setRefundStatus(3);
        lineRefund.setType(11);
        lineRefund.setRefundPhase("AFTER_SALE");

        ResultVo<Long> lineRes = shopRefundService.saveRefund(101L, lineRefund);
        assertEquals(0, lineRes.getCode(), "行级退款保存失败: " + lineRes.getMsg());
        Long lineId = lineRes.getData();

        ShopRefund adjRefund = new ShopRefund();
        adjRefund.setMerchantId(11L);
        adjRefund.setShopId(101L);
        adjRefund.setShopType(850);
        adjRefund.setPlatformType("SHOPIFY");
        adjRefund.setAfterId("R9001-adj");
        adjRefund.setOrderId("SO-SHIP-ADJ");
        adjRefund.setSubOrderId("ORDER-LEVEL");
        adjRefund.setSkuId("");
        adjRefund.setCount(0);
        adjRefund.setSellCount(0);
        adjRefund.setOrderAmount(11000);
        adjRefund.setRefundAmount(1000);
        adjRefund.setStatus(4);
        adjRefund.setRefundStatus(3);
        adjRefund.setType(11);
        adjRefund.setRefundPhase("AFTER_SALE");

        ResultVo<Long> adjRes = shopRefundService.saveRefund(101L, adjRefund);
        assertEquals(0, adjRes.getCode(), "订单级调整退款保存失败: " + adjRes.getMsg());
        Long adjId = adjRes.getData();

        assertEquals("ORDER-LEVEL", jdbc.queryForObject("SELECT sub_order_id FROM oms_shop_refund WHERE id=?", String.class, adjId),
                "订单级调整行显式指定了非子单标识时，绝不能被单行兜底逻辑强挂到第一条子单上");
        String adjSku = jdbc.queryForObject("SELECT sku_id FROM oms_shop_refund WHERE id=?", String.class, adjId);
        assertTrue(adjSku == null || adjSku.isEmpty(), "订单级调整行不得被改写为子单 SKU，实际=" + adjSku);
        assertEquals(Integer.valueOf(0), jdbc.queryForObject("SELECT `count` FROM oms_shop_refund WHERE id=?", Integer.class, adjId));
        assertEquals(Integer.valueOf(1000), jdbc.queryForObject("SELECT refund_amount FROM oms_shop_refund WHERE id=?", Integer.class, adjId),
                "调整行退款金额必须保持 10 元(1000 分)，不能被覆盖成订单或商品全额");

        assertEquals(0, shopRefundIngress.shopRefundMessage(lineId).getCode());
        assertEquals(0, shopRefundIngress.shopRefundMessage(adjId).getCode());

        assertEquals(Integer.valueOf(1), jdbc.queryForObject("SELECT refund_count FROM o_order_item WHERE sub_order_num='SUB-501' AND shop_id=101", Integer.class),
                "订单级运费/调整行绝不能把子单已退数量从 1 抬高到 2");
        assertNotEquals(4, itemRefundStatus("SUB-501", 101L),
                "只退了 2 件中的 1 件商品，运费调整行绝不能把子单误判成全额退款完成(4)");
        assertEquals(1, mainOrderStatus("SO-SHIP-ADJ", 101L),
                "商品仅部分退款时主订单绝不能因运费调整行凑足数量而关闭为 13");
        assertEquals(Integer.valueOf(2), jdbc.queryForObject("SELECT COUNT(*) FROM o_refund WHERE shop_id=101", Integer.class),
                "商品退款行与订单级调整行都必须如实进入 ERP o_refund，合计 60 元账目不丢");
    }
}
