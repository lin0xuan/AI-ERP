package com.aierp.service.impl;

import com.aierp.mapper.OOrderMapper;
import com.aierp.mapper.OOrderShipWaybillMapper;
import com.aierp.model.entity.OOrder;
import com.aierp.model.entity.OOrderShipWaybill;
import com.aierp.service.PlatformEwaybillLocalService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@AllArgsConstructor
@Service
public class PlatformEwaybillLocalServiceImpl implements PlatformEwaybillLocalService {

    private final OOrderMapper orderMapper;
    private final OOrderShipWaybillMapper shipWaybillMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean commitWaybillCode(OOrder order, String trackNo, String waybillOrderId, String company,
                                     String goodsDetail, String logisticsCode, String templateUrl,
                                     String lockToken, String username, LocalDateTime now) {
        // 条件更新同时校验“取号中”状态与锁归属，并把运单号回写和锁清理放在同一事务的第一步
        int committed = orderMapper.update(null, new LambdaUpdateWrapper<OOrder>()
                .eq(OOrder::getId, order.getId())
                .eq(OOrder::getWaybillStatus, WAYBILL_STATUS_LOCKED)
                .eq(OOrder::getWaybillLockToken, lockToken)
                .and(w -> w.isNull(OOrder::getWaybillCode).or().eq(OOrder::getWaybillCode, ""))
                .set(OOrder::getWaybillCode, trackNo)
                .set(OOrder::getWaybillCompany, company)
                .set(OOrder::getWaybillStatus, 1)
                .set(OOrder::getWaybillLockToken, null)
                .set(OOrder::getWaybillLockTime, null)
                .set(OOrder::getUpdateTime, now)
                .set(OOrder::getUpdateBy, username));
        if (committed == 0) {
            return false;
        }
        // 面单记录与订单更新同事务：这里抛异常会回滚上面的订单回写，由调用方做平台单号补偿
        saveWaybillRecord(order, trackNo, waybillOrderId, goodsDetail, logisticsCode, templateUrl, now, username);
        return true;
    }

    private void saveWaybillRecord(OOrder order, String trackNo, String waybillOrderId, String goodsDetail,
                                   String logisticsCode, String templateUrl, LocalDateTime now, String username) {
        List<OOrderShipWaybill> list = shipWaybillMapper.selectList(new LambdaQueryWrapper<OOrderShipWaybill>()
                .eq(OOrderShipWaybill::getOrderId, order.getId())
                .orderByDesc(OOrderShipWaybill::getId)
                .last("LIMIT 1"));
        OOrderShipWaybill existing = list.isEmpty() ? null : list.get(0);
        if (existing == null) {
            OOrderShipWaybill record = new OOrderShipWaybill();
            record.setOrderId(order.getId());
            record.setShipOrderId(0L);
            record.setShopId(order.getShopId());
            record.setShopType(order.getShopType());
            record.setMerchantId(order.getMerchantId());
            record.setWaybillCode(trackNo);
            record.setLogisticsCode(logisticsCode);
            record.setWaybillOrderId(waybillOrderId);
            record.setTemplateUrl(templateUrl);
            record.setGoodsDetail(goodsDetail);
            record.setStatus(1);
            record.setCreateTime(now);
            record.setCreateBy(username);
            shipWaybillMapper.insert(record);
        } else {
            existing.setShipOrderId(existing.getShipOrderId() == null ? 0L : existing.getShipOrderId());
            existing.setShopId(order.getShopId());
            existing.setShopType(order.getShopType());
            existing.setMerchantId(order.getMerchantId());
            existing.setWaybillCode(trackNo);
            existing.setLogisticsCode(logisticsCode);
            existing.setWaybillOrderId(waybillOrderId);
            // 重新取号后旧的打印密文失效，需要重新获取
            existing.setPrintData(null);
            existing.setSign(null);
            existing.setParams(null);
            existing.setTemplateUrl(templateUrl);
            existing.setGoodsDetail(goodsDetail);
            existing.setStatus(1);
            existing.setUpdateTime(now);
            existing.setUpdateBy(username);
            shipWaybillMapper.updateById(existing);
        }
    }
}