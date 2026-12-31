package com.aierp.erp.pull;

import com.aierp.common.ResultVo;
import com.aierp.enums.PlatformRefundStatusMapper;
import com.aierp.model.util.OrderItemNormalizer;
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
            StringBuilder firstErr = new StringBuilder();
            if (r.getList() != null) for (var t : r.getList()) {
                int res = kit.saveAndSyncOrder(shop, jdOrder(t), "JD", firstErr);
                if (res == 1) ins++; else if (res == 2) upd++; else fail++;
            }
            return kit.finishOrderBatch(shop, "JD", pp, begin, ins, upd, fail, firstErr);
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
            i.setTitle(it.getSkuName()); i.setQuantity(parseQty(it.getItemTotal()));
            i.setSalePrice(kit.fen(it.getJdPrice())); i.setOuterSkuId(it.getOuterSkuId());
            i.setOrderTime(o.getOrderTime()); items.add(i);
        }
        o.setItems(items); o.setOrderType(0); o.setOrderMode(0); o.setErpShipStatus(0); o.setConfirmStatus(0);
        finalizeItems(o);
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
            return kit.finishSingleOrder(shop, "JD", orderId, "{orderId:" + orderId + "}", begin, jdOrder(r.getData()), new StringBuilder());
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
            i.setTitle(it.getSkuName()); i.setQuantity(parseQty(it.getItemTotal()));
            i.setSalePrice(kit.fen(it.getJdPrice())); i.setOuterSkuId(it.getOuterSkuId());
            i.setOrderTime(o.getOrderTime()); items.add(i);
        }
        o.setItems(items); o.setOrderType(0); o.setOrderMode(0); o.setErpShipStatus(0); o.setConfirmStatus(0);
        finalizeItems(o);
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
            StringBuilder firstErr = new StringBuilder();
            if (r.getList() != null) for (var rf : r.getList()) {
                Long id = kit.saveAndSyncRefund(shop, jdRefund(rf), "JD", firstErr);
                if (id != null) ins++; else fail++;
            }
            return kit.finishRefundBatch(shop, "REFUND", "JD", pp, et, lt, begin, ins, fail, firstErr);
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
            return kit.finishSingleRefund(shop, "JD", afterId, "{afterId:" + afterId + "}", begin, jdRefund(found), new StringBuilder());
        } catch (Exception ex) { return kit.err(shop, "REFUND", "JD detail:" + ex.getMessage(), begin); }
    }
    private ShopRefund jdRefund(AfterSale rf) {
        ShopRefund r = new ShopRefund(); r.setPlatformType("JD");
        r.setAfterId(rf.getServiceId() != null ? rf.getServiceId().toString() : (rf.getApplyId() != null ? rf.getApplyId().toString() : null));
        r.setType(PlatformRefundStatusMapper.jdType(rf.getCustomerExpect()));
        int st = PlatformRefundStatusMapper.jdStatus(rf.getServiceStatus());
        r.setStatus(st);
        r.setStatusCode(PlatformRefundStatusMapper.codeOrUnknown(rf.getServiceStatus()));
        String sname = StringUtils.hasText(rf.getServiceStatusName()) ? rf.getServiceStatusName() : PlatformRefundStatusMapper.jdStatusLabel(rf.getServiceStatus());
        r.setStatusName(PlatformRefundStatusMapper.truncate(sname, 34));
        // oms refund_status 是退款状态域（1待退款 2退款中 3成功 4失败 10关闭），绝不能写 approveResult
        r.setRefundStatus(PlatformRefundStatusMapper.omsRefundStatus(st));
        r.setOrderId(rf.getOrderId() != null ? rf.getOrderId().toString() : null);
        r.setRefundAmount(kit.fen(rf.getActualPayPrice()));
        r.setOrderAmount(kit.fen(rf.getActualPayPrice()));
        int cnt = rf.getServiceCount() > 0 ? rf.getServiceCount() : 1;
        r.setCount(cnt); r.setSellCount(cnt);
        r.setGoodsName(rf.getWareName()); r.setSkuId(rf.getSkuId() != null ? rf.getSkuId().toString() : null);
        r.setCreateTime(kit.ts(rf.getApplyTime())); r.setUpdateTime(kit.ts(rf.getUpdateDate()));
        r.setReturnDeliveryName(rf.getPickwareAddress());
        r.setUserShipStatus(0); r.setDisputeRefundStatus(0); r.setOrderStatus("UNKNOWN");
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


    private static void finalizeItems(ShopOrder o) {
        if (o.getItems() == null) o.setItems(new ArrayList<>());
        OrderItemNormalizer.normalizeItems(o);
        for (ShopOrderItem it : o.getItems()) {
            if (it != null && it.getRefundStatus() == null) it.setRefundStatus(1);
        }
    }

    private static Integer parseQty(String s) {
        try {
            if (!StringUtils.hasText(s)) return 1;
            int q = Integer.parseInt(s.trim());
            return q > 0 ? q : 1;
        } catch (Exception ex) {
            return 1;
        }
    }

}