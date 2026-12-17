package com.aierp.erp.serviceImpl.ai;

import com.aierp.erp.operations.ToolDataScope;
import com.aierp.model.entity.OShop;
import com.aierp.service.OShopService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;

@Slf4j
@RequiredArgsConstructor
public class ShopTools {

    private final OShopService shopService;
    private final ToolDataScope scope;

    @Tool(description = "获取所有店铺列表，返回每条记录的店铺名称、平台类型")
    public String getShopList() {
        LambdaQueryWrapper<OShop> wrapper = new LambdaQueryWrapper<>();
        scope.applyMerchant(wrapper);
        var shops = shopService.list(wrapper);
        if (shops == null || shops.isEmpty()) {
            return "暂无店铺数据";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("共 ").append(shops.size()).append(" 个店铺：\n");
        for (var shop : shops) {
            sb.append("  - ").append(shop.getName() != null ? shop.getName() : "")
                    .append(" [平台类型:").append(shop.getType() != null ? shop.getType() : "").append("]\n");
        }
        return sb.toString();
    }
}
