package com.aierp.erp.shopgoods;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import com.aierp.common.TableDataInfo;
import com.aierp.enums.EnumShopType;
import com.aierp.erp.controller.oms.ShopGoodsController;
import com.aierp.erp.service.ShopPullApiService;
import com.aierp.mapper.OGoodsMapper;
import com.aierp.mapper.OGoodsSkuMapper;
import com.aierp.mapper.ShopGoodsMapper;
import com.aierp.mapper.ShopGoodsSkuMapper;
import com.aierp.model.entity.OGoodsSku;
import com.aierp.model.entity.OShop;
import com.aierp.model.entity.ShopGoods;
import com.aierp.model.query.ShopGoodsSkuBo;
import com.aierp.model.request.ShopGoodsSkuUpdateRequest;
import com.aierp.service.OGoodsSkuService;
import com.aierp.service.OShopService;
import com.aierp.service.ShopGoodsService;
import com.aierp.service.ShopGoodsSkuService;
import com.aierp.service.impl.OGoodsSkuServiceImpl;
import com.aierp.service.impl.ShopGoodsServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * M-05 与 L-01：店铺商品 SKU 查询不查不存在表、不 NPE；删除商品与 SKU 走事务批量级联，主表删除失败时真实回滚 SKU；
 * editSku 死桩清理、id 参数校验文案准确、商户公共库归属错误提示与主键不存在明确区分。
 */
class ShopGoodsTransactionAndContractTest {

    private static Path findRepoRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (dir != null) {
            if (Files.exists(dir.resolve("docs/qihang-erp.sql")) && Files.exists(dir.resolve("erp-api/src/main/java"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("找不到仓库根目录");
    }

    private ShopGoodsController newController(ShopGoodsService goodsService, ShopGoodsSkuService skuService, OShopService shopMock) {
        OGoodsSkuService oGoodsSkuService = mock(OGoodsSkuService.class);
        ShopPullApiService pullApiService = mock(ShopPullApiService.class);
        return new ShopGoodsController(shopMock, goodsService, skuService, oGoodsSkuService, shopMock, pullApiService);
    }

    @Test
    void skuListWithMissingShopNullTypeOrOfflineShopDoesNotNpeOrQueryNonexistentBenshuTable() throws Exception {
        ShopGoodsService goodsService = mock(ShopGoodsService.class);
        ShopGoodsSkuService skuService = mock(ShopGoodsSkuService.class);
        OShopService shopMock = mock(OShopService.class);
        ShopGoodsController controller = newController(goodsService, skuService, shopMock);

        PageResult<com.aierp.model.entity.ShopGoodsSku> emptyResult = PageResult.build();
        when(skuService.queryPageList(any(), any())).thenReturn(emptyResult);

        ShopGoodsSkuBo bo = new ShopGoodsSkuBo();
        bo.setShopId(99999999L);
        when(shopMock.selectShopById(99999999L)).thenReturn(null);
        TableDataInfo td1 = assertDoesNotThrow(() -> controller.skuList(bo, new PageQuery()),
                "不存在的 shopId（selectShopById 返回 null）不得触发 NPE");
        assertEquals("0", String.valueOf(td1.getTotal()));

        OShop nullTypeShop = new OShop();
        nullTypeShop.setId(2L);
        nullTypeShop.setType(null);
        bo.setShopId(2L);
        when(shopMock.selectShopById(2L)).thenReturn(nullTypeShop);
        assertDoesNotThrow(() -> controller.skuList(bo, new PageQuery()), "shop.type 为 null 时不得触发拆箱 NPE");

        // 本数遗留 benshu_stock / benshu_shop 表在 DDL 中不存在，死业务线查询必须彻底清理
        boolean hasBenShuMethod = java.util.Arrays.stream(ShopGoodsSkuService.class.getMethods())
                .anyMatch(m -> m.getName().equals("queryBenShuPageList"));
        assertFalse(hasBenShuMethod, "queryBenShuPageList 查询不存在表 benshu_stock 且吞异常成空分页，必须从服务接口移除");

        Path root = findRepoRoot();
        String skuXml = Files.readString(root.resolve("mapper/src/main/resources/mapper/ShopGoodsSkuMapper.xml"), StandardCharsets.UTF_8);
        assertFalse(skuXml.toLowerCase().contains("benshu_stock"), "Mapper XML 不得再查询不存在的 benshu_stock 表");
        String shopXml = Files.readString(root.resolve("mapper/src/main/resources/mapper/OShopMapper.xml"), StandardCharsets.UTF_8);
        assertFalse(shopXml.toLowerCase().contains("benshu_shop"), "OShopMapper XML 不得再查询不存在的 benshu_shop 表");
    }

    @Test
    void removeGoodsControllerDoesNotLoopPerSkuDeleteAndDelegatesToTransactionalService() {
        ShopGoodsService goodsService = mock(ShopGoodsService.class, RETURNS_DEEP_STUBS);
        ShopGoodsSkuService skuService = mock(ShopGoodsSkuService.class);
        ShopGoodsController controller = newController(goodsService, skuService, mock(OShopService.class));

        ShopGoods g = new ShopGoods();
        g.setId(10L);
        when(goodsService.getById(10L)).thenReturn(g);
        com.aierp.model.entity.ShopGoodsSku s1 = new com.aierp.model.entity.ShopGoodsSku();
        s1.setId(101L);
        com.aierp.model.entity.ShopGoodsSku s2 = new com.aierp.model.entity.ShopGoodsSku();
        s2.setId(102L);
        when(skuService.querySkuList(10L)).thenReturn(List.of(s1, s2));
        when(skuService.removeById(any(java.io.Serializable.class))).thenReturn(true);
        when(goodsService.removeById(10L)).thenReturn(true);

        com.aierp.common.AjaxResult result = assertDoesNotThrow(() -> controller.removeGoods(10L));

        verify(skuService, never()).removeById(any(java.io.Serializable.class));
        verify(goodsService, never()).removeById(10L);
        assertEquals(200, result.get("code"));
    }

    @Test
    void cascadeDeleteServiceHasTransactionalAndRollsBackSkusInRealH2TransactionWhenMainDeleteFails() throws Exception {
        // 反射定位新方法以便未实现时先编译并真实 RED
        Method method;
        try {
            method = ShopGoodsServiceImpl.class.getMethod("removeGoodsWithSkus", Long.class);
        } catch (NoSuchMethodException e) {
            fail("ShopGoodsServiceImpl 缺少事务级联删除方法 removeGoodsWithSkus(Long id)：" + e.getMessage());
            return;
        }
        Method interfaceMethod = ShopGoodsService.class.getMethod("removeGoodsWithSkus", Long.class);
        Transactional txAnn = method.getAnnotation(Transactional.class);
        assertNotNull(txAnn, "removeGoodsWithSkus 必须标注 @Transactional");
        assertTrue(java.util.Arrays.asList(txAnn.rollbackFor()).contains(Exception.class),
                "@Transactional 必须显式 rollbackFor = Exception.class");

        // 真实 H2 + Spring TransactionInterceptor（读取 @Transactional 注解驱动真实事务边界与回滚）
        String url = "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource ds = new DriverManagerDataSource(url, "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE shop_goods_main (id BIGINT PRIMARY KEY, title VARCHAR(100))");
        jdbc.execute("CREATE TABLE shop_goods_sku_sub (id BIGINT PRIMARY KEY, shop_goods_id BIGINT)");

        ShopGoodsMapper goodsMapper = mock(ShopGoodsMapper.class);
        ShopGoodsSkuMapper skuMapper = mock(ShopGoodsSkuMapper.class);
        ShopGoodsServiceImpl service = new ShopGoodsServiceImpl(
                mock(OGoodsSkuMapper.class), mock(OGoodsMapper.class), mock(OGoodsSkuService.class),
                skuMapper, mock(OShopService.class));
        ReflectionTestUtils.setField(service, "baseMapper", goodsMapper);

        final boolean[] failMain = {false};
        when(goodsMapper.selectById(10L)).thenAnswer(inv -> {
            List<Long> ids = jdbc.query("SELECT id FROM shop_goods_main WHERE id = 10", (rs, rn) -> rs.getLong(1));
            if (ids.isEmpty()) return null;
            ShopGoods g = new ShopGoods();
            g.setId(10L);
            return g;
        });
        when(skuMapper.delete(any())).thenAnswer(inv -> {
            jdbc.update("DELETE FROM shop_goods_sku_sub WHERE shop_goods_id = 10");
            return 3;
        });
        when(goodsMapper.deleteById(any(java.io.Serializable.class))).thenAnswer(inv -> {
            if (failMain[0]) return 0; // 模拟主表外键/约束导致 0 行删除
            jdbc.update("DELETE FROM shop_goods_main WHERE id = 10");
            return 1;
        });

        ProxyFactory pf = new ProxyFactory(service);
        pf.setInterfaces(ShopGoodsService.class);
        DataSourceTransactionManager tm = new DataSourceTransactionManager(ds);
        pf.addAdvice(new TransactionInterceptor(tm, new AnnotationTransactionAttributeSource()));
        Object proxy = pf.getProxy();

        // 1) 不存在主商品：明确失败码，且完全不执行任何删除
        jdbc.update("INSERT INTO shop_goods_main (id, title) VALUES (10, '商品A')");
        jdbc.update("INSERT INTO shop_goods_sku_sub (id, shop_goods_id) VALUES (1, 10), (2, 10), (3, 10)");
        jdbc.update("DELETE FROM shop_goods_main WHERE id = 10");
        Object rMissing = interfaceMethod.invoke(proxy, 10L);
        assertTrue(rMissing instanceof ResultVo);
        assertNotEquals(0, ((ResultVo<?>) rMissing).getCode(), "主商品不存在必须返回非 0 业务码");
        verify(skuMapper, never()).delete(any());
        assertEquals(Integer.valueOf(3), jdbc.queryForObject("SELECT COUNT(*) FROM shop_goods_sku_sub WHERE shop_goods_id = 10", Integer.class),
                "主商品不存在时不得误删 SKU");

        // 2) 正常级联：一次批量删除 SKU（非逐条循环）+ 删除主商品，结果成功
        jdbc.update("INSERT INTO shop_goods_main (id, title) VALUES (10, '商品A')");
        Object rOk = interfaceMethod.invoke(proxy, 10L);
        assertEquals(0, ((ResultVo<?>) rOk).getCode());
        verify(skuMapper, times(1)).delete(any());
        assertEquals(Integer.valueOf(0), jdbc.queryForObject("SELECT COUNT(*) FROM shop_goods_sku_sub WHERE shop_goods_id = 10", Integer.class));
        assertEquals(Integer.valueOf(0), jdbc.queryForObject("SELECT COUNT(*) FROM shop_goods_main WHERE id = 10", Integer.class));

        // 3) 主商品删除失败：必须抛异常并触发真实事务回滚，SKU 不得变成半删除空壳！
        clearInvocations(skuMapper);
        jdbc.update("INSERT INTO shop_goods_main (id, title) VALUES (10, '商品A')");
        jdbc.update("INSERT INTO shop_goods_sku_sub (id, shop_goods_id) VALUES (1, 10), (2, 10), (3, 10)");
        failMain[0] = true;
        assertThrows(Exception.class, () -> {
            try {
                interfaceMethod.invoke(proxy, 10L);
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable target = e.getTargetException();
                if (target instanceof RuntimeException re) throw re;
                if (target instanceof Error err) throw err;
                throw new RuntimeException(target);
            }
        }, "主商品删除影响行数为 0 时必须抛出运行时异常触发事务回滚，不能返回普通失败让事务提交 SKU 删除");
        assertEquals(Integer.valueOf(3), jdbc.queryForObject("SELECT COUNT(*) FROM shop_goods_sku_sub WHERE shop_goods_id = 10", Integer.class),
                "主商品删除失败时 SKU 删除必须整体回滚，H2 中 3 条 SKU 应全部保留");
        assertEquals(Integer.valueOf(1), jdbc.queryForObject("SELECT COUNT(*) FROM shop_goods_main WHERE id = 10", Integer.class));
    }

    @Test
    void removeGoodsControllerMapsServiceFailureAndSuccessHonestly() {
        ShopGoodsService goodsService = mock(ShopGoodsService.class);
        ShopGoodsSkuService skuService = mock(ShopGoodsSkuService.class);
        ShopGoodsController controller = newController(goodsService, skuService, mock(OShopService.class));

        when(goodsService.removeGoodsWithSkus(99L)).thenReturn(ResultVo.error("没有找到店铺商品数据"));
        com.aierp.common.AjaxResult rMissing = controller.removeGoods(99L);
        assertNotEquals(200, rMissing.get("code"));
        assertEquals("没有找到店铺商品数据", rMissing.get("msg"));

        when(goodsService.removeGoodsWithSkus(10L)).thenReturn(ResultVo.success(10L));
        com.aierp.common.AjaxResult rOk = controller.removeGoods(10L);
        assertEquals(200, rOk.get("code"));
    }

    @Test
    void skuUpdateErrorMessageDistinguishesMissingIdNonPositiveIdAndNeverSaysShopId() {
        ShopGoodsController controller = newController(mock(ShopGoodsService.class), mock(ShopGoodsSkuService.class), mock(OShopService.class));

        ShopGoodsSkuUpdateRequest missing = new ShopGoodsSkuUpdateRequest();
        missing.setErpGoodsSkuId(5L);
        missing.setSkuId("SKU-5");
        com.aierp.common.AjaxResult r1 = controller.skuUpdate(missing);
        assertNotEquals(200, r1.get("code"));
        String msg1 = String.valueOf(r1.get("msg"));
        assertFalse(msg1.contains("shopId"), "ShopGoodsSkuUpdateRequest 根本没有 shopId 字段，报错却写 shopId 误导调用方：" + msg1);
        assertTrue(msg1.contains("id"), "缺参提示必须写明字段 id：" + msg1);

        ShopGoodsSkuUpdateRequest nonPositive = new ShopGoodsSkuUpdateRequest();
        nonPositive.setId(0L);
        nonPositive.setErpGoodsSkuId(5L);
        nonPositive.setSkuId("SKU-5");
        com.aierp.common.AjaxResult r2 = controller.skuUpdate(nonPositive);
        assertNotEquals(200, r2.get("code"));
        String msg2 = String.valueOf(r2.get("msg"));
        assertFalse(msg2.contains("shopId"), msg2);
        assertNotEquals(msg1, msg2, "id 缺失与 id<=0 非法值应给出可区分的提示");
        assertTrue(msg2.toLowerCase().contains("id"), msg2);
    }

    @Test
    void editSkuDeadStubEndpointIsRemoved() {
        boolean hasDeadStub = java.util.Arrays.stream(ShopGoodsController.class.getDeclaredMethods())
                .anyMatch(m -> m.getName().equals("editSku") && m.getParameterTypes().length == 1
                        && m.getParameterTypes()[0] == OGoodsSku.class);
        assertFalse(hasDeadStub, "PUT /sku/edit 恒返回 SKU 修改未保存的死桩接口必须删除（真实编辑走 POST /sku/update）");
    }

    @Test
    void updateSkuIsMerchantNullSafeAndDistinguishesMissingVsNonPublicLibrarySku() {
        OGoodsSkuMapper mapper = mock(OGoodsSkuMapper.class);
        OGoodsSkuServiceImpl service = new OGoodsSkuServiceImpl(mapper);

        // 1) merchantId 为 null 不得自动拆箱 NPE
        OGoodsSku s1 = new OGoodsSku();
        s1.setId("100");
        s1.setMerchantId(null);
        s1.setColorValue("红");
        assertDoesNotThrow(() -> service.updateSku(s1), "merchantId 为 null 时不得因 >0 拆箱抛 NPE");

        // 2) 公共库主键不存在 vs 存在但非公共库归属（merchant_id != 0）必须返回不同且准确的文案
        OGoodsSku targetMerchantSku = new OGoodsSku();
        // 当前更新 SKU 为商户归属（merchantId > 0 进入公共库引用校验分支），其 outerErpSkuId 指向库中目标 SKU：
        // 分别测试引用的库 SKU 不存在与存在但归属私有商户两种情况
        targetMerchantSku.setMerchantId(5L);
        targetMerchantSku.setOuterErpSkuId("200");

        when(mapper.selectById("200")).thenReturn(null);
        ResultVo rNotExist = service.updateSku(targetMerchantSku);
        assertNotEquals(0, rNotExist.getCode());
        assertEquals("商品库商品SkuID不存在", rNotExist.getMsg());

        OGoodsSku privateSku = new OGoodsSku();
        privateSku.setId("200");
        privateSku.setMerchantId(99L);
        when(mapper.selectById("200")).thenReturn(privateSku);
        ResultVo rNotPublic = service.updateSku(targetMerchantSku);
        assertNotEquals(0, rNotPublic.getCode());
        assertNotEquals(rNotExist.getMsg(), rNotPublic.getMsg(),
                "SKU 存在但归属私有商户与主键不存在是两个问题，不能都报同一个 'SkuID不存在'");
        assertTrue(rNotPublic.getMsg().contains("公共"), rNotPublic.getMsg());

        // 3) 公共商品库（merchant_id = 0）归属允许更新
        OGoodsSku publicSku = new OGoodsSku();
        publicSku.setId("200");
        publicSku.setMerchantId(0L);
        when(mapper.selectById("200")).thenReturn(publicSku);
        ResultVo rOk = service.updateSku(targetMerchantSku);
        assertEquals(0, rOk.getCode());
    }
}
