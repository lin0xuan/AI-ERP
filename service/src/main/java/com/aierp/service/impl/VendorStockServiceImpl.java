package com.aierp.service.impl;

import com.aierp.common.PageQuery;
import com.aierp.common.PageResult;
import com.aierp.common.ResultVo;
import com.aierp.mapper.ErpWarehouseGoodsStockAlertMapper;
import com.aierp.mapper.ErpWarehouseGoodsStockBatchMapper;
import com.aierp.mapper.ErpWarehouseGoodsStockMapper;
import com.aierp.mapper.ErpWarehouseStockInItemMapper;
import com.aierp.mapper.ErpWarehouseStockInMapper;
import com.aierp.mapper.ErpSupplierMapper;
import com.aierp.mapper.OGoodsSkuMapper;
import com.aierp.common.utils.DateUtils;
import com.aierp.model.entity.ErpSupplier;
import com.aierp.model.entity.ErpWarehouseGoodsStock;
import com.aierp.model.entity.ErpWarehouseGoodsStockAlert;
import com.aierp.model.entity.ErpWarehouseGoodsStockBatch;
import com.aierp.model.entity.ErpWarehouseStockIn;
import com.aierp.model.entity.ErpWarehouseStockInItem;
import com.aierp.model.entity.OGoodsSku;
import com.aierp.model.query.VendorStockQuery;
import com.aierp.model.request.AlertSetRequest;
import com.aierp.model.request.StockInApplyRequest;
import com.aierp.model.vo.VendorStockInventoryVo;
import com.aierp.service.VendorStockService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.AllArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.stream.Collectors;

@AllArgsConstructor
@Service
public class VendorStockServiceImpl implements VendorStockService {

    private final ErpWarehouseGoodsStockMapper stockMapper;
    private final ErpWarehouseGoodsStockBatchMapper batchMapper;
    private final ErpWarehouseGoodsStockAlertMapper alertMapper;
    private final OGoodsSkuMapper goodsSkuMapper;
    private final ErpWarehouseStockInMapper stockInMapper;
    private final ErpWarehouseStockInItemMapper stockInItemMapper;
    private final ErpSupplierMapper supplierMapper;

    @Override
    public PageResult<VendorStockInventoryVo> queryInventoryPage(VendorStockQuery query, PageQuery pageQuery) {
        VendorStockQuery condition = query == null ? new VendorStockQuery() : query;
        LambdaQueryWrapper<ErpWarehouseGoodsStock> wrapper = buildStockWrapper(condition);
        Page<ErpWarehouseGoodsStock> page = stockMapper.selectPage(pageQuery.build(), wrapper);
        PageResult<VendorStockInventoryVo> result = PageResult.build();
        result.setRecords(toVoList(page.getRecords()));
        result.setTotal(page.getTotal());
        return result;
    }

    @Override
    public VendorStockInventoryVo getInventoryDetail(Long id) {
        if (id == null) {
            return null;
        }
        ErpWarehouseGoodsStock stock = stockMapper.selectById(id);
        if (stock == null) {
            return null;
        }
        List<VendorStockInventoryVo> list = toVoList(List.of(stock));
        return list.isEmpty() ? null : list.get(0);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo<Void> saveAlert(AlertSetRequest request, String username) {
        if (request == null || request.getWarehouseId() == null) {
            return ResultVo.error("缺少仓库ID");
        }
        if (request.getGoodsId() == null) {
            return ResultVo.error("缺少商品ID");
        }
        if (request.getAlertQty() == null || request.getAlertQty() < 0) {
            return ResultVo.error("预警阈值必须是不小于 0 的整数");
        }
        int status = request.getStatus() == null ? 1 : request.getStatus();
        if (status != 0 && status != 1) {
            return ResultVo.error("预警状态只能是 0（禁用）或 1（启用）");
        }
        List<ErpWarehouseGoodsStock> stocks = stockMapper.selectList(new LambdaQueryWrapper<ErpWarehouseGoodsStock>()
                .eq(ErpWarehouseGoodsStock::getWarehouseId, request.getWarehouseId())
                .eq(ErpWarehouseGoodsStock::getGoodsId, request.getGoodsId()));
        if (CollectionUtils.isEmpty(stocks)) {
            return ResultVo.error("未找到对应的仓库商品库存，无法设置预警");
        }
        ErpWarehouseGoodsStock stock = stocks.get(0);
        int currentQty = stocks.stream()
                .map(ErpWarehouseGoodsStock::getUsableNum)
                .filter(Objects::nonNull)
                .mapToInt(Integer::intValue)
                .sum();

        ErpWarehouseGoodsStockAlert existing = alertMapper.selectOne(new LambdaQueryWrapper<ErpWarehouseGoodsStockAlert>()
                .eq(ErpWarehouseGoodsStockAlert::getWarehouseId, request.getWarehouseId())
                .eq(ErpWarehouseGoodsStockAlert::getGoodsId, request.getGoodsId())
                .last("LIMIT 1"));
        LocalDateTime now = LocalDateTime.now();
        if (existing == null) {
            ErpWarehouseGoodsStockAlert alert = new ErpWarehouseGoodsStockAlert();
            alert.setWarehouseId(request.getWarehouseId());
            alert.setGoodsId(request.getGoodsId());
            alert.setGoodsName(StringUtils.hasText(request.getGoodsName()) ? request.getGoodsName() : stock.getGoodsName());
            alert.setSkuId(request.getSkuId() != null ? request.getSkuId() : stock.getErpGoodsSkuId());
            alert.setSkuCode(StringUtils.hasText(request.getSkuCode()) ? request.getSkuCode() : stock.getErpGoodsSign());
            alert.setSkuName(request.getSkuName());
            alert.setAlertQty(request.getAlertQty());
            alert.setCurrentQty(currentQty);
            alert.setStatus(status);
            alert.setRemark(request.getRemark());
            alert.setCreateBy(username);
            alert.setCreateTime(now);
            alert.setUpdateBy(username);
            alert.setUpdateTime(now);
            try {
                alertMapper.insert(alert);
            } catch (DuplicateKeyException e) {
                // 并发设置同一仓库商品阈值时，另一个请求已插入，改为更新已有记录
                ErpWarehouseGoodsStockAlert concurrent = alertMapper.selectOne(new LambdaQueryWrapper<ErpWarehouseGoodsStockAlert>()
                        .eq(ErpWarehouseGoodsStockAlert::getWarehouseId, request.getWarehouseId())
                        .eq(ErpWarehouseGoodsStockAlert::getGoodsId, request.getGoodsId())
                        .last("LIMIT 1"));
                if (concurrent == null) {
                    throw e;
                }
                updateAlert(concurrent, request, stock, currentQty, status, username, now);
            }
        } else {
            updateAlert(existing, request, stock, currentQty, status, username, now);
        }
        return ResultVo.success();
    }

    private void updateAlert(ErpWarehouseGoodsStockAlert alert, AlertSetRequest request, ErpWarehouseGoodsStock stock,
                             int currentQty, int status, String username, LocalDateTime now) {
        alert.setAlertQty(request.getAlertQty());
        alert.setCurrentQty(currentQty);
        alert.setStatus(status);
        alert.setRemark(request.getRemark());
        if (StringUtils.hasText(request.getGoodsName())) {
            alert.setGoodsName(request.getGoodsName());
        } else if (!StringUtils.hasText(alert.getGoodsName()) && stock != null) {
            alert.setGoodsName(stock.getGoodsName());
        }
        if (request.getSkuId() != null) {
            alert.setSkuId(request.getSkuId());
        } else if (alert.getSkuId() == null && stock != null) {
            alert.setSkuId(stock.getErpGoodsSkuId());
        }
        if (StringUtils.hasText(request.getSkuCode())) {
            alert.setSkuCode(request.getSkuCode());
        } else if (!StringUtils.hasText(alert.getSkuCode()) && stock != null) {
            alert.setSkuCode(stock.getErpGoodsSign());
        }
        if (StringUtils.hasText(request.getSkuName())) {
            alert.setSkuName(request.getSkuName());
        }
        alert.setUpdateBy(username);
        alert.setUpdateTime(now);
        alertMapper.updateById(alert);
    }

    @Override
    public PageResult<ErpWarehouseStockIn> queryStockInPage(String stockInNum, Long vendorId, String stockInTime,
                                                            Integer status, PageQuery pageQuery) {
        LambdaQueryWrapper<ErpWarehouseStockIn> wrapper = new LambdaQueryWrapper<ErpWarehouseStockIn>()
                .like(StringUtils.hasText(stockInNum), ErpWarehouseStockIn::getStockInNum, stockInNum)
                .eq(vendorId != null, ErpWarehouseStockIn::getVendorId, vendorId)
                .eq(status != null, ErpWarehouseStockIn::getStatus, status)
                .orderByDesc(ErpWarehouseStockIn::getCreateTime)
                .orderByDesc(ErpWarehouseStockIn::getId);
        if (StringUtils.hasText(stockInTime)) {
            try {
                LocalDate day = LocalDate.parse(stockInTime.trim());
                wrapper.ge(ErpWarehouseStockIn::getCreateTime, day.atStartOfDay())
                        .lt(ErpWarehouseStockIn::getCreateTime, day.plusDays(1).atStartOfDay());
            } catch (DateTimeParseException ignored) {
                // 非法日期不作为过滤条件
            }
        }
        Page<ErpWarehouseStockIn> page = stockInMapper.selectPage(pageQuery.build(), wrapper);
        return PageResult.build(page);
    }

    @Override
    public ErpWarehouseStockIn getStockInDetail(Long id) {
        if (id == null) {
            return null;
        }
        ErpWarehouseStockIn stockIn = stockInMapper.selectById(id);
        if (stockIn == null) {
            return null;
        }
        stockIn.setItemList(stockInItemMapper.selectList(new LambdaQueryWrapper<ErpWarehouseStockInItem>()
                .eq(ErpWarehouseStockInItem::getStockInId, id)
                .orderByAsc(ErpWarehouseStockInItem::getId)));
        return stockIn;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public ResultVo<Long> applyStockIn(StockInApplyRequest request, Long applyId, String username) {
        if (request == null || request.getVendorId() == null) {
            return ResultVo.error("请选择供应商（云仓）");
        }
        if (!StringUtils.hasText(request.getApplyMan())) {
            return ResultVo.error("请填写申请人");
        }
        if (!StringUtils.hasText(request.getApplyMobile())) {
            return ResultVo.error("请填写申请人电话");
        }
        String mobile = request.getApplyMobile().trim();
        if (!mobile.matches("^1[3-9]\\d{9}$")) {
            return ResultVo.error("申请人电话格式不正确");
        }
        if (CollectionUtils.isEmpty(request.getItems())) {
            return ResultVo.error("请添加入库商品明细");
        }
        ErpSupplier supplier = supplierMapper.selectById(request.getVendorId());
        if (supplier == null) {
            return ResultVo.error("供应商（云仓）不存在");
        }
        int total = 0;
        Set<Long> goodsSet = new HashSet<>();
        for (StockInApplyRequest.Item item : request.getItems()) {
            if (item == null || item.getGoodsId() == null) {
                return ResultVo.error("商品明细缺少商品ID");
            }
            if (item.getQuantity() == null || item.getQuantity() <= 0) {
                return ResultVo.error("商品数量必须大于 0");
            }
            total = Math.addExact(total, item.getQuantity());
            goodsSet.add(item.getGoodsId());
        }
        LocalDateTime now = LocalDateTime.now();
        String stockInNum = "SI" + DateUtils.parseDateToStr("yyyyMMddHHmmss", now)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));

        ErpWarehouseStockIn stockIn = new ErpWarehouseStockIn();
        stockIn.setStockInNum(stockInNum);
        stockIn.setSourceType(1);
        stockIn.setStockInType(1);
        stockIn.setGoodsUnit(goodsSet.size());
        stockIn.setGoodsSkuUnit(request.getItems().size());
        stockIn.setTotal(total);
        stockIn.setRemark(request.getRemark());
        stockIn.setApplyId(applyId == null ? 0L : applyId);
        stockIn.setApplyMan(request.getApplyMan().trim());
        stockIn.setApplyMobile(mobile);
        stockIn.setStatus(0);
        stockIn.setVendorId(supplier.getId());
        stockIn.setVendorName(supplier.getName());
        stockIn.setMerchantId(supplier.getMerchantId() == null ? 0L : supplier.getMerchantId());
        stockIn.setCreateBy(username);
        stockIn.setCreateTime(now);
        stockIn.setUpdateBy(username);
        stockIn.setUpdateTime(now);
        stockInMapper.insert(stockIn);

        for (StockInApplyRequest.Item item : request.getItems()) {
            ErpWarehouseStockInItem entity = new ErpWarehouseStockInItem();
            entity.setStockInId(stockIn.getId());
            entity.setGoodsId(item.getGoodsId());
            entity.setGoodsNo(item.getGoodsNo());
            entity.setGoodsName(item.getGoodsName());
            entity.setGoodsImage(item.getGoodsImage());
            entity.setSkuName(item.getSkuName());
            entity.setQuantity(item.getQuantity());
            entity.setInQuantity(0);
            entity.setRemark(item.getRemark());
            entity.setStatus(0);
            entity.setVendorId(supplier.getId());
            entity.setMerchantId(stockIn.getMerchantId());
            entity.setCreateBy(username);
            entity.setCreateTime(now);
            entity.setUpdateBy(username);
            entity.setUpdateTime(now);
            stockInItemMapper.insert(entity);
        }
        return ResultVo.success(stockIn.getId());
    }

    private LambdaQueryWrapper<ErpWarehouseGoodsStock> buildStockWrapper(VendorStockQuery query) {
        LambdaQueryWrapper<ErpWarehouseGoodsStock> wrapper = new LambdaQueryWrapper<ErpWarehouseGoodsStock>()
                .eq(query.getGoodsId() != null, ErpWarehouseGoodsStock::getGoodsId, query.getGoodsId())
                .eq(query.getSkuId() != null, ErpWarehouseGoodsStock::getErpGoodsSkuId, query.getSkuId())
                .like(StringUtils.hasText(query.getGoodsName()), ErpWarehouseGoodsStock::getGoodsName, query.getGoodsName())
                .eq(query.getMerchantId() != null, ErpWarehouseGoodsStock::getMerchantId, query.getMerchantId())
                .eq(query.getWarehouseId() != null, ErpWarehouseGoodsStock::getWarehouseId, query.getWarehouseId());
        if (StringUtils.hasText(query.getGoodsNum())) {
            wrapper.and(w -> w.like(ErpWarehouseGoodsStock::getGoodsNo, query.getGoodsNum())
                    .or().like(ErpWarehouseGoodsStock::getErpGoodsNo, query.getGoodsNum())
                    .or().like(ErpWarehouseGoodsStock::getSellerGoodsSign, query.getGoodsNum()));
        }
        if (StringUtils.hasText(query.getSkuCode())) {
            List<Long> matchedSkuIds = findSkuIdsByCode(query.getSkuCode());
            wrapper.and(w -> {
                w.like(ErpWarehouseGoodsStock::getErpGoodsSign, query.getSkuCode())
                        .or().like(ErpWarehouseGoodsStock::getSellerGoodsSign, query.getSkuCode());
                if (!matchedSkuIds.isEmpty()) {
                    w.or().in(ErpWarehouseGoodsStock::getErpGoodsSkuId, matchedSkuIds);
                }
            });
        }
        if (Boolean.TRUE.equals(query.getOnlyAlert())) {
            // 阈值按同一仓库下同一仓库商品（warehouse_id + goods_id）的可用库存合计触发，与设置阈值时的快照口径一致
            wrapper.apply("EXISTS (SELECT 1 FROM erp_warehouse_goods_stock_alert a"
                    + " WHERE a.warehouse_id = erp_warehouse_goods_stock.warehouse_id"
                    + " AND a.goods_id = erp_warehouse_goods_stock.goods_id"
                    + " AND a.status = 1"
                    + " AND COALESCE((SELECT SUM(s2.usable_num) FROM erp_warehouse_goods_stock s2"
                    + " WHERE s2.warehouse_id = erp_warehouse_goods_stock.warehouse_id"
                    + " AND s2.goods_id = erp_warehouse_goods_stock.goods_id), 0) <= a.alert_qty)");
        }
        wrapper.orderByDesc(ErpWarehouseGoodsStock::getId);
        return wrapper;
    }

    private List<Long> findSkuIdsByCode(String skuCode) {
        List<OGoodsSku> skus = goodsSkuMapper.selectList(new LambdaQueryWrapper<OGoodsSku>()
                .select(OGoodsSku::getId)
                .like(OGoodsSku::getSkuCode, skuCode));
        List<Long> ids = new ArrayList<>();
        for (OGoodsSku sku : skus) {
            Long id = parseLong(sku.getId());
            if (id != null) {
                ids.add(id);
            }
        }
        return ids;
    }

    private List<VendorStockInventoryVo> toVoList(List<ErpWarehouseGoodsStock> stocks) {
        if (CollectionUtils.isEmpty(stocks)) {
            return new ArrayList<>();
        }
        List<Long> inventoryIds = stocks.stream().map(ErpWarehouseGoodsStock::getId)
                .filter(Objects::nonNull).collect(Collectors.toList());
        List<Long> goodsIds = stocks.stream().map(ErpWarehouseGoodsStock::getGoodsId)
                .filter(Objects::nonNull).distinct().collect(Collectors.toList());
        List<Long> skuIds = stocks.stream().map(ErpWarehouseGoodsStock::getErpGoodsSkuId)
                .filter(Objects::nonNull).distinct().collect(Collectors.toList());

        Map<Long, List<ErpWarehouseGoodsStockBatch>> batchMap = new HashMap<>();
        if (!inventoryIds.isEmpty()) {
            batchMap = batchMapper.selectList(new LambdaQueryWrapper<ErpWarehouseGoodsStockBatch>()
                            .in(ErpWarehouseGoodsStockBatch::getInventoryId, inventoryIds)
                            .orderByAsc(ErpWarehouseGoodsStockBatch::getCreateTime)
                            .orderByAsc(ErpWarehouseGoodsStockBatch::getId))
                    .stream().collect(Collectors.groupingBy(ErpWarehouseGoodsStockBatch::getInventoryId));
        }
        Map<String, ErpWarehouseGoodsStockAlert> alertMap = new HashMap<>();
        if (!goodsIds.isEmpty()) {
            alertMap = alertMapper.selectList(new LambdaQueryWrapper<ErpWarehouseGoodsStockAlert>()
                            .in(ErpWarehouseGoodsStockAlert::getGoodsId, goodsIds))
                    .stream().collect(Collectors.toMap(
                            a -> alertKey(a.getWarehouseId(), a.getGoodsId()),
                            Function.identity(), (a, b) -> a));
        }
        Map<String, Integer> usableSumMap = loadUsableSums(stocks, goodsIds);
        Map<Long, OGoodsSku> skuMap = new HashMap<>();
        if (!skuIds.isEmpty()) {
            List<String> skuIdStrings = skuIds.stream().map(String::valueOf).collect(Collectors.toList());
            skuMap = goodsSkuMapper.selectBatchIds(skuIdStrings).stream()
                    .filter(s -> parseLong(s.getId()) != null)
                    .collect(Collectors.toMap(s -> parseLong(s.getId()), Function.identity(), (a, b) -> a));
        }

        List<VendorStockInventoryVo> result = new ArrayList<>(stocks.size());
        for (ErpWarehouseGoodsStock stock : stocks) {
            VendorStockInventoryVo vo = new VendorStockInventoryVo();
            vo.setId(stock.getId());
            vo.setWarehouseId(stock.getWarehouseId());
            vo.setWarehouseName(stock.getWarehouseName());
            vo.setWarehouseType(stock.getWarehouseType());
            vo.setMerchantId(stock.getMerchantId());
            vo.setGoodsId(stock.getGoodsId());
            vo.setGoodsName(stock.getGoodsName());
            vo.setGoodsNo(StringUtils.hasText(stock.getGoodsNo()) ? stock.getGoodsNo() : stock.getErpGoodsNo());
            vo.setErpGoodsId(stock.getErpGoodsId());
            vo.setErpGoodsSkuId(stock.getErpGoodsSkuId());
            vo.setSellerGoodsSign(stock.getSellerGoodsSign());
            vo.setErpGoodsSign(stock.getErpGoodsSign());
            vo.setErpGoodsNo(stock.getErpGoodsNo());
            vo.setTotalNum(stock.getTotalNum());
            vo.setUsableNum(stock.getUsableNum());
            vo.setQuantity(stock.getUsableNum());
            vo.setStockStatus(stock.getStockStatus());
            vo.setStockType(stock.getStockType());
            vo.setCreateTime(stock.getCreateTime());
            vo.setUpdateTime(stock.getUpdateTime());

            OGoodsSku sku = stock.getErpGoodsSkuId() == null ? null : skuMap.get(stock.getErpGoodsSkuId());
            if (sku != null) {
                vo.setSkuId(parseLong(sku.getId()));
                vo.setSkuCode(sku.getSkuCode());
                vo.setSkuName(sku.getSkuName());
                vo.setGoodsImg(sku.getColorImage());
            }
            if (!StringUtils.hasText(vo.getSkuCode())) {
                vo.setSkuCode(StringUtils.hasText(stock.getErpGoodsSign()) ? stock.getErpGoodsSign() : stock.getSellerGoodsSign());
            }

            String key = alertKey(stock.getWarehouseId(), stock.getGoodsId());
            ErpWarehouseGoodsStockAlert alert = alertMap.get(key);
            boolean alerting = false;
            if (alert != null) {
                vo.setAlertId(alert.getId());
                vo.setAlertQty(alert.getAlertQty());
                vo.setAlertStatus(alert.getStatus());
                vo.setAlertRemark(alert.getRemark());
                Integer totalUsable = usableSumMap.get(key);
                if (totalUsable == null) {
                    totalUsable = stock.getUsableNum() == null ? 0 : stock.getUsableNum();
                }
                alerting = alert.getStatus() != null && alert.getStatus() == 1
                        && alert.getAlertQty() != null
                        && totalUsable <= alert.getAlertQty();
            }
            vo.setAlerting(alerting);
            vo.setDetailList(batchMap.getOrDefault(stock.getId(), Collections.emptyList()));
            result.add(vo);
        }
        return result;
    }

    private Map<String, Integer> loadUsableSums(List<ErpWarehouseGoodsStock> stocks, List<Long> goodsIds) {
        Map<String, Integer> sums = new HashMap<>();
        if (CollectionUtils.isEmpty(stocks) || CollectionUtils.isEmpty(goodsIds)) {
            return sums;
        }
        List<Long> warehouseIds = stocks.stream()
                .map(ErpWarehouseGoodsStock::getWarehouseId)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        QueryWrapper<ErpWarehouseGoodsStock> wrapper = new QueryWrapper<>();
        wrapper.select("warehouse_id", "goods_id", "SUM(usable_num) AS usable_total")
                .in("goods_id", goodsIds)
                .groupBy("warehouse_id", "goods_id");
        if (!warehouseIds.isEmpty()) {
            wrapper.in("warehouse_id", warehouseIds);
        }
        for (Map<String, Object> row : stockMapper.selectMaps(wrapper)) {
            Long warehouseId = toLong(row.get("warehouse_id"));
            Long goodsId = toLong(row.get("goods_id"));
            if (warehouseId == null || goodsId == null) {
                continue;
            }
            Number total = row.get("usable_total") instanceof Number ? (Number) row.get("usable_total") : null;
            sums.put(alertKey(warehouseId, goodsId), total == null ? 0 : total.intValue());
        }
        return sums;
    }

    private Long toLong(Object value) {
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        return value == null ? null : parseLong(String.valueOf(value));
    }

    private String alertKey(Long warehouseId, Long goodsId) {
        return warehouseId + ":" + goodsId;
    }

    private Long parseLong(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Long.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}