package com.aierp.erp.controller.erp;

import com.aierp.common.AjaxResult;
import com.aierp.common.PageQuery;
import com.aierp.common.TableDataInfo;
import com.aierp.model.bo.SupplierPriceSaveBo;
import com.aierp.model.entity.ErpSupplierGoodsPrice;
import com.aierp.model.entity.ErpSupplierProductItem;
import com.aierp.mapper.ErpSupplierProductItemMapper;
import com.aierp.security.common.BaseController;
import com.aierp.service.ErpSupplierGoodsPriceService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.AllArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * 供应商报价管理
 */
@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/supplier/price")
public class SupplierPriceController extends BaseController {

    private final ErpSupplierGoodsPriceService supplierGoodsPriceService;
    private final ErpSupplierProductItemMapper supplierProductItemMapper;

    /**
     * 分页查询供应商报价列表
     */
    @PreAuthorize("@ss.hasPermi('supplier:price:list')")
    @GetMapping("/list")
    public TableDataInfo list(ErpSupplierGoodsPrice query, PageQuery pageQuery) {
        var pageList = supplierGoodsPriceService.queryPageList(query, pageQuery);
        return getDataTable(pageList);
    }

    /**
     * 获取供应商报价详情
     */
    @PreAuthorize("@ss.hasPermi('supplier:price:query')")
    @GetMapping("/{id}")
    public AjaxResult getInfo(@PathVariable Long id) {
        return success(supplierGoodsPriceService.getById(id));
    }

    /**
     * 新增供应商报价
     */
    @PreAuthorize("@ss.hasPermi('supplier:price:add')")
    @PostMapping("/add")
    public AjaxResult add(@RequestBody ErpSupplierGoodsPrice bo) {
        bo.setCreateBy(getUsername());
        bo.setMerchantId(0L);
        bo.setStatus(1);
        return toAjax(supplierGoodsPriceService.save(bo));
    }

    /**
     * 修改供应商报价
     */
    @PreAuthorize("@ss.hasPermi('supplier:price:edit')")
    @PutMapping("/edit")
    public AjaxResult edit(@RequestBody ErpSupplierGoodsPrice bo) {
        bo.setUpdateBy(getUsername());
        return toAjax(supplierGoodsPriceService.updateById(bo));
    }

    /**
     * 删除供应商报价
     */
    @PreAuthorize("@ss.hasPermi('supplier:price:remove')")
    @DeleteMapping("/del/{id}")
    public AjaxResult remove(@PathVariable Long id) {
        return toAjax(supplierGoodsPriceService.removeById(id));
    }

    /**
     * 保存供应商报价（更新SKU最新价+新增报价记录）
     */
    @PreAuthorize("@ss.hasPermi('supplier:price:add')")
    @PostMapping("/savePrice")
    public AjaxResult savePrice(@RequestBody SupplierPriceSaveBo bo) {
        if (bo.getSupplierId() == null) return error("供应商ID不能为空");
        if (bo.getSkus() == null || bo.getSkus().isEmpty()) return error("请至少设置一个SKU价格");

        for (var sku : bo.getSkus()) {
            if (sku.getSkuItemId() == null && sku.getErpSkuId() == null) continue;

            // 查找供应商SKU记录
            LambdaQueryWrapper<ErpSupplierProductItem> qw = new LambdaQueryWrapper<>();
            qw.eq(ErpSupplierProductItem::getSupplierId, bo.getSupplierId());
            if (sku.getSkuItemId() != null) {
                qw.eq(ErpSupplierProductItem::getId, sku.getSkuItemId());
            } else {
                qw.eq(ErpSupplierProductItem::getErpGoodsSkuId, sku.getErpSkuId());
            }
            ErpSupplierProductItem item = supplierProductItemMapper.selectOne(qw);
            if (item == null) continue;

            // 更新SKU最新价
            ErpSupplierProductItem update = new ErpSupplierProductItem();
            update.setId(item.getId());
            update.setPrice(sku.getPrice());
            update.setUpdateBy(getUsername());
            update.setUpdateTime(LocalDateTime.now());
            supplierProductItemMapper.updateById(update);

            // 新增报价记录
            ErpSupplierGoodsPrice priceRecord = new ErpSupplierGoodsPrice();
            priceRecord.setSupplierId(bo.getSupplierId());
            priceRecord.setSupplierProductId(item.getSupplierProductId());
            priceRecord.setSupplierProductItemId(item.getId());
            priceRecord.setSkuCode(item.getSkuCode());
            priceRecord.setPrice(sku.getPrice());
            priceRecord.setMerchantId(0L);
            priceRecord.setStatus(1);
            priceRecord.setCreateBy(getUsername());
            priceRecord.setCreateTime(LocalDateTime.now());
            supplierGoodsPriceService.save(priceRecord);
        }
        return success();
    }
}
