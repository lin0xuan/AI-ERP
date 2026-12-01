package com.aierp.erp.pull;

import com.aierp.common.ResultVo;
import com.aierp.common.api.ShopApiParams;
import com.aierp.erp.mq.MqConsumer;
import com.aierp.erp.service.ShopApiCommon;
import com.aierp.erp.service.ShopPullApiService;
import com.aierp.model.entity.*;
import com.aierp.open.common.ApiResultVo;
import com.aierp.open.pdd.PddGoodsApiHelper;
import com.aierp.open.pdd.PddOrderApiHelper;
import com.aierp.open.pdd.PddRefundApiHelper;
import com.aierp.open.tao.TaoGoodsApiHelper;
import com.aierp.open.tao.TaoOrderApiHelper;
import com.aierp.open.tao.TaoRefundApiHelper;
import com.aierp.open.jd.JdOrderApiHelper;
import com.aierp.open.jd.JdGoodsApiHelper;
import com.aierp.open.jd.JdAfterSaleApiHelper;
import com.aierp.open.jd.response.JdOrderListResponse;
import com.aierp.open.jd.response.JdOrderDetailResponse;
import com.aierp.open.jd.response.JdOrderItemResponse;
import com.aierp.open.jd.response.JdGoodsSkuListResponse;
import com.aierp.open.jd.model.AfterSale;
import com.aierp.open.jd.model.Refund;
import com.aierp.open.dou.DouOrderApiHelper;
import com.aierp.open.dou.DouRefundApiHelper;
import com.aierp.open.dou.DouGoodsApiHelper;
import com.aierp.open.dou.model.GoodsListResultVo;
import com.aierp.open.dou.model.Goods;
import com.aierp.open.dou.model.GoodsSku;
import com.aierp.open.wei.WeiOrderApiHelper;
import com.aierp.open.wei.WeiRefundApiHelper;
import com.aierp.open.wei.WeiGoodsApiHelper;
import com.aierp.open.wei.model.Order;
import com.aierp.open.wei.model.AfterSaleOrder;
import com.aierp.open.wei.model.Product;
import com.aierp.open.kwai.KwaiOrderApiHelper;
import com.aierp.open.kwai.KwaiGoodsApiHelper;
import com.aierp.open.kwai.KwaiRefundApiHelper;
import com.aierp.open.kwai.model.KwaiGoodsItem;
import com.aierp.open.xhs.xhsOrderApiHelper;
import com.aierp.open.xhs.xhsGoodsApiHelper;
import com.aierp.open.xhs.xhsRefundApiHelper;
import com.aierp.open.xhs.response.OrderResponse;
import com.aierp.open.xhs.response.AfterSaleInfoResponse;
import com.aierp.open.xhs.response.GoodsItemInfo;
import com.aierp.open.xhs.response.GoodsItemSku;
import com.aierp.service.*;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import com.aierp.erp.pull.PullKit;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class JdShopPull {
    private final PullKit kit;

    public ResultVo<String> pullJdOrder(OShop shop, String startTime, String endTime, long begin) {
        var p = kit.chk(shop, 200); if (p == null) return kit.err(shop, "ORDER", "校验失败", begin);
        LocalDateTime s = LocalDateTime.parse(startTime + " 00:00:01", PullKit.DT);
        LocalDateTime e = StringUtils.hasText(endTime) ? LocalDateTime.parse(endTime + " 23:59:59", PullKit.DT) : LocalDateTime.parse(startTime + " 23:59:59", PullKit.DT);
        String pp = "{st:" + s.format(PullKit.DT) + "}";
        try {
            var r = JdOrderApiHelper.pullOrder(s, e, p.getAppKey(), p.getAppSecret(), p.getAccessToken());
            if (r.getCode() != 0) return kit.errLog(shop, "ORDER", r.getMsg(), pp, begin);
            int ins = 0, upd = 0, fail = 0;
            if (r.getList() != null) for (var t : r.getList()) {
                try { var sr = kit.shopOrderService.saveOrder(shop.getId(), shop.getMerchantId(), shop.getType(), jdOrder(t));
                    if (sr.getData() != null && sr.getData() > 0) kit.shopSyncService.syncOrder(sr.getData());
                    if (sr.getCode() == 0) ins++; else upd++;
                } catch (Exception ex) { log.error("JD订单保存失败", ex); fail++; }
            }
            kit.logMsg(shop, "ORDER", pp, "{ins:" + ins + ",upd:" + upd + ",fail:" + fail + "}", begin);
            return ResultVo.success("成功，新增" + ins + "，更新" + upd + "，失败" + fail);
        } catch (Exception ex) { return kit.err(shop, "ORDER", "JD:" + ex.getMessage(), begin); }
    }
    private ShopOrder jdOrder(JdOrderListResponse t) {
        ShopOrder o = new ShopOrder(); o.setPlatformType("JD"); o.setOrderId(t.getOrderId());
        o.setPlatformOrderStatus(t.getOrderState()); o.setOrderStatus(jdStatus(t.getOrderState()));
        o.setGoodsAmount(kit.fen(t.getOrderTotalPrice())); o.setOrderAmount(kit.fen(t.getOrderPayment()));
        o.setPaymentAmount(kit.fen(t.getOrderPayment())); o.setFreight(kit.fen(t.getFreightPrice()));
        o.setSellerDiscount(kit.fen(t.getSellerDiscount()));
        o.setPaymentMethod(t.getPayType());
        o.setOrderTimeText(t.getOrderStartTime()); o.setUpdateTimeText(t.getModified());
        o.setOrderTime(kit.ts(t.getOrderStartTime())); o.setUpdateTime(kit.ts(t.getModified()));
        o.setPayTime(kit.ts(t.getPaymentConfirmTime())); o.setFinishTime(kit.ts(t.getOrderEndTime()));
        o.setRemark(t.getOrderRemark());
        if (t.getConsigneeInfo() != null) {
            o.setProvince(t.getConsigneeInfo().getProvince()); o.setCity(t.getConsigneeInfo().getCity());
            o.setCounty(t.getConsigneeInfo().getCounty()); o.setTown(t.getConsigneeInfo().getTown());
            o.setAddress(t.getConsigneeInfo().getFullAddress());
            o.setReceiverName(t.getConsigneeInfo().getFullname());
            o.setReceiverPhone(t.getConsigneeInfo().getMobile());
        }
        List<ShopOrderItem> items = new ArrayList<>();
        if (t.getItemInfoList() != null) for (var it : t.getItemInfoList()) {
            ShopOrderItem i = new ShopOrderItem(); i.setOrderId(t.getOrderId());
            i.setProductId(it.getWareId()); i.setSkuId(it.getSkuId());
            i.setTitle(it.getSkuName()); i.setQuantity(it.getItemTotal() != null ? Integer.parseInt(it.getItemTotal()) : 0);
            i.setSalePrice(kit.fen(it.getJdPrice())); i.setOuterSkuId(it.getOuterSkuId());
            i.setOrderTime(o.getOrderTime()); items.add(i);
        }
        o.setItems(items); o.setOrderType(0); o.setOrderMode(0); o.setErpShipStatus(0); o.setConfirmStatus(0);
        return o;
    }
    private Integer jdStatus(String s) {
        if (s == null) return 21;
        return switch (s) {
            case "WAIT_SELLER_STOCK_OUT", "WAIT_SELLER_DELIVERY" -> 1;
            case "WAIT_GOODS_RECEIVE_CONFIRM" -> 2; case "TRADE_FINISHED" -> 3;
            case "TRADE_CANCELED" -> 11; case "LOCKED" -> 22; default -> 21;
        };
    }
    public ResultVo<String> pullJdOrderDetail(OShop shop, String orderId, long begin) {
        var p = kit.chk(shop, 200); if (p == null) return kit.err(shop, "ORDER", "校验失败", begin);
        try {
            var r = JdOrderApiHelper.pullOrderDetail(Long.parseLong(orderId), p.getAppKey(), p.getAppSecret(), p.getAccessToken());
            if (r.getCode() != 0 || r.getData() == null) return kit.errLog(shop, "ORDER", r.getMsg(), "{orderId:" + orderId + "}", begin);
            var sr = kit.shopOrderService.saveOrder(shop.getId(), shop.getMerchantId(), shop.getType(), jdOrder(r.getData()));
            if (sr.getData() != null && sr.getData() > 0) kit.shopSyncService.syncOrder(sr.getData());
            kit.logMsg(shop, "ORDER", "{orderId:" + orderId + "}", "{}", begin);
            return ResultVo.success("订单[" + orderId + "]同步完成");
        } catch (Exception ex) { return kit.err(shop, "ORDER", "JD detail:" + ex.getMessage(), begin); }
    }
    private ShopOrder jdOrder(JdOrderDetailResponse t) {
        ShopOrder o = new ShopOrder(); o.setPlatformType("JD"); o.setOrderId(t.getOrderId());
        o.setPlatformOrderStatus(t.getOrderState()); o.setOrderStatus(jdStatus(t.getOrderState()));
        o.setGoodsAmount(kit.fen(t.getOrderTotalPrice())); o.setOrderAmount(kit.fen(t.getOrderPayment()));
        o.setPaymentAmount(kit.fen(t.getOrderPayment())); o.setFreight(kit.fen(t.getFreightPrice()));
        o.setSellerDiscount(kit.fen(t.getSellerDiscount()));
        o.setPaymentMethod(t.getPayType());
        o.setOrderTimeText(t.getOrderStartTime()); o.setUpdateTimeText(t.getModified());
        o.setOrderTime(kit.ts(t.getOrderStartTime())); o.setUpdateTime(kit.ts(t.getModified()));
        o.setPayTime(kit.ts(t.getPaymentConfirmTime()));
        o.setRemark(t.getOrderRemark());
        if (t.getConsigneeInfo() != null) {
            o.setProvince(t.getConsigneeInfo().getProvince()); o.setCity(t.getConsigneeInfo().getCity());
            o.setCounty(t.getConsigneeInfo().getCounty()); o.setTown(t.getConsigneeInfo().getTown());
            o.setAddress(t.getConsigneeInfo().getFullAddress());
            o.setReceiverName(t.getConsigneeInfo().getFullname());
            o.setReceiverPhone(t.getConsigneeInfo().getMobile());
        }
        List<ShopOrderItem> items = new ArrayList<>();
        if (t.getItemInfoList() != null) for (var it : t.getItemInfoList()) {
            ShopOrderItem i = new ShopOrderItem(); i.setOrderId(t.getOrderId());
            i.setProductId(it.getWareId()); i.setSkuId(it.getSkuId());
            i.setTitle(it.getSkuName()); i.setQuantity(it.getItemTotal() != null ? Integer.parseInt(it.getItemTotal()) : 0);
            i.setSalePrice(kit.fen(it.getJdPrice())); i.setOuterSkuId(it.getOuterSkuId());
            i.setOrderTime(o.getOrderTime()); items.add(i);
        }
        o.setItems(items); o.setOrderType(0); o.setOrderMode(0); o.setErpShipStatus(0); o.setConfirmStatus(0);
        return o;
    }
    public ResultVo<String> pullJdRefund(OShop shop, long begin) {
        var p = kit.chk(shop, 200); if (p == null) return kit.err(shop, "REFUND", "校验失败", begin);
        var lt = kit.pullLasttimeService.getLasttimeByShop(shop.getId(), "REFUND");
        LocalDateTime st = lt == null ? LocalDateTime.now().minusDays(1) : lt.getLasttime().minusMinutes(5);
        LocalDateTime et = LocalDateTime.now();
        String pp = "{st:" + st.format(PullKit.DT) + "}";
        try {
            var r = JdAfterSaleApiHelper.pullAfterSaleList(Long.parseLong(p.getSellerId()), st, et, p.getAppKey(), p.getAppSecret(), p.getAccessToken());
            if (r.getCode() != 0) return kit.errLog(shop, "REFUND", r.getMsg(), pp, begin);
            int ins = 0, fail = 0;
            if (r.getList() != null) for (var rf : r.getList()) {
                try { ShopRefund sr = jdRefund(rf);
                    var rr = kit.shopRefundService.saveRefund(shop.getId(), sr);
                    if (rr.getData() != null) { kit.shopSyncService.syncRefund(rr.getData()); ins++; } else fail++;
                } catch (Exception ex) { log.error("JD退款保存失败", ex); fail++; }
            }
            if (fail == 0) kit.upsertLt(shop.getId(), "REFUND", et, lt);
            kit.logMsg(shop, "REFUND", pp, "{ins:" + ins + ",fail:" + fail + "}", begin);
            return ResultVo.success("成功，新增" + ins + "条");
        } catch (Exception ex) { return kit.err(shop, "REFUND", "JD:" + ex.getMessage(), begin); }
    }
    public ResultVo<String> pullJdRefundDetail(OShop shop, String afterId, long begin) {
        var p = kit.chk(shop, 200); if (p == null) return kit.err(shop, "REFUND", "校验失败", begin);
        try {
            var r = JdAfterSaleApiHelper.pullAfterSaleList(Long.parseLong(p.getSellerId()), null, null, p.getAppKey(), p.getAppSecret(), p.getAccessToken());
            if (r.getCode() != 0 || r.getList() == null) return kit.errLog(shop, "REFUND", r.getMsg(), "{afterId:" + afterId + "}", begin);
            // JD售后详情没有独立接口，通过列表按serviceId/applyId过滤
            AfterSale found = null;
            for (var rf : r.getList()) {
                if (rf.getServiceId() != null && afterId.equals(rf.getServiceId().toString())) { found = rf; break; }
                if (rf.getApplyId() != null && afterId.equals(rf.getApplyId().toString())) { found = rf; break; }
            }
            if (found == null) return ResultVo.error("未找到售后单");
            var rr = kit.shopRefundService.saveRefund(shop.getId(), jdRefund(found));
            if (rr.getData() != null) kit.shopSyncService.syncRefund(rr.getData());
            kit.logMsg(shop, "REFUND", "{afterId:" + afterId + "}", "{}", begin);
            return ResultVo.success("售后[" + afterId + "]同步完成");
        } catch (Exception ex) { return kit.err(shop, "REFUND", "JD detail:" + ex.getMessage(), begin); }
    }
    private ShopRefund jdRefund(AfterSale rf) {
        ShopRefund r = new ShopRefund(); r.setPlatformType("JD");
        r.setAfterId(rf.getServiceId() != null ? rf.getServiceId().toString() : (rf.getApplyId() != null ? rf.getApplyId().toString() : null));
        r.setType(rf.getCustomerExpect()); r.setRefundStatus(rf.getApproveResult());
        r.setOrderId(rf.getOrderId() != null ? rf.getOrderId().toString() : null);
        r.setRefundAmount(kit.fen(rf.getActualPayPrice()));
        r.setGoodsName(rf.getWareName()); r.setSkuId(rf.getSkuId() != null ? rf.getSkuId().toString() : null);
        r.setCreateTime(kit.ts(rf.getApplyTime())); r.setUpdateTime(kit.ts(rf.getUpdateDate()));
        r.setReturnDeliveryName(rf.getPickwareAddress());
        return r;
    }
    public ResultVo<String> pullJdGoods(OShop shop, long begin) {
        var p = kit.chk(shop, 200); if (p == null) return kit.err(shop, "GOODS", "校验失败", begin);
        try {
            var r = JdGoodsApiHelper.pullGoodsSkuList(p.getAppKey(), p.getAppSecret(), p.getAccessToken());
            if (r.getCode() != 0) return kit.errLog(shop, "GOODS", r.getMsg(), "{}", begin);
            int success = 0;
            if (r.getList() != null) for (var g : r.getList()) {
                try { ShopGoods sg = new ShopGoods(); sg.setProductId(g.getSkuId() != null ? g.getSkuId().toString() : null);
                    sg.setTitle(g.getSkuName()); sg.setImg(g.getLogo());
                    sg.setOuterProductId(g.getOuterId()); sg.setMinPrice(g.getJdPrice());
                    kit.shopGoodsService.savePddGoods(sg, shop.getId()); success++;
                } catch (Exception ex) { log.error("JD商品保存失败", ex); }
            }
            kit.logMsg(shop, "GOODS", "{}", "{success:" + success + "}", begin);
            return ResultVo.success("拉取成功" + success + "件");
        } catch (Exception ex) { return kit.err(shop, "GOODS", "JD:" + ex.getMessage(), begin); }
    }


}