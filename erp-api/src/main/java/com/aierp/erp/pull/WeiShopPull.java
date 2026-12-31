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
public class WeiShopPull {
    private final PullKit kit;

    public ResultVo<String> pullWeiOrder(OShop shop, String startTime, String endTime, long begin) {
        var p = kit.chk(shop, 500); if (p == null) return kit.err(shop, "ORDER", "校验失败", begin);
        LocalDateTime s = LocalDateTime.parse(startTime + " 00:00:01", PullKit.DT);
        LocalDateTime e = StringUtils.hasText(endTime) ? LocalDateTime.parse(endTime + " 23:59:59", PullKit.DT) : LocalDateTime.parse(startTime + " 23:59:59", PullKit.DT);
        String pp = "{st:" + s.format(PullKit.DT) + "}";
        try {
            var r = WeiOrderApiHelper.pullOrderList(s, e, p.getAccessToken(), 10, 0);
            if (r.getCode() != 0) return kit.errLog(shop, "ORDER", r.getMsg(), pp, begin);
            int ins = 0, upd = 0, fail = 0;
            StringBuilder firstErr = new StringBuilder();
            if (r.getList() != null) for (var t : r.getList()) {
                int res = kit.saveAndSyncOrder(shop, weiOrder(t), "WEI", firstErr);
                if (res == 1) ins++; else if (res == 2) upd++; else fail++;
            }
            return kit.finishOrderBatch(shop, "WEI", pp, begin, ins, upd, fail, firstErr);
        } catch (Exception ex) { return kit.err(shop, "ORDER", "WEI:" + ex.getMessage(), begin); }
    }
    private ShopOrder weiOrder(Order t) {
        ShopOrder o = new ShopOrder(); o.setPlatformType("WEI");
        o.setOrderId(t.getOrder_id()); o.setOrderTime(t.getCreate_time()); o.setUpdateTime(t.getUpdate_time());
        o.setOrderStatus(weiStatus(t.getStatus())); o.setPlatformOrderStatus(t.getStatus() != null ? String.valueOf(t.getStatus()) : null);
        var d = t.getOrder_detail();
        if (d != null) {
            if (d.getPrice_info() != null) {
                JSONObject price = d.getPrice_info();
                o.setGoodsAmount(price.getIntValue("total_product_price"));
                o.setOrderAmount(price.getIntValue("order_original_price"));
                o.setFreight(price.getIntValue("freight"));
                o.setDiscountAmount(price.getIntValue("discounted_price"));
                o.setPaymentAmount(price.getIntValue("order_payment"));
            }
            if (d.getPay_info() != null) {
                JSONObject pay = d.getPay_info();
                o.setPayTime(kit.ts(pay.getString("pay_time")));
                o.setPaymentMethod(pay.getString("pay_method"));
            }
            if (d.getDelivery_info() != null) {
                var addr = d.getDelivery_info().getAddress_info();
                if (addr != null) { o.setProvince(addr.getProvince_name()); o.setCity(addr.getCity_name()); o.setCounty(addr.getCounty_name()); }
                o.setReceiverName(d.getDelivery_info().getAddress_info() != null ? d.getDelivery_info().getAddress_info().getUser_name() : null);
                o.setReceiverPhone(d.getDelivery_info().getAddress_info() != null ? d.getDelivery_info().getAddress_info().getTel_number() : null);
                o.setAddress(d.getDelivery_info().getAddress_info() != null ? d.getDelivery_info().getAddress_info().getDetail_info() : null);
            }
            List<ShopOrderItem> items = new ArrayList<>();
            if (d.getProduct_infos() != null) for (var p : d.getProduct_infos()) {
                ShopOrderItem i = new ShopOrderItem(); i.setOrderId(t.getOrder_id());
                i.setProductId(p.getProduct_id()); i.setSkuId(p.getSku_id());
                i.setTitle(p.getTitle()); i.setImg(p.getThumb_img()); i.setQuantity(p.getSku_cnt());
                i.setSalePrice(p.getSale_price() != null ? p.getSale_price() : 0);
                i.setMarketPrice(p.getMarket_price() != null ? p.getMarket_price() : 0);
                i.setRealPrice(p.getReal_price() != null ? p.getReal_price() : 0);
                i.setOuterProductId(p.getOut_product_id()); i.setOuterSkuId(p.getOut_sku_id());
                i.setOrderTime(o.getOrderTime()); items.add(i);
            }
            o.setItems(items);
        }
        o.setOrderType(0); o.setOrderMode(0); o.setErpShipStatus(0); o.setConfirmStatus(0);
        finalizeItems(o);
        return o;
    }
    private Integer weiStatus(Integer s) {
        if (s == null) return 21;
        return switch (s) { case 10 -> 21; case 20, 21 -> 1; case 22 -> 101; case 30 -> 2; case 100 -> 3; case 200 -> 11; case 250 -> 13; default -> PlatformRefundStatusMapper.weiOrderStatus(s); };
    }
    public ResultVo<String> pullWeiOrderDetail(OShop shop, String orderId, long begin) {
        var p = kit.chk(shop, 500); if (p == null) return kit.err(shop, "ORDER", "校验失败", begin);
        try {
            var r = WeiOrderApiHelper.pullOrderDetail(Long.parseLong(orderId), p.getAccessToken());
            if (r.getCode() != 0 || r.getData() == null) return kit.errLog(shop, "ORDER", r.getMsg(), "{orderId:" + orderId + "}", begin);
            return kit.finishSingleOrder(shop, "WEI", orderId, "{orderId:" + orderId + "}", begin, weiOrder(r.getData()), new StringBuilder());
        } catch (Exception ex) { return kit.err(shop, "ORDER", "WEI detail:" + ex.getMessage(), begin); }
    }
    public ResultVo<String> pullWeiRefund(OShop shop, long begin) {
        var p = kit.chk(shop, 500); if (p == null) return kit.err(shop, "REFUND", "校验失败", begin);
        var lt = kit.pullLasttimeService.getLasttimeByShop(shop.getId(), "REFUND");
        LocalDateTime st = lt == null ? LocalDateTime.now().minusDays(1) : lt.getLasttime().minusMinutes(5);
        LocalDateTime et = LocalDateTime.now();
        if (st.plusHours(24).isBefore(et)) et = st.plusHours(24); // WEI限制24h
        String pp = "{st:" + st.format(PullKit.DT) + ",et:" + et.format(PullKit.DT) + "}";
        try {
            var r = WeiRefundApiHelper.pullRefundList(st, et, p.getAccessToken());
            if (r.getCode() != 0) return kit.errLog(shop, "REFUND", r.getMsg(), pp, begin);
            int ins = 0, fail = 0;
            StringBuilder firstErr = new StringBuilder();
            if (r.getList() != null) for (var rf : r.getList()) {
                Long id = kit.saveAndSyncRefund(shop, weiRefund(rf), "WEI", firstErr);
                if (id != null) ins++; else fail++;
            }
            return kit.finishRefundBatch(shop, "REFUND", "WEI", pp, et, lt, begin, ins, fail, firstErr);
        } catch (Exception ex) { return kit.err(shop, "REFUND", "WEI:" + ex.getMessage(), begin); }
    }
    public ResultVo<String> pullWeiRefundDetail(OShop shop, String afterId, long begin) {
        var p = kit.chk(shop, 500); if (p == null) return kit.err(shop, "REFUND", "校验失败", begin);
        try {
            var r = WeiRefundApiHelper.pullRefundDetail(Long.parseLong(afterId), p.getAccessToken());
            if (r.getCode() != 0 || r.getData() == null) return kit.errLog(shop, "REFUND", r.getMsg(), "{afterId:" + afterId + "}", begin);
            return kit.finishSingleRefund(shop, "WEI", afterId, "{afterId:" + afterId + "}", begin, weiRefund(r.getData()), new StringBuilder());
        } catch (Exception ex) { return kit.err(shop, "REFUND", "WEI detail:" + ex.getMessage(), begin); }
    }
    private ShopRefund weiRefund(AfterSaleOrder rf) {
        ShopRefund r = new ShopRefund(); r.setPlatformType("WEI");
        r.setAfterId(rf.getAfter_sale_order_id());
        r.setOrderId(rf.getOrder_id());
        r.setType(PlatformRefundStatusMapper.weiType(rf.getType()));
        int st = PlatformRefundStatusMapper.weiStatus(rf.getStatus());
        r.setStatus(st);
        r.setStatusCode(PlatformRefundStatusMapper.codeOrUnknown(rf.getStatus()));
        r.setStatusName(PlatformRefundStatusMapper.truncate(PlatformRefundStatusMapper.weiStatusLabel(rf.getStatus()), 34));
        r.setRefundStatus(PlatformRefundStatusMapper.omsRefundStatus(st));
        int cnt = 0;
        if (rf.getProduct_info() != null) {
            r.setProductId(rf.getProduct_info().getProduct_id());
            r.setSkuId(rf.getProduct_info().getSku_id());
            Integer pc = rf.getProduct_info().getCount();
            if (pc != null && pc > 0) cnt = pc;
        }
        String innerReason = null;
        int refundAmt = 0;
        if (rf.getRefund_info() != null) {
            refundAmt = rf.getRefund_info().getIntValue("amount");
            innerReason = rf.getRefund_info().getString("reason_text");
        }
        r.setRefundAmount(refundAmt);
        r.setOrderAmount(refundAmt);
        if (cnt <= 0) cnt = 1;
        r.setCount(cnt); r.setSellCount(cnt);
        if (rf.getReturn_info() != null) {
            r.setReturnWaybillId(rf.getReturn_info().getWaybill_id());
            r.setReturnDeliveryId(rf.getReturn_info().getDelivery_id());
            r.setReturnDeliveryName(rf.getReturn_info().getDelivery_name());
        }
        r.setReason(StringUtils.hasText(rf.getReason_text()) ? rf.getReason_text() : innerReason);
        r.setCreateTime(rf.getCreate_time() != null ? rf.getCreate_time().longValue() : null);
        r.setUpdateTime(rf.getUpdate_time() != null ? rf.getUpdate_time().longValue() : null);
        r.setUserShipStatus(0); r.setDisputeRefundStatus(0); r.setOrderStatus("UNKNOWN");
        return r;
    }
    public ResultVo<String> pullWeiGoods(OShop shop, long begin) {
        var p = kit.chk(shop, 500); if (p == null) return kit.err(shop, "GOODS", "校验失败", begin);
        try {
            var r = WeiGoodsApiHelper.pullGoodsList(p.getAccessToken());
            if (r.getCode() != 0) return kit.errLog(shop, "GOODS", r.getMsg(), "{}", begin);
            int success = 0;
            if (r.getList() != null) for (var g : r.getList()) {
                try { kit.shopGoodsService.savePddGoods(weiGoods(g), shop.getId()); success++; } catch (Exception ex) { log.error("WEI商品保存失败", ex); }
            }
            kit.logMsg(shop, "GOODS", "{}", "{success:" + success + "}", begin);
            return ResultVo.success("拉取成功" + success + "件");
        } catch (Exception ex) { return kit.err(shop, "GOODS", "WEI:" + ex.getMessage(), begin); }
    }
    private ShopGoods weiGoods(Product g) {
        ShopGoods sg = new ShopGoods(); if (g == null) return sg;
        sg.setProductId(g.getProduct_id()); sg.setOuterProductId(g.getOut_product_id());
        sg.setTitle(g.getTitle()); sg.setSubTitle(g.getSub_title());
        sg.setMinPrice(g.getMin_price()); sg.setStatus(g.getStatus());
        sg.setSpuCode(g.getSpu_code());
        if (g.getHead_imgs() != null && !g.getHead_imgs().isEmpty()) {
            sg.setImg(g.getHead_imgs().getString(0));
            sg.setImgs(g.getHead_imgs().toJSONString());
        }
        List<ShopGoodsSku> skuList = new ArrayList<>();
        if (g.getSkus() != null) for (var s : g.getSkus()) {
            ShopGoodsSku sk = new ShopGoodsSku(); sk.setSkuId(s.getSku_id());
            sk.setOuterSkuId(s.getOut_sku_id()); sk.setImg(s.getThumb_img());
            sk.setPrice(s.getSale_price()); sk.setStockNum(s.getStock_num());
            sk.setStatus(s.getStatus()); sk.setSkuCode(s.getSku_code());
            if (s.getSku_attrs() != null && !s.getSku_attrs().isEmpty()) {
                sk.setSkuName(s.getSku_attrs().toJSONString());
            }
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