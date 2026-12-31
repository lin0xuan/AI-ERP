package com.aierp.erp.controller.erp;

import com.aierp.common.AjaxResult;
import com.aierp.common.PageQuery;
import com.aierp.common.TableDataInfo;
import com.aierp.model.entity.ErpWarehouse;
import com.aierp.model.entity.ErpWarehousePosition;
import com.aierp.security.common.BaseController;
import com.aierp.service.ErpWarehouseGoodsService;
import com.aierp.service.ErpWarehousePositionService;
import com.aierp.service.ErpWarehouseService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.AllArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;

@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/warehouse")
public class WarehouseController extends BaseController {
    private final ErpWarehouseService warehouseService;
    private final ErpWarehousePositionService positionService;
    private final ErpWarehouseGoodsService warehouseGoodsService;

    /**
     * 仓库商品库存列表
     */
    @PreAuthorize("@ss.hasPermi('wms:warehouse:list')")
    @GetMapping("/goods/item_list")
    public TableDataInfo goodsItemList(String goodsName, String skuCode, PageQuery pageQuery) {
        return getDataTable(warehouseGoodsService.queryPageList(goodsName, skuCode, pageQuery));
    }

    /**
     * 关联ERP商品SKU
     */
    @PreAuthorize("@ss.hasPermi('wms:warehouse:edit')")
    @PostMapping("/goods/linkErpGoodsSku")
    public AjaxResult linkErpGoodsSku(@RequestBody java.util.Map<String, Object> params) {
        Object id = params.get("id");
        Object erpGoodsSkuId = params.get("erpGoodsSkuId");
        if (id == null || erpGoodsSkuId == null) {
            return error("缺少参数：id 或 erpGoodsSkuId");
        }
        try {
            boolean updated = warehouseGoodsService.linkErpSku(
                    Long.valueOf(id.toString()), Long.valueOf(erpGoodsSkuId.toString()));
            return updated ? success() : error("关联失败，商品不存在");
        } catch (NumberFormatException e) {
            return error("参数格式错误");
        }
    }
    @PreAuthorize("@ss.hasPermi('wms:warehouse:list')")
    @GetMapping("/list")
    public TableDataInfo list(ErpWarehouse bo)
    {
        LambdaQueryWrapper<ErpWarehouse> qw = new LambdaQueryWrapper<ErpWarehouse>()
                .eq(bo.getStatus()!=null, ErpWarehouse::getStatus, bo.getStatus())
                .like(StringUtils.hasText(bo.getWarehouseNo()), ErpWarehouse::getWarehouseNo,bo.getWarehouseNo())
                .like(StringUtils.hasText(bo.getWarehouseName()), ErpWarehouse::getWarehouseName,bo.getWarehouseName())
                ;
        List<ErpWarehouse> erpWarehouses = warehouseService.list(qw);
        return getDataTable(erpWarehouses);
    }

    @PreAuthorize("@ss.hasPermi('wms:warehouse:query')")
    @GetMapping(value = "/{id}")
    public AjaxResult getInfo(@PathVariable("id") Long id)
    {
        return success(warehouseService.getById(id));
    }
    @PreAuthorize("@ss.hasPermi('wms:warehouse:add')")
    @PostMapping
    public AjaxResult add(@RequestBody ErpWarehouse warehouse)
    {
        warehouse.setCreateBy(getUsername());
        warehouse.setCreateTime(LocalDateTime.now());
        boolean save = warehouseService.save(warehouse);
        if(save){
            ErpWarehousePosition position = new ErpWarehousePosition();
            position.setWarehouseId(warehouse.getId());
            position.setParentId(0l);
            position.setParentId1(0l);
            position.setParentId2(0l);
            position.setNumber(warehouse.getWarehouseNo());
            position.setName(warehouse.getWarehouseName());
            position.setIsDelete(0);
            position.setAddress(warehouse.getAddress());
            position.setRemark(warehouse.getRemark());
            position.setCreateBy(getUsername());
            position.setCreateTime(LocalDateTime.now());
            positionService.save(position);
        }
        return AjaxResult.success();
    }
    @PreAuthorize("@ss.hasPermi('wms:warehouse:edit')")
    @PutMapping
    public AjaxResult edit(@RequestBody ErpWarehouse warehouse)
    {
        warehouse.setUpdateBy(getUsername());
        warehouse.setUpdateTime(LocalDateTime.now());
        return toAjax(warehouseService.updateById(warehouse));
    }
	@PreAuthorize("@ss.hasPermi('wms:warehouse:remove')")
	@DeleteMapping("/{ids}")
	public AjaxResult remove(@PathVariable Long[] ids)
	{
	    return toAjax(warehouseService.removeBatchByIds(Arrays.stream(ids).toList()));
	}

	/**
     * 查询云仓列表（用于发货云仓选择，排除本地仓 LOCAL）
     */
    @PreAuthorize("@ss.hasPermi('wms:warehouse:list')")
    @GetMapping("/cloud_list")
    public TableDataInfo cloudList()
    {
        LambdaQueryWrapper<ErpWarehouse> qw = new LambdaQueryWrapper<ErpWarehouse>()
                .ne(ErpWarehouse::getWarehouseType, "LOCAL")
                .eq(ErpWarehouse::getStatus, 1)
                .orderByDesc(ErpWarehouse::getCreateTime);
        List<ErpWarehouse> list = warehouseService.list(qw);
        return getDataTable(list);
    }

    /**
     * 查询所有可用仓库（仅总部查询）
     */
    @PreAuthorize("@ss.hasPermi('wms:warehouse:list')")
    @GetMapping("/my_available_list")
    public AjaxResult myAvailableList()
	{
	    LambdaQueryWrapper<ErpWarehouse> qw = new LambdaQueryWrapper<ErpWarehouse>()
	            .eq(ErpWarehouse::getStatus, 1);
	    List<ErpWarehouse> list = warehouseService.list(qw);
	    return success(list);
	}

	@PreAuthorize("@ss.hasPermi('wms:position:list')")
	@GetMapping("/position/list")
    public TableDataInfo positionList(Long warehouseId)
    {
        LambdaQueryWrapper<ErpWarehousePosition> qw = new LambdaQueryWrapper<ErpWarehousePosition>()
                .eq(ErpWarehousePosition::getWarehouseId,warehouseId)
                ;
        List<ErpWarehousePosition> list = positionService.list(qw);
        return getDataTable(list);
    }
    @PreAuthorize("@ss.hasPermi('wms:position:list')")
    @GetMapping("/position/search")
    public TableDataInfo searchPosition(Long warehouseId,String number)
    {
        LambdaQueryWrapper<ErpWarehousePosition> qw = new LambdaQueryWrapper<ErpWarehousePosition>()
                .eq(ErpWarehousePosition::getWarehouseId,warehouseId)
                .like(ErpWarehousePosition::getNumber,number)
                ;
        List<ErpWarehousePosition> list = positionService.list(qw);
        return getDataTable(list);
    }


    @PreAuthorize("@ss.hasPermi('wms:position:add')")
    @PostMapping("/position")
    public AjaxResult positionAdd(@RequestBody ErpWarehousePosition position) {
        position.setCreateBy(getUsername());
        position.setCreateTime(LocalDateTime.now());
        position.setParentId1(0l);
        position.setParentId2(0l);
        positionService.save(position);

        return AjaxResult.success();
    }

    @PreAuthorize("@ss.hasPermi('wms:position:query')")
    @GetMapping(value = "/position/{id}")
    public AjaxResult getPositionInfo(@PathVariable("id") Long id)
    {
        return success(positionService.getById(id));
    }

    @PreAuthorize("@ss.hasPermi('wms:position:edit')")
    @PutMapping("/position")
    public AjaxResult positionEdit(@RequestBody ErpWarehousePosition position)
    {
        position.setUpdateBy(getUsername());
        position.setUpdateTime(LocalDateTime.now());
        return toAjax(positionService.updateById(position));
    }
    @PreAuthorize("@ss.hasPermi('wms:position:remove')")
    @DeleteMapping("/position/{ids}")
    public AjaxResult positionRemove(@PathVariable Long[] ids)
    {
        return toAjax(positionService.removeBatchByIds(Arrays.stream(ids).toList()));
    }

}
