package com.aierp.erp.controller.erp;

import com.aierp.common.AjaxResult;
import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.TableDataInfo;
import com.aierp.model.entity.OGoodsInventory;
import com.aierp.model.entity.OGoodsInventoryBatch;
import com.aierp.security.common.BaseController;
import com.aierp.service.OGoodsInventoryBatchService;
import com.aierp.service.OGoodsInventoryService;
import lombok.AllArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;

import java.util.List;
import com.aierp.security.annotation.AuthenticatedOnly;

/**
 * 主系统商品库存 Controller
 * 使用 o_goods_inventory / o_goods_inventory_batch 两张表
 * 区别于多仓库子系统的 ErpWarehouseGoodsStockController
 */
@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/goodsInventory")
public class GoodsInventoryController extends BaseController {

    private final OGoodsInventoryService goodsInventoryService;
    private final OGoodsInventoryBatchService inventoryBatchService;

    /**
     * 分页查询主系统库存列表
     */
    @PreAuthorize("@ss.hasPermi('report:stock:list')")
    @GetMapping("/list")
    public TableDataInfo list(OGoodsInventory bo, PageQuery pageQuery) {
        PageResult<OGoodsInventory> pageResult = goodsInventoryService.queryPageList(bo, pageQuery);
        return getDataTable(pageResult);
    }

    @AuthenticatedOnly(reason = "按 SKU 批量查询库存余量供入库出库采购表单选择商品时调用，登录用户可读")
    @GetMapping("/searchSkuInventoryBatch")
    public TableDataInfo searchSkuInventoryBatch(Long goodsId, Long skuId) {
        if (goodsId == null && skuId == null) return getDataTable(List.of());
        List<OGoodsInventoryBatch> batches = inventoryBatchService.list(new LambdaQueryWrapper<OGoodsInventoryBatch>()
                .eq(goodsId != null, OGoodsInventoryBatch::getGoodsId, goodsId)
                .eq(skuId != null, OGoodsInventoryBatch::getSkuId, skuId)
                .gt(OGoodsInventoryBatch::getCurrentQty, 0)
                .eq(OGoodsInventoryBatch::getStockStatus, 1)
                .orderByAsc(OGoodsInventoryBatch::getCreateTime)
                .orderByAsc(OGoodsInventoryBatch::getId));
        return getDataTable(batches);
    }

    /**
     * 查询库存批次明细
     *
     * @param id 库存记录ID (o_goods_inventory.id)
     */
    @PreAuthorize("@ss.hasPermi('report:stock:list')")
    @GetMapping(value = "/{id}")
    public AjaxResult getInfo(@PathVariable("id") Long id) {
        OGoodsInventory goodsInventory = goodsInventoryService.getById(id);
        if (goodsInventory != null) {
            List<OGoodsInventoryBatch> list = inventoryBatchService.listByInventoryId(id);
            return AjaxResult.success(list);
        }
        return success();
    }
}
