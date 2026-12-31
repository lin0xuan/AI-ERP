package com.aierp.erp.controller.erp;

import com.aierp.common.*;
import com.aierp.model.entity.OGoods;
import com.aierp.model.entity.OGoodsSku;
import com.aierp.model.entity.ErpSupplierProductItem;
import com.aierp.model.bo.GoodsAddBo;
import com.aierp.model.query.GoodsQuery;
import com.aierp.model.query.GoodsSkuQuery;
import com.aierp.model.vo.GoodsSpecListVo;
import com.aierp.security.common.BaseController;
import com.aierp.service.OGoodsService;
import com.aierp.service.OGoodsSkuService;
import com.aierp.mapper.ErpSupplierProductItemMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.AllArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 商品管理Controller
 * 
 * @author qihang
 * @date 2023-12-29
 */
@AllArgsConstructor
@RestController
@RequestMapping("/api/erp-api/goods")
public class GoodsController extends BaseController
{
    private final OGoodsService goodsService;
    private final OGoodsSkuService skuService;
    private final ErpSupplierProductItemMapper supplierProductItemMapper;

    /**
     * 删除商品SKU（兼容前端历史路径）
     */
    @PreAuthorize("@ss.hasPermi('goods:goods:remove')")
    @DeleteMapping("/goodsSkuDel/{id}")
    public AjaxResult deleteGoodsSku(@PathVariable Long id) {
        return skuService.removeById(id) ? success() : error("删除失败");
    }

    /**
     * 搜索商品SKU
     * 条件：商品编码、SKU、商品名称
     */
    @PreAuthorize("@ss.hasPermi('goods:goods:list')")
    @GetMapping("/searchSku")
    public TableDataInfo searchSkuBy(Long goodsId, String keyword, Long supplierId)
    {
        if(goodsId!=null&&goodsId>0){
            List<OGoodsSku> oGoodsSkus = goodsService.querySkuByGoodsId(goodsId);
            return getDataTable(oGoodsSkus);
        }else {
            List<GoodsSpecListVo> list = goodsService.searchGoodsSpec(keyword);
            // 如果有供应商ID，查询供应商价格
            if (supplierId != null && list != null && !list.isEmpty()) {
                for (GoodsSpecListVo vo : list) {
                    if (vo.getSkuId() != null) {
                        try {
                            Long skuIdLong = Long.parseLong(vo.getSkuId());
                            var item = supplierProductItemMapper.selectOne(new LambdaQueryWrapper<ErpSupplierProductItem>()
                                    .eq(ErpSupplierProductItem::getSupplierId, supplierId)
                                    .eq(ErpSupplierProductItem::getErpGoodsSkuId, skuIdLong)
                                    .last("LIMIT 1"));
                            if (item != null && item.getPrice() != null) {
                                vo.setSupplierPrice(item.getPrice());
                            }
                        } catch (NumberFormatException ignored) {}
                    }
                }
            }
            return getDataTable(list);
        }
    }

    @PreAuthorize("@ss.hasPermi('goods:goods:list')")
    @GetMapping("/sku_list")
    public TableDataInfo skuList(GoodsSkuQuery bo, PageQuery pageQuery)
    {
        var pageList = goodsService.querySkuPageList(bo,pageQuery);
        return getDataTable(pageList);
    }

    /**
     * 查询商品管理列表
     */
    @PreAuthorize("@ss.hasPermi('goods:goods:list')")
    @GetMapping("/list")
    public TableDataInfo list(GoodsQuery goods, PageQuery pageQuery)
    {
        PageResult<OGoods> pageList = goodsService.queryPageList(goods, pageQuery);
        return getDataTable(pageList);
    }

    /**
     * 获取商品管理详细信息
     */
    @PreAuthorize("@ss.hasPermi('goods:goods:query')")
    @GetMapping(value = "/{id}")
    public AjaxResult getInfo(@PathVariable("id") Long id)
    {
        return success(goodsService.selectGoodsById(id));
    }
    /**
     * 获取商品管理详细信息
     */
    @PreAuthorize("@ss.hasPermi('goods:goods:query')")
    @GetMapping(value = "/sku/{id}")
    public AjaxResult getSkuInfo(@PathVariable("id") Long id)
    {
        return success(skuService.getById(id));
    }
    /**
     * 新增商品管理
     */
    @PreAuthorize("@ss.hasPermi('goods:goods:add')")
    @PostMapping("/add")
    public AjaxResult add(@RequestBody GoodsAddBo goods)
    {
        ResultVo<Long> resultVo = goodsService.insertGoods(getUsername(), goods);
        if(resultVo.getCode()!=0) return AjaxResult.error(resultVo.getMsg());
        else return AjaxResult.success(resultVo.getData());
//        goods.setCreateBy(getUsername());
//        int result = goodsService.insertGoods(goods);
//        if(result == -1) new AjaxResult(501,"商品编码已存在");
//        return toAjax(1);
    }

    @PreAuthorize("@ss.hasPermi('goods:goods:add')")
    @PostMapping("/addSku")
    public AjaxResult addSkuCompatibility(@RequestBody OGoodsSku goodsSku) {
        return addSku(goodsSku);
    }

    @PreAuthorize("@ss.hasPermi('goods:goods:edit')")
    @PutMapping("/updateGoodsStatus")
    public AjaxResult updateGoodsStatus(@RequestBody OGoods goods) {
        if (!StringUtils.hasText(goods.getId())) return AjaxResult.error("商品ID不能为空");
        if (goods.getStatus() == null || (goods.getStatus() != 1 && goods.getStatus() != 2)) {
            return AjaxResult.error("商品状态仅支持上架或下架");
        }
        if (goodsService.getById(goods.getId()) == null) return AjaxResult.error("商品不存在");
        goodsService.updateGoodsStatus(goods.getId(), goods.getStatus(), getUsername());
        return AjaxResult.success();
    }

    @PreAuthorize("@ss.hasPermi('goods:goods:add')")
    @GetMapping("/generateGoodsNumber")
    public AjaxResult generateGoodsNumber() {
        for (int attempt = 0; attempt < 5; attempt++) {
            String number = "G" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                    + String.format("%04d", ThreadLocalRandom.current().nextInt(10000));
            if (goodsService.count(new LambdaQueryWrapper<OGoods>().eq(OGoods::getGoodsNum, number)) == 0) {
                return AjaxResult.success(number);
            }
        }
        return AjaxResult.error("商品编号生成失败，请重试");
    }

    @PreAuthorize("@ss.hasPermi('goods:goods:add')")
    @PostMapping("/goodsSku")
    public AjaxResult addSku(@RequestBody OGoodsSku goodsSku)
    {

        int result = goodsService.insertGoodsSku(goodsSku);
        if (result == -1) {
            return new AjaxResult(501, "商品编码已存在");
        }
        return toAjax(result);
    }

    /**
     * 修改商品管理
     */
    @PreAuthorize("@ss.hasPermi('goods:goods:edit')")
    @PutMapping
    public AjaxResult edit(@RequestBody OGoods goods) {
        var result = goodsService.updateGoods(goods);
        if(result.getCode()!=0) return AjaxResult.error(result.getMsg());
        else return AjaxResult.success();
    }

    /**
     * 修改商品基本资料
     * @param sku
     * @return
     */
    @PreAuthorize("@ss.hasPermi('goods:goods:edit')")
    @PutMapping("/sku")
    public AjaxResult editSku(@RequestBody OGoodsSku sku)
    {
        String skuName="";
        if(StringUtils.hasText(sku.getColorValue())){
            skuName+=sku.getColorValue();
        }
        if(StringUtils.hasText(sku.getSizeValue())){
            skuName+=" "+sku.getSizeValue();
        }
        if(StringUtils.hasText(sku.getStyleValue())){
            skuName+=" "+sku.getStyleValue();
        }
        sku.setSkuName(skuName);

        return toAjax(skuService.updateById(sku));
    }

    /**
     * 删除商品管理
     */
    @PreAuthorize("@ss.hasPermi('goods:goods:remove')")
    @DeleteMapping("/del/{ids}")
    public AjaxResult remove(@PathVariable Long[] ids)
    {
        int result = goodsService.deleteGoodsByIds(ids);
        if(result==0) return AjaxResult.success();
        else if (result==-100) return AjaxResult.error("有关联的订单，不能删除！");
        else return AjaxResult.error();
    }

//    @RequestMapping(value = "/api/erp-api/goods_sku_import", method = RequestMethod.POST)
//    public AjaxResult orderSendExcel(@RequestPart("file") MultipartFile file) throws IOException, InvalidFormatException {
//
//        String fileName = file.getOriginalFilename();
//        String dir = System.getProperty("user.dir");
//        String destFileName = dir + File.separator + "/import/uploadedfiles_" + fileName;
//        System.out.println(destFileName);
//        File destFile = new File(destFileName);
//        file.transferTo(destFile);
//        InputStream fis = null;
//        fis = new FileInputStream(destFileName);
//        if (fis == null) return AjaxResult.error("没有文件");
//
//        Workbook workbook = null;
//
//        try {
//            if (fileName.toLowerCase().endsWith("xlsx")) {
//                workbook = new XSSFWorkbook(fis);
//            } else if (fileName.toLowerCase().endsWith("xls")) {
//                workbook = new HSSFWorkbook(fis);
//            }
//            // workbook = new HSSFWorkbook(fis);
//        } catch (Exception ex) {
//            return AjaxResult.error(ex.getMessage());
//        }
//
//        if (workbook == null) return AjaxResult.error(502, "未读取到Excel文件");
//
//        /****************开始处理excel****************/
//        int success = 0;
//        int fail = 0;
//        Sheet sheet = null;
//        try {
//            sheet = workbook.getSheetAt(0);
//            int lastRowNum = sheet.getLastRowNum();//最后一行索引
//            Row row = null;
//
//            for (int i = 1; i <= lastRowNum; i++) {
//                row = sheet.getRow(i);
//                //数据
//                OGoodsSku  sku = new OGoodsSku();
//                for(int c=0;c<6;c++){
//                    Cell cell = row.getCell(c);
//                    String cellValue = "";
//                    if (cell != null) {
//                        if (cell.getCellType() == CellType.STRING) {
//                            cellValue = cell.getStringCellValue().replace("\t", "");
//                        } else if (cell.getCellType() == CellType.NUMERIC) {
//                            cellValue = NumberToTextConverter.toText(cell.getNumericCellValue()).replace("\t", "");
//                        }
//                    }
//                    if(c == 1) {
//                        if(StringUtils.hasText(cellValue) ){
//                            sku.setOuterErpGoodsId(cellValue);
//                        }else {
//                            sku.setOuterErpGoodsId("0");
//                        }
//                    }
//                    if(StringUtils.hasText(cellValue)) {
//                        if (c == 0) {
//                            sku.setOuterErpSkuId(cellValue);
//                        } else if (c == 2) {
//                            sku.setSkuCode(cellValue);
//                        } else if (c == 3) {
//                            sku.setSkuName(cellValue);
//                        } else if (c == 4) {
//                            sku.setColorImage(cellValue);
//                        } else if (c == 5) {
//                            sku.setRemark(cellValue);
//                        }
//                    }
//                }
//                goodsService.insertGoodsSku(sku);
//                success++;
//            }
//
//
//        } catch (Exception ex) {
//           fail++;
//            ex.printStackTrace();
//        }
//        Map<String, Integer> result = new HashMap<>();
//        result.put("success",success);
//        result.put("fail",fail);
//        return AjaxResult.success(result);
//    }
}
