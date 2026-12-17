package com.aierp.erp.operations;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.util.List;
import java.util.stream.Collectors;

/**
 * AI 查询工具的读侧数据范围。
 * 范围只来自 ef_scope 授权（与业务工作台共用同一套授权），不接受模型输入；
 * admin 返回 {@link #ALL}（不过滤）；非管理员按授权组合过滤，无任何授权的用户看不到任何数据（恒假）。
 * SQL 片段只由数据库读出的 long 值拼接，不包含外部字符串。
 */
public final class ToolDataScope {
    public static final ToolDataScope ALL = new ToolDataScope(null, null, null, null, null);
    private final String merchantSql;
    private final String merchantShopSql;
    private final String warehouseSql;
    private final String shopSql;
    private final String warehouseMasterSql;

    ToolDataScope(String merchantSql, String merchantShopSql, String warehouseSql, String shopSql, String warehouseMasterSql) {
        this.merchantSql = merchantSql;
        this.merchantShopSql = merchantShopSql;
        this.warehouseSql = warehouseSql;
        this.shopSql = shopSql;
        this.warehouseMasterSql = warehouseMasterSql;
    }

    /** grants 每项为 {merchantId, shopId, warehouseId}，其中 -1 表示该维度不限。 */
    public static ToolDataScope fromGrants(List<long[]> grants) {
        if (grants == null || grants.isEmpty()) return new ToolDataScope("1=0", "1=0", "1=0", "1=0", "1=0");
        String merchant = grants.stream()
                .map(g -> "(merchant_id=" + g[0] + ")")
                .distinct().collect(Collectors.joining(" OR "));
        String merchantShop = grants.stream()
                .map(g -> "(merchant_id=" + g[0] + (g[1] < 0 ? "" : " AND shop_id=" + g[1]) + ")")
                .distinct().collect(Collectors.joining(" OR "));
        String warehouse = grants.stream()
                .map(g -> "(merchant_id=" + g[0]
                        + (g[1] < 0 ? "" : " AND shop_id=" + g[1])
                        + (g[2] < 0 ? "" : " AND warehouse_id=" + g[2]) + ")")
                .distinct().collect(Collectors.joining(" OR "));
        // 店铺主表 o_shop 的店铺标识是主键 id，不是 shop_id 列
        String shop = grants.stream()
                .map(g -> "(merchant_id=" + g[0] + (g[1] < 0 ? "" : " AND id=" + g[1]) + ")")
                .distinct().collect(Collectors.joining(" OR "));
        // 仓库主表 erp_warehouse 的仓库标识是主键 id，不是 warehouse_id 列
        String warehouseMaster = grants.stream()
                .map(g -> "(merchant_id=" + g[0]
                        + (g[1] < 0 ? "" : " AND shop_id=" + g[1])
                        + (g[2] < 0 ? "" : " AND id=" + g[2]) + ")")
                .distinct().collect(Collectors.joining(" OR "));
        return new ToolDataScope(merchant, merchantShop, warehouse, shop, warehouseMaster);
    }

    public boolean unrestricted() { return merchantShopSql == null; }
    /** 缓存隔离签名：包含全部维度过滤条件，admin 为 ALL；相同授权可共享结果，不同授权绝不串用。 */
    public String signature() {
        if (unrestricted()) return "ALL";
        return String.join("|", merchantSql, merchantShopSql, warehouseSql, shopSql, warehouseMasterSql);
    }
    public String merchantSql() { return merchantSql; }
    public String merchantShopSql() { return merchantShopSql; }
    public String warehouseSql() { return warehouseSql; }
    public String shopSql() { return shopSql; }
    public String warehouseMasterSql() { return warehouseMasterSql; }

    /** 只有 merchant_id 维度的表 */
    public <T> LambdaQueryWrapper<T> applyMerchant(LambdaQueryWrapper<T> wrapper) {
        if (merchantSql != null) wrapper.apply("(" + merchantSql + ")");
        return wrapper;
    }

    /** 有 merchant_id + shop_id 的表 */
    public <T> LambdaQueryWrapper<T> applyMerchantShop(LambdaQueryWrapper<T> wrapper) {
        if (merchantShopSql != null) wrapper.apply("(" + merchantShopSql + ")");
        return wrapper;
    }

    /** 有 merchant_id + shop_id + warehouse_id 的表（库存、采购、出入库） */
    public <T> LambdaQueryWrapper<T> applyWarehouse(LambdaQueryWrapper<T> wrapper) {
        if (warehouseSql != null) wrapper.apply("(" + warehouseSql + ")");
        return wrapper;
    }

    /** 店铺主表 o_shop：店铺标识为主键 id，单店铺授权只返回该店铺 */
    public <T> LambdaQueryWrapper<T> applyShop(LambdaQueryWrapper<T> wrapper) {
        if (shopSql != null) wrapper.apply("(" + shopSql + ")");
        return wrapper;
    }

    /** 仓库主表 erp_warehouse：仓库标识为主键 id，仓库级授权只返回该仓库 */
    public <T> LambdaQueryWrapper<T> applyWarehouseMaster(LambdaQueryWrapper<T> wrapper) {
        if (warehouseMasterSql != null) wrapper.apply("(" + warehouseMasterSql + ")");
        return wrapper;
    }
}