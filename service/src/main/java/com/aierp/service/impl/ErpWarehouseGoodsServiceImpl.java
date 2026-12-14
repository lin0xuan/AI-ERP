package com.aierp.service.impl;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.mapper.ErpWarehouseGoodsStockMapper;
import com.aierp.model.entity.ErpWarehouseGoodsStock;
import com.aierp.service.ErpWarehouseGoodsService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 仓库商品库存 Service 实现
 */
@Service
public class ErpWarehouseGoodsServiceImpl extends ServiceImpl<ErpWarehouseGoodsStockMapper, ErpWarehouseGoodsStock>
        implements ErpWarehouseGoodsService {

    @Override
    public PageResult<ErpWarehouseGoodsStock> queryPageList(String goodsName, String skuCode, PageQuery pageQuery) {
        LambdaQueryWrapper<ErpWarehouseGoodsStock> wrapper = new LambdaQueryWrapper<ErpWarehouseGoodsStock>()
                .like(StringUtils.hasText(goodsName), ErpWarehouseGoodsStock::getGoodsName, goodsName)
                .and(StringUtils.hasText(skuCode), w -> w
                        .like(ErpWarehouseGoodsStock::getErpGoodsSign, skuCode)
                        .or().like(ErpWarehouseGoodsStock::getSellerGoodsSign, skuCode)
                        .or().like(ErpWarehouseGoodsStock::getGoodsNo, skuCode))
                .orderByDesc(ErpWarehouseGoodsStock::getId);

        Page<ErpWarehouseGoodsStock> page = this.baseMapper.selectPage(pageQuery.build(), wrapper);
        page.getRecords().forEach(this::fillDisplayFields);
        return PageResult.build(page);
    }

    @Override
    public boolean linkErpSku(Long id, Long erpGoodsSkuId) {
        if (id == null || erpGoodsSkuId == null) {
            return false;
        }
        ErpWarehouseGoodsStock stock = this.baseMapper.selectById(id);
        if (stock == null) {
            return false;
        }
        stock.setErpGoodsSkuId(erpGoodsSkuId);
        return this.baseMapper.updateById(stock) > 0;
    }

    private void fillDisplayFields(ErpWarehouseGoodsStock stock) {
        if (StringUtils.hasText(stock.getErpGoodsSign())) {
            stock.setSkuCode(stock.getErpGoodsSign());
        } else if (StringUtils.hasText(stock.getSellerGoodsSign())) {
            stock.setSkuCode(stock.getSellerGoodsSign());
        } else {
            stock.setSkuCode(stock.getGoodsNo());
        }
        stock.setQuantity(stock.getUsableNum());
    }
}