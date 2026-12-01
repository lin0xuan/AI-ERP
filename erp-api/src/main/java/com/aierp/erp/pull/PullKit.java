package com.aierp.erp.pull;

import com.aierp.common.ResultVo;
import com.aierp.common.api.ShopApiParams;
import com.aierp.erp.service.ShopApiCommon;
import com.aierp.model.entity.OShop;
import com.aierp.model.entity.OShopPullLasttime;
import com.aierp.model.entity.OShopPullLogs;
import com.aierp.erp.serviceImpl.ShopSyncService;
import com.aierp.service.OShopPullLasttimeService;
import com.aierp.service.OShopPullLogsService;
import com.aierp.service.OShopService;
import com.aierp.service.ShopGoodsService;
import com.aierp.service.ShopOrderService;
import com.aierp.service.ShopRefundService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * Shared shop lookup, amount conversion and pull logging for platform importers.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PullKit {
    public final ShopApiCommon shopApiCommon;
    public final OShopService shopService;
    public final ShopOrderService shopOrderService;
    public final ShopRefundService shopRefundService;
    public final ShopGoodsService shopGoodsService;
    public final ShopSyncService shopSyncService;
    public final OShopPullLogsService pullLogsService;
    public final OShopPullLasttimeService pullLasttimeService;

    public static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public OShop getShop(Long shopId) {
        if (shopId == null || shopId <= 0) return null;
        return shopService.getById(shopId);
    }

    public ShopApiParams chk(OShop shop, int expectedType) {
        return shopApiCommon.checkBefore(shop.getId(), expectedType).getData();
    }

    public Integer fen(String value) {
        if (!StringUtils.hasText(value)) return 0;
        try {
            return (int) Math.round(Double.parseDouble(value) * 100);
        } catch (Exception e) {
            return 0;
        }
    }

    public Integer fen(Double value) {
        return value == null ? 0 : (int) Math.round(value * 100);
    }

    public Integer fen(double value) {
        return (int) Math.round(value * 100);
    }

    public Long ts(String time) {
        if (!StringUtils.hasText(time)) return null;
        try {
            return LocalDateTime.parse(time, DT).toEpochSecond(ZoneOffset.ofHours(8));
        } catch (DateTimeParseException ignored) {
            // try ISO-8601 below
        }
        try {
            return Instant.parse(time).getEpochSecond();
        } catch (Exception ignored) {
            return null;
        }
    }

    public void logMsg(OShop shop, String type, String params, String result, long begin) {
        try {
            OShopPullLogs row = new OShopPullLogs();
            row.setShopId(shop.getId());
            row.setMerchantId(shop.getMerchantId());
            row.setShopType(shop.getType());
            row.setPullType(type);
            row.setPullWay("拉取");
            row.setPullParams(params);
            row.setPullResult(result);
            row.setPullTime(LocalDateTime.now());
            row.setDuration(System.currentTimeMillis() - begin);
            pullLogsService.save(row);
        } catch (Exception e) {
            log.error("保存拉取日志失败", e);
        }
    }

    public ResultVo<String> err(OShop shop, String type, String msg, long begin) {
        logMsg(shop, type, "{}", "error:" + msg, begin);
        return ResultVo.error(msg);
    }

    public ResultVo<String> errLog(OShop shop, String type, String msg, String params, long begin) {
        logMsg(shop, type, params, "error:" + msg, begin);
        return ResultVo.error(msg);
    }

    public void upsertLt(Long shopId, String pullType, LocalDateTime lasttime, OShopPullLasttime exist) {
        try {
            if (exist == null) {
                OShopPullLasttime created = new OShopPullLasttime();
                created.setShopId(shopId);
                created.setPullType(pullType);
                created.setLasttime(lasttime);
                created.setCreateTime(LocalDateTime.now());
                pullLasttimeService.save(created);
            } else {
                OShopPullLasttime updated = new OShopPullLasttime();
                updated.setId(exist.getId());
                updated.setLasttime(lasttime);
                updated.setUpdateTime(LocalDateTime.now());
                pullLasttimeService.updateById(updated);
            }
        } catch (Exception e) {
            log.error("更新最后拉取时间失败", e);
        }
    }
}
