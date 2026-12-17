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
    public static final ToolDataScope ALL = new ToolDataScope(null, null, null);
    private final String merchantSql;
    private final String merchantShopSql;
    private final String warehouseSql;

    ToolDataScope(String merchantSql, String merchantShopSql, String warehouseSql) {
        this.merchantSql = merchantSql;
        this.merchantShopSql = merchantShopSql;
        this.warehouseSql = warehouseSql;
    }

    /** grants 每项为 {merchantId, shopId, warehouseId}，其中 -1 表示该维度不限。 */
    public static ToolDataScope fromGrants(List<long[]> grants) {
        if (grants == null || grants.isEmpty()) return new ToolDataScope("1=0", "1=0", "1=0");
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
        return new ToolDataScope(merchant, merchantShop, warehouse);
    }

    public boolean unrestricted() { return merchantShopSql == null; }
    public String merchantSql() { return merchantSql; }
    public String merchantShopSql() { return merchantShopSql; }
    public String warehouseSql() { return warehouseSql; }

    /** 只有 merchant_id 维度的表（如店铺列表 o_shop） */
    public <T> LambdaQueryWrapper<T> applyMerchant(LambdaQueryWrapper<T> wrapper) {
        if (merchantSql != null) wrapper.apply("(" + merchantSql + ")");
        return wrapper;
    }

    /** 有 merchant_id + shop_id 的表 */
    public <T> LambdaQueryWrapper<T> applyMerchantShop(LambdaQueryWrapper<T> wrapper) {
        if (merchantShopSql != null) wrapper.apply("(" + merchantShopSql + ")");
        return wrapper;
    }

    /** 有 merchant_id + shop_id + warehouse_id 的表（库存、采购、出入库、仓库） */
    public <T> LambdaQueryWrapper<T> applyWarehouse(LambdaQueryWrapper<T> wrapper) {
        if (warehouseSql != null) wrapper.apply("(" + warehouseSql + ")");
        return wrapper;
    }
}