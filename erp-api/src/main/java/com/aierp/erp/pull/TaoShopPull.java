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
public class TaoShopPull {
    private final PullKit kit;

    public ResultVo<String> pullTaoOrder(OShop shop, String startTime, String endTime, long begin) {
        var p = kit.chk(shop, 100); if (p == null) return kit.err(shop, "ORDER", "校验失败", begin);
        LocalDateTime s = LocalDateTime.parse(startTime + " 00:00:01", PullKit.DT);
        LocalDateTime e = StringUtils.hasText(endTime) ? LocalDateTime.parse(endTime + " 23:59:59", PullKit.DT) : LocalDateTime.parse(startTime + " 23:59:59", PullKit.DT);
        String pp = "{st:" + s.format(PullKit.DT) + "}";
        try {
            var r = TaoOrderApiHelper.pullOrderList(s, e, p.getAppKey(), p.getAppSecret(), p.getAccessToken());
            if (r.getCode() != 0) return kit.errLog(shop, "ORDER", r.getMsg(), pp, begin);
            int ins = 0, upd = 0, fail = 0;
            StringBuilder firstErr = new StringBuilder();
            if (r.getList() != null) for (Object tObj : r.getList()) {
                int res = kit.saveAndSyncOrder(shop, taoOrder((JSONObject)(Object)tObj), "TAO", firstErr);
                if (res == 1) ins++; else if (res == 2) upd++; else fail++;
            }
            return kit.finishOrderBatch(shop, "TAO", pp, begin, ins, upd, fail, firstErr);
        } catch (Exception ex) { return kit.err(shop, "ORDER", "TAO:" + ex.getMessage(), begin); }
    }
    private ShopOrder taoOrder(JSONObject t) {
        ShopOrder o = new ShopOrder(); o.setPlatformType("TAO"); o.setOrderId(t.getString("tid"));
        o.setOrderTime(kit.ts(t.getString("created"))); o.setUpdateTime(kit.ts(t.getString("modified"))); o.setOrderTimeText(t.getString("created"));
        String status = t.getString("status"); o.setPlatformOrderStatus(status);
        o.setOrderStatus("WAIT_BUYER_PAY".equals(status) ? 21 : "TRADE_CLOSED".equals(status) || "TRADE_CLOSED_BY_TAOBAO".equals(status) ? 13 : "WAIT_BUYER_CONFIRM_GOODS".equals(status) || "TRADE_BUYER_SIGNED".equals(status) ? 2 : "TRADE_FINISHED".equals(status) ? 3 : 1);
        o.setGoodsAmount(kit.fen(t.getString("total_fee"))); o.setOrderAmount(kit.fen(t.getString("payment")));
        o.setPaymentAmount(kit.fen(t.getString("payment"))); o.setFreight(kit.fen(t.getString("post_fee")));
        o.setDiscountAmount(kit.fen(t.getString("discount_fee"))); o.setPayTime(kit.ts(t.getString("pay_time")));
        o.setBuyerMemo(t.getString("buyer_message") != null ? t.getString("buyer_message") : t.getString("buyer_memo"));
        o.setRemark(t.getString("seller_memo"));
        o.setProvince(t.getString("receiver_state")); o.setCity(t.getString("receiver_city"));
        o.setCounty(t.getString("receiver_district")); o.setTown(t.getString("receiver_town"));
        o.setAddress(t.getString("receiver_address")); o.setReceiverName(t.getString("receiver_name"));
        o.setReceiverPhone(t.getString("receiver_mobile")); o.setFinishTime(kit.ts(t.getString("end_time")));
        List<ShopOrderItem> items = new ArrayList<>();
        JSONArray orders = t.getJSONArray("orders");
        if (orders != null) for (int i = 0; i < orders.size(); i++) {
            JSONObject od = orders.getJSONObject(i); ShopOrderItem it = new ShopOrderItem();
            it.setOrderId(t.getString("tid")); it.setSubOrderId(od.getString("oid"));
            it.setProductId(od.getString("num_iid")); it.setSkuId(od.getString("sku_id"));
            it.setTitle(od.getString("title")); it.setImg(od.getString("pic_path")); it.setQuantity(od.getIntValue("num"));
            it.setSalePrice(kit.fen(od.getString("price")));
            it.setOuterProductId(od.getString("outer_iid")); it.setOuterSkuId(od.getString("outer_sku_id"));
            it.setSkuName(od.getString("sku_properties_name")); it.setDiscountAmount(kit.fen(od.getString("discount_fee")));
            it.setOrderTime(o.getOrderTime()); items.add(it);
        }
        o.setItems(items); o.setOrderType(0); o.setOrderMode(0); o.setErpShipStatus(0); o.setConfirmStatus(0);
        finalizeItems(o);
        return o;
    }
    public ResultVo<String> pullTaoOrderDetail(OShop shop, String orderId, long begin) {
        var p = kit.chk(shop, 100); if (p == null) return kit.err(shop, "ORDER", "校验失败", begin);
        try {
            var r = TaoOrderApiHelper.pullOrderDetail(orderId, p.getAppKey(), p.getAppSecret(), p.getAccessToken());
            if (r.getCode() != 0 || r.getList() == null || r.getList().isEmpty()) return kit.errLog(shop, "ORDER", r.getMsg(), "{orderId:" + orderId + "}", begin);
            return kit.finishSingleOrder(shop, "TAO", orderId, "{orderId:" + orderId + "}", begin, taoOrder((JSONObject)(Object)r.getList().get(0)), new StringBuilder());
        } catch (Exception ex) { return kit.err(shop, "ORDER", "TAO detail:" + ex.getMessage(), begin); }
    }
    public ResultVo<String> pullTaoRefund(OShop shop, long begin) {
        var p = kit.chk(shop, 100); if (p == null) return kit.err(shop, "REFUND", "校验失败", begin);
        var lt = kit.pullLasttimeService.getLasttimeByShop(shop.getId(), "REFUND");
        LocalDateTime st = lt == null ? LocalDateTime.now().minusDays(1) : lt.getLasttime().minusMinutes(5);
        LocalDateTime et = LocalDateTime.now();
        String pp = "{st:" + st.format(PullKit.DT) + "}";
        try {
            var r = TaoRefundApiHelper.pullRefund(st, et, p.getAppKey(), p.getAppSecret(), p.getAccessToken());
            if (r.getCode() != 0) return kit.errLog(shop, "REFUND", r.getMsg(), pp, begin);
            int ins = 0, fail = 0;
            StringBuilder firstErr = new StringBuilder();
            if (r.getList() != null) for (Object rfObj : r.getList()) {
                Long id = kit.saveAndSyncRefund(shop, taoRefund((JSONObject)(Object)rfObj), "TAO", firstErr);
                if (id != null) ins++; else fail++;
            }
            return kit.finishRefundBatch(shop, "REFUND", "TAO", pp, et, lt, begin, ins, fail, firstErr);
        } catch (Exception ex) { return kit.err(shop, "REFUND", "TAO:" + ex.getMessage(), begin); }
    }
    private ShopRefund taoRefund(JSONObject rf) {
        ShopRefund r = new ShopRefund(); r.setPlatformType("TAO");
        r.setAfterId(rf.getString("refund_id"));
        r.setType(PlatformRefundStatusMapper.taoType(rf));
        String rawStatus = rf.getString("status");
        int st = PlatformRefundStatusMapper.taoStatus(rawStatus);
        r.setStatus(st);
        r.setStatusCode(PlatformRefundStatusMapper.codeOrUnknown(rawStatus));
        r.setStatusName(PlatformRefundStatusMapper.truncate(PlatformRefundStatusMapper.taoStatusLabel(rawStatus), 34));
        r.setRefundStatus(PlatformRefundStatusMapper.omsRefundStatus(st));
        r.setOrderId(rf.getString("tid"));
        r.setSubOrderId(rf.getString("oid"));
        r.setProductId(rf.getString("num_iid")); r.setGoodsName(rf.getString("title"));
        r.setGoodsImage(rf.getString("pic_path"));
        String sku = rf.getString("sku"); r.setSkuId(StringUtils.hasText(sku) ? sku : rf.getString("sku_id"));
        Integer num = rf.getInteger("num");
        int cnt = num != null && num > 0 ? num : 1;
        r.setCount(cnt); r.setSellCount(cnt);
        r.setRefundAmount(kit.fen(rf.getString("refund_fee")));
        String pay = rf.getString("payment");
        int orderAmt = StringUtils.hasText(pay) ? kit.fen(pay) : kit.fen(rf.getString("total_fee"));
        r.setOrderAmount(orderAmt > 0 ? orderAmt : r.getRefundAmount());
        r.setReason(rf.getString("reason")); r.setOuterId(rf.getString("outer_id"));
        r.setCreateTime(kit.ts(rf.getString("created"))); r.setUpdateTime(kit.ts(rf.getString("modified")));
        r.setUserShipStatus(0); r.setDisputeRefundStatus(0); r.setOrderStatus("UNKNOWN");
        return r;
    }
    public ResultVo<String> pullTaoRefundDetail(OShop shop, String refundId, long begin) {
        var p = kit.chk(shop, 100); if (p == null) return kit.err(shop, "REFUND", "校验失败", begin);
        try {
            var r = TaoRefundApiHelper.pullRefundDetail(Long.parseLong(refundId), p.getAppKey(), p.getAppSecret(), p.getAccessToken());
            if (r.getCode() != 0 || r.getData() == null) return kit.errLog(shop, "REFUND", r.getMsg(), "{refundId:" + refundId + "}", begin);
            return kit.finishSingleRefund(shop, "TAO", refundId, "{refundId:" + refundId + "}", begin, taoRefund((JSONObject)(Object)r.getData()), new StringBuilder());
        } catch (Exception ex) { return kit.err(shop, "REFUND", "TAO detail:" + ex.getMessage(), begin); }
    }
    public ResultVo<String> pullTaoGoods(OShop shop, long begin) {
        var p = kit.chk(shop, 100); if (p == null) return kit.err(shop, "GOODS", "校验失败", begin);
        try {
            var r = TaoGoodsApiHelper.pullGoodsList(p.getAppKey(), p.getAppSecret(), p.getAccessToken());
            if (r.getCode() != 0) return kit.errLog(shop, "GOODS", r.getMsg(), "{}", begin);
            int success = 0;
            if (r.getList() != null) for (Object gObj : r.getList()) {
                try { kit.shopGoodsService.savePddGoods(taoGoods((JSONObject)(Object)gObj), shop.getId()); success++; } catch (Exception ex) { log.error("TAO商品保存失败", ex); }
            }
            kit.logMsg(shop, "GOODS", "{}", "{success:" + success + "}", begin);
            return ResultVo.success("拉取成功" + success + "件");
        } catch (Exception ex) { return kit.err(shop, "GOODS", "TAO:" + ex.getMessage(), begin); }
    }
    private ShopGoods taoGoods(JSONObject g) {
        ShopGoods sg = new ShopGoods(); sg.setProductId(g.getString("num_iid")); sg.setTitle(g.getString("title"));
        sg.setImg(g.getString("pic_url")); sg.setOuterProductId(g.getString("outer_id"));
        String lt = g.getString("list_time"); if (StringUtils.hasText(lt)) sg.setAddTime(kit.ts(lt));
        JSONArray skus = g.getJSONArray("skus");
        List<ShopGoodsSku> skuList = new ArrayList<>();
        if (skus != null) for (int i = 0; i < skus.size(); i++) {
            JSONObject s = skus.getJSONObject(i); ShopGoodsSku sk = new ShopGoodsSku();
            sk.setSkuId(s.getString("sku_id")); sk.setOuterSkuId(s.getString("outer_id"));
            sk.setPrice(kit.fen(s.getString("price"))); sk.setStockNum(s.getIntValue("quantity"));
            skuList.add(sk);
        }
        sg.setSkuList(skuList); return sg;
    }

    private static void finalizeItems(ShopOrder o) {
        if (o.getItems() == null) o.setItems(new ArrayList<>());
        OrderItemNormalizer.normalizeItems(o);
        for (ShopOrderItem it : o.getItems()) {
            if (it != null && it.getRefundStatus() == null) it.setRefundStatus(1);
        }
    }

}