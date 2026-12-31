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
public class KwaiShopPull {
    private final PullKit kit;

    public ResultVo<String> pullKwaiOrder(OShop shop, String startTime, String endTime, long begin) {
        var p = kit.chk(shop, 600); if (p == null) return kit.err(shop, "ORDER", "校验失败", begin);
        LocalDateTime s = LocalDateTime.parse(startTime + " 00:00:01", PullKit.DT);
        LocalDateTime e = StringUtils.hasText(endTime) ? LocalDateTime.parse(endTime + " 23:59:59", PullKit.DT) : LocalDateTime.parse(startTime + " 23:59:59", PullKit.DT);
        long stMs = s.toEpochSecond(ZoneOffset.ofHours(8)) * 1000;
        long etMs = e.toEpochSecond(ZoneOffset.ofHours(8)) * 1000;
        String pp = "{st:" + s.format(PullKit.DT) + "}";
        try {
            var r = KwaiOrderApiHelper.pullOrderList(p.getAppKey(), p.getAppSecret(), p.getAppSecret(), p.getAccessToken(), stMs, etMs);
            if (r.getCode() != 0) return kit.errLog(shop, "ORDER", r.getMsg(), pp, begin);
            int ins = 0, upd = 0, fail = 0;
            StringBuilder firstErr = new StringBuilder();
            if (r.getList() != null) for (var t : r.getList()) {
                int res = kit.saveAndSyncOrder(shop, kwaiOrder(t), "KWAI", firstErr);
                if (res == 1) ins++; else if (res == 2) upd++; else fail++;
            }
            return kit.finishOrderBatch(shop, "KWAI", pp, begin, ins, upd, fail, firstErr);
        } catch (Exception ex) { return kit.err(shop, "ORDER", "KWAI:" + ex.getMessage(), begin); }
    }
    private ShopOrder kwaiOrder(JSONObject t) {
        ShopOrder o = new ShopOrder(); o.setPlatformType("KWAI");
        o.setOrderId(t.getString("orderId"));
        o.setOrderTime(t.getLong("createTime") != null ? t.getLong("createTime") / 1000 : null);
        o.setUpdateTime(t.getLong("updateTime") != null ? t.getLong("updateTime") / 1000 : null);
        Integer rawOrderStatus = t.getInteger("orderStatus");
        o.setPlatformOrderStatus(rawOrderStatus == null ? null : String.valueOf(rawOrderStatus));
        o.setOrderStatus(PlatformRefundStatusMapper.kwaiOrderStatus(rawOrderStatus));
        // 订单金额(分)
        JSONObject orderDetail = t.getJSONObject("orderDetail");
        if (orderDetail != null) {
            o.setOrderAmount(orderDetail.getIntValue("payAmount"));
            o.setPaymentAmount(orderDetail.getIntValue("payAmount"));
            o.setGoodsAmount(orderDetail.getIntValue("productAmount"));
            o.setFreight(orderDetail.getIntValue("freightAmount"));
            o.setDiscountAmount(orderDetail.getIntValue("discountAmount"));
            o.setPayTime(orderDetail.getLong("payTime") != null ? orderDetail.getLong("payTime") / 1000 : null);
        }
        // 收货地址
        JSONObject receiver = t.getJSONObject("receiverInfo");
        if (receiver != null) {
            o.setProvince(receiver.getString("provinceName")); o.setCity(receiver.getString("cityName"));
            o.setCounty(receiver.getString("townName")); o.setAddress(receiver.getString("detailAddress"));
            o.setReceiverName(receiver.getString("userName")); o.setReceiverPhone(receiver.getString("mobile"));
        }
        // 商品明细(快手返回的itemList)
        JSONArray itemList = t.getJSONArray("itemList");
        List<ShopOrderItem> items = new ArrayList<>();
        if (itemList != null) for (int i = 0; i < itemList.size(); i++) {
            JSONObject it = itemList.getJSONObject(i);
            ShopOrderItem si = new ShopOrderItem(); si.setOrderId(t.getString("orderId"));
            si.setProductId(it.getString("productId")); si.setSkuId(it.getString("skuId"));
            si.setTitle(it.getString("name")); si.setImg(it.getString("pictureUrl"));
            Integer lineCount = it.getInteger("count");
            int cntSafe = lineCount != null && lineCount > 0 ? lineCount : 1;
            Integer linePrice = it.getInteger("price");
            int totalFen = linePrice != null ? linePrice : 0;
            si.setQuantity(cntSafe); si.setSalePrice(totalFen / cntSafe); si.setItemAmount(totalFen);
            si.setOrderTime(o.getOrderTime()); items.add(si);
        }
        o.setItems(items);
        o.setOrderType(0); o.setOrderMode(0); o.setErpShipStatus(0); o.setConfirmStatus(0);
        finalizeItems(o);
        return o;
    }
    public ResultVo<String> pullKwaiOrderDetail(OShop shop, String orderId, long begin) {
        var p = kit.chk(shop, 600); if (p == null) return kit.err(shop, "ORDER", "校验失败", begin);
        try {
            var r = KwaiOrderApiHelper.pullOrderDetail(p.getAppKey(), p.getAppSecret(), p.getAppSecret(), p.getAccessToken(), orderId);
            if (r.getCode() != 0 || r.getData() == null) return kit.errLog(shop, "ORDER", r.getMsg(), "{orderId:" + orderId + "}", begin);
            return kit.finishSingleOrder(shop, "KWAI", orderId, "{orderId:" + orderId + "}", begin, kwaiOrder(r.getData()), new StringBuilder());
        } catch (Exception ex) { return kit.err(shop, "ORDER", "KWAI detail:" + ex.getMessage(), begin); }
    }
    public ResultVo<String> pullKwaiRefund(OShop shop, long begin) {
        var p = kit.chk(shop, 600); if (p == null) return kit.err(shop, "REFUND", "校验失败", begin);
        var lt = kit.pullLasttimeService.getLasttimeByShop(shop.getId(), "REFUND");
        LocalDateTime st = lt == null ? LocalDateTime.now().minusDays(7) : lt.getLasttime().minusMinutes(5);
        LocalDateTime et = LocalDateTime.now();
        long stMs = st.toEpochSecond(ZoneOffset.ofHours(8)) * 1000;
        long etMs = et.toEpochSecond(ZoneOffset.ofHours(8)) * 1000;
        String pp = "{st:" + st.format(PullKit.DT) + "}";
        try {
            var r = KwaiRefundApiHelper.pullRefundList(p.getAppKey(), p.getAppSecret(), p.getAppSecret(), p.getAccessToken(), stMs, etMs);
            if (r.getCode() != 0) return kit.errLog(shop, "REFUND", r.getMsg(), pp, begin);
            int ins = 0, fail = 0;
            StringBuilder firstErr = new StringBuilder();
            if (r.getList() != null) for (var rf : r.getList()) {
                Long id = kit.saveAndSyncRefund(shop, kwaiRefund(rf), "KWAI", firstErr);
                if (id != null) ins++; else fail++;
            }
            return kit.finishRefundBatch(shop, "REFUND", "KWAI", pp, et, lt, begin, ins, fail, firstErr);
        } catch (Exception ex) { return kit.err(shop, "REFUND", "KWAI:" + ex.getMessage(), begin); }
    }
    public ResultVo<String> pullKwaiRefundDetail(OShop shop, String afterId, long begin) {
        return pullKwaiRefund(shop, begin);
    }
    private ShopRefund kwaiRefund(JSONObject rf) {
        ShopRefund r = new ShopRefund(); r.setPlatformType("KWAI");
        r.setAfterId(rf.getString("refundId") != null ? rf.getString("refundId") : rf.getString("id"));
        r.setOrderId(rf.getString("orderId"));
        r.setType(PlatformRefundStatusMapper.kwaiType(rf.getInteger("refundType")));
        Integer rawStatus = rf.getInteger("refundStatus");
        int st = PlatformRefundStatusMapper.kwaiStatus(rawStatus);
        r.setStatus(st);
        r.setStatusCode(PlatformRefundStatusMapper.codeOrUnknown(rawStatus));
        r.setStatusName(PlatformRefundStatusMapper.truncate(PlatformRefundStatusMapper.kwaiStatusLabel(rawStatus), 34));
        r.setRefundStatus(PlatformRefundStatusMapper.omsRefundStatus(st));
        r.setRefundAmount(rf.getIntValue("refundAmount"));
        r.setReason(rf.getString("reason"));
        r.setCreateTime(rf.getLong("createTime") != null ? rf.getLong("createTime") / 1000 : null);
        r.setUpdateTime(rf.getLong("updateTime") != null ? rf.getLong("updateTime") / 1000 : null);
        int cnt = 1;
        int orderAmt = 0;
        JSONObject itemInfo = rf.getJSONObject("itemInfo");
        if (itemInfo != null) {
            r.setProductId(itemInfo.getString("productId"));
            r.setGoodsName(itemInfo.getString("productName"));
            r.setSkuId(itemInfo.getString("skuId"));
            Integer c = itemInfo.getInteger("count");
            if (c != null && c > 0) cnt = c;
            Integer price = itemInfo.getInteger("price");
            if (price != null) {
                r.setGoodsPrice(price);
                orderAmt = price * cnt;
            }
        }
        if (orderAmt <= 0) orderAmt = r.getRefundAmount() != null ? r.getRefundAmount() : 0;
        r.setCount(cnt); r.setSellCount(cnt); r.setOrderAmount(orderAmt);
        r.setUserShipStatus(0); r.setDisputeRefundStatus(0); r.setOrderStatus("UNKNOWN");
        return r;
    }
    public ResultVo<String> pullKwaiGoods(OShop shop, long begin) {
        var p = kit.chk(shop, 600); if (p == null) return kit.err(shop, "GOODS", "校验失败", begin);
        try {
            var r = KwaiGoodsApiHelper.pullGoodsAll(p.getAppKey(), p.getAppSecret(), p.getAppSecret(), p.getAccessToken());
            if (r.getCode() != 0) return kit.errLog(shop, "GOODS", r.getMsg(), "{}", begin);
            int success = 0;
            if (r.getList() != null) for (var g : r.getList()) {
                try { kit.shopGoodsService.savePddGoods(kwaiGoods(g), shop.getId()); success++; } catch (Exception ex) { log.error("KWAI商品保存失败", ex); }
            }
            kit.logMsg(shop, "GOODS", "{}", "{success:" + success + "}", begin);
            return ResultVo.success("拉取成功" + success + "件");
        } catch (Exception ex) { return kit.err(shop, "GOODS", "KWAI:" + ex.getMessage(), begin); }
    }
    private ShopGoods kwaiGoods(KwaiGoodsItem g) {
        ShopGoods sg = new ShopGoods(); if (g == null) return sg;
        sg.setProductId(g.getKwaiItemId() != null ? g.getKwaiItemId().toString() : null);
        sg.setTitle(g.getTitle()); sg.setImg(g.getMainImageUrl());
        sg.setOuterProductId(g.getRelItemId() != null ? g.getRelItemId().toString() : null);
        sg.setStatus(g.getShelfStatus()); sg.setMinPrice(g.getPrice());
        sg.setAddTime(g.getCreateTime());
        List<ShopGoodsSku> skuList = new ArrayList<>();
        if (g.getSkuList() != null) for (var s : g.getSkuList()) {
            ShopGoodsSku sk = new ShopGoodsSku();
            sk.setSkuId(s.getKwaiSkuId() != null ? s.getKwaiSkuId().toString() : null);
            sk.setOuterSkuId(s.getRelSkuId() != null ? s.getRelSkuId().toString() : null);
            sk.setPrice(s.getSkuSalePrice()); sk.setStockNum(s.getSkuStock());
            sk.setSkuName(s.getSkuNick()); sk.setImg(s.getImageUrl());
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