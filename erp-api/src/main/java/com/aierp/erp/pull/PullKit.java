package com.aierp.erp.pull;

import com.aierp.common.ResultVo;
import com.aierp.common.api.ShopApiParams;
import com.aierp.erp.service.ShopApiCommon;
import com.aierp.model.entity.OShop;
import com.aierp.model.entity.OShopPullLasttime;
import com.aierp.model.entity.OShopPullLogs;
import com.aierp.model.entity.ShopOrder;
import com.aierp.model.entity.ShopRefund;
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
        if (shop == null || shop.getId() == null) return null;
        try {
            ResultVo<ShopApiParams> cv = shopApiCommon.checkBefore(shop.getId(), expectedType);
            if (cv == null || cv.getCode() != 0) return null;
            return cv.getData();
        } catch (Exception ex) {
            log.warn("店铺参数校验异常 shopId={}: {}", shop.getId(), ex.getMessage());
            return null;
        }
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

    private static void appendFirstError(StringBuilder firstError, String msg) {
        if (firstError != null && firstError.length() == 0 && msg != null) {
            firstError.append(msg.length() > 180 ? msg.substring(0, 180) : msg);
        }
    }

    /**
     * 保存平台售后并立即汇聚至 o_refund。保存或汇聚任一失败都返回 null（绝不假成功、绝不静默丢弃），
     * 保存失败时不会调用 syncRefund。
     */
    public Long saveAndSyncRefund(OShop shop, ShopRefund refund, String label, StringBuilder firstError) {
        try {
            ResultVo<Long> rr = shopRefundService.saveRefund(shop.getId(), refund);
            if (rr == null || rr.getCode() != 0 || rr.getData() == null || rr.getData() <= 0) {
                String m = "保存oms_shop_refund失败:" + (rr == null ? "无响应" : rr.getMsg());
                appendFirstError(firstError, m);
                log.warn("{} 售后保存失败 shopId={} afterId={}: {}", label, shop.getId(),
                        refund == null ? null : refund.getAfterId(), m);
                return null;
            }
            ResultVo<Long> sr = shopSyncService.syncRefund(rr.getData());
            if (sr == null || sr.getCode() != 0) {
                String m = "汇聚o_refund失败(id=" + rr.getData() + "):" + (sr == null ? "无响应" : sr.getMsg());
                appendFirstError(firstError, m);
                log.warn("{} 售后汇聚ERP失败 shopId={} afterId={}: {}", label, shop.getId(), rr.getData(), m);
                return null;
            }
            return rr.getData();
        } catch (Exception ex) {
            appendFirstError(firstError, ex.getMessage());
            log.error("{} 售后保存/汇聚异常 shopId={}", label, shop.getId(), ex);
            return null;
        }
    }

    /**
     * 售后批量拉取收尾：fail>0（部分或全部失败）时不推进水位并返回非 0 错误码；全部成功才推进水位并返回 code=0。
     */
    public ResultVo<String> finishRefundBatch(OShop shop, String pullType, String label, String paramsJson,
                                              LocalDateTime et, OShopPullLasttime lt, long begin,
                                              int ins, int fail, StringBuilder firstError) {
        if (fail > 0) {
            String detail = label + "售后拉取存在失败：成功" + ins + "条，失败" + fail + "条"
                    + (firstError != null && firstError.length() > 0 ? "；示例原因：" + firstError : "")
                    + "（已保留原拉取水位以便重试）";
            logMsg(shop, pullType, paramsJson != null ? paramsJson : "{}", "error:" + detail, begin);
            return ResultVo.error(detail);
        }
        if (et != null) {
            upsertLt(shop.getId(), pullType, et, lt);
        }
        String okMsg = "成功，新增" + ins + "条";
        logMsg(shop, pullType, paramsJson != null ? paramsJson : "{}", "{ins:" + ins + ",fail:0}", begin);
        return ResultVo.success(okMsg);
    }

    /**
     * 保存平台订单并立即汇聚至 o_order。严格区分新增(0)、已存在更新(1800)与真实失败(其他码)。
     * 返回 1=新增成功，2=更新成功，0=失败（含汇聚失败）。
     */
    public int saveAndSyncOrder(OShop shop, ShopOrder order, String label, StringBuilder firstError) {
        try {
            ResultVo<Long> sr = shopOrderService.saveOrder(shop.getId(), shop.getMerchantId(), shop.getType(), order);
            if (sr == null || sr.getData() == null || sr.getData() <= 0
                    || (sr.getCode() != 0 && sr.getCode() != 1800)) {
                appendFirstError(firstError, "订单保存失败:" + (sr == null ? "无响应" : sr.getMsg()));
                log.warn("{} 订单保存失败 shopId={} orderId={} code={} msg={}", label, shop.getId(),
                        order == null ? null : order.getOrderId(), sr == null ? null : sr.getCode(),
                        sr == null ? null : sr.getMsg());
                return 0;
            }
            ResultVo<Long> sync = shopSyncService.syncOrder(sr.getData());
            if (sync == null || sync.getCode() != 0) {
                appendFirstError(firstError, "订单汇聚ERP失败(id=" + sr.getData() + "):" + (sync == null ? "无响应" : sync.getMsg()));
                log.warn("{} 订单汇聚失败 shopId={} shopOrderId={} msg={}", label, shop.getId(), sr.getData(),
                        sync == null ? "无响应" : sync.getMsg());
                return 0;
            }
            return sr.getCode() == 0 ? 1 : 2;
        } catch (Exception ex) {
            appendFirstError(firstError, ex.getMessage());
            log.error("{} 订单保存/汇聚异常 shopId={}", label, shop.getId(), ex);
            return 0;
        }
    }

    /** 订单批量拉取收尾：存在保存或汇聚失败时返回非 0 错误码（不把失败混为更新）。 */
    public ResultVo<String> finishOrderBatch(OShop shop, String label, String paramsJson, long begin,
                                             int ins, int upd, int fail, StringBuilder firstError) {
        if (fail > 0) {
            String detail = label + "订单拉取存在失败：新增" + ins + "条，更新" + upd + "条，失败" + fail + "条"
                    + (firstError != null && firstError.length() > 0 ? "；示例原因：" + firstError : "");
            logMsg(shop, "ORDER", paramsJson != null ? paramsJson : "{}", "error:" + detail, begin);
            return ResultVo.error(detail);
        }
        String okMsg = "成功，新增" + ins + "，更新" + upd + "，失败0";
        logMsg(shop, "ORDER", paramsJson != null ? paramsJson : "{}", "{ins:" + ins + ",upd:" + upd + ",fail:0}", begin);
        return ResultVo.success(okMsg);
    }

    /** 单笔详情保存+汇聚并严格校验结果。 */
    public ResultVo<String> finishSingleOrder(OShop shop, String label, String bizId, String paramsJson, long begin,
                                              ShopOrder order, StringBuilder firstError) {
        int r = saveAndSyncOrder(shop, order, label, firstError);
        if (r == 0) {
            String detail = label + "订单[" + bizId + "]同步失败：" + (firstError != null ? firstError : "未知原因");
            return errLog(shop, "ORDER", detail, paramsJson, begin);
        }
        logMsg(shop, "ORDER", paramsJson, r == 1 ? "新增成功" : "更新成功", begin);
        return ResultVo.success("订单[" + bizId + "]同步完成");
    }

    /** 单笔售后详情保存+汇聚并严格校验结果。 */
    public ResultVo<String> finishSingleRefund(OShop shop, String label, String bizId, String paramsJson, long begin,
                                               ShopRefund refund, StringBuilder firstError) {
        Long id = saveAndSyncRefund(shop, refund, label, firstError);
        if (id == null) {
            String detail = label + "售后[" + bizId + "]同步失败：" + (firstError != null ? firstError : "未知原因");
            return errLog(shop, "REFUND", detail, paramsJson, begin);
        }
        logMsg(shop, "REFUND", paramsJson, "同步成功 refundId=" + id, begin);
        return ResultVo.success("售后[" + bizId + "]同步完成");
    }
}
