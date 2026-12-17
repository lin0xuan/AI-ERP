package com.aierp.erp.serviceImpl.ai;

import com.aierp.erp.operations.ToolDataScope;
import com.aierp.model.entity.OGoods;
import com.aierp.model.entity.OGoodsSku;
import com.aierp.service.OGoodsService;
import com.aierp.service.OGoodsSkuService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.List;

@Slf4j
@RequiredArgsConstructor
public class GoodsTools {

    private final OGoodsService goodsService;
    private final OGoodsSkuService skuService;
    /** 当前登录用户的数据范围（来自 ef_scope，由 AiToolsetFactory 每轮构造时注入） */
    private final ToolDataScope scope;

    @Tool(description = "根据商品名称关键词搜索ERP商品库中的商品，返回商品名称、编号、零售价、SKU数量等信息")
    public String searchGoods(
            @ToolParam(description = "商品名称搜索关键词") String keyword) {
        log.info("======Tool查询商品:{}", keyword);
        LambdaQueryWrapper<OGoods> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            wrapper.like(OGoods::getName, keyword);
        }
        scope.applyMerchantShop(wrapper);
        wrapper.orderByDesc(OGoods::getId).last("LIMIT 10");
        List<OGoods> list = goodsService.list(wrapper);
        if (list == null || list.isEmpty()) {
            return "未找到匹配的商品";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("共找到 ").append(list.size()).append(" 个商品（最多显示10个）：\n");
        for (int i = 0; i < list.size(); i++) {
            OGoods g = list.get(i);
            sb.append(i + 1).append(". ").append(g.getName() != null ? g.getName() : "");
            if (g.getGoodsNum() != null) sb.append(" [编号:").append(g.getGoodsNum()).append("]");
            if (g.getRetailPrice() != null) sb.append(" 零售价:").append(g.getRetailPrice().stripTrailingZeros().toPlainString()).append("元");
            long skuCount = skuService.count(new LambdaQueryWrapper<OGoodsSku>().eq(OGoodsSku::getGoodsId, g.getId()));
            if (skuCount > 0) sb.append(" SKU:").append(skuCount).append("个");
            sb.append("\n");
        }
        return sb.toString();
    }

    @Tool(description = "根据SKU编码、SKU名称或商品名称搜索ERP商品库中的SKU信息，返回SKU编码、名称、价格、规格等详细信息")
    public String searchSku(
            @ToolParam(description = "搜索关键词，可以是SKU编码、SKU名称或商品名称") String keyword) {
        LambdaQueryWrapper<OGoodsSku> wrapper = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            wrapper.and(w -> w.likeRight(OGoodsSku::getGoodsId, keyword)
                    .or().likeRight(OGoodsSku::getId, keyword)
                    .or().likeRight(OGoodsSku::getSkuCode, keyword)
                    .or().like(OGoodsSku::getGoodsName, keyword)
                    .or().like(OGoodsSku::getSkuName, keyword));
        }
        scope.applyMerchantShop(wrapper);
        wrapper.last("LIMIT 20");
        List<OGoodsSku> list = skuService.list(wrapper);

        if (list == null || list.isEmpty()) {
            return "未找到匹配的SKU";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("共找到 ").append(list.size()).append(" 个SKU：\n");
        for (int i = 0; i < list.size(); i++) {
            OGoodsSku sku = list.get(i);
            sb.append(i + 1).append(". ").append(sku.getGoodsName() != null ? sku.getGoodsName() : "");
            sb.append(" > ").append(sku.getSkuName() != null ? sku.getSkuName() : "");
            sb.append(" [编码:").append(sku.getSkuCode() != null ? sku.getSkuCode() : "").append("]");
            if (sku.getRetailPrice() != null) sb.append(" 零售价:").append(sku.getRetailPrice().stripTrailingZeros().toPlainString()).append("元");
            if (sku.getColorValue() != null) sb.append(" 颜色:").append(sku.getColorValue());
            if (sku.getSizeValue() != null) sb.append(" 尺码:").append(sku.getSizeValue());
            if (sku.getStyleValue() != null) sb.append(" 款式:").append(sku.getStyleValue());
            sb.append("\n");
        }
        return sb.toString();
    }
}