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
public class XhsShopPull {
    private final PullKit kit;

    public ResultVo<String> pullXhsOrder(OShop shop, String startTime, String endTime, long begin) {
        var p = kit.chk(shop, 700); if (p == null) return kit.err(shop, "ORDER", "校验失败", begin);
        LocalDateTime s = LocalDateTime.parse(startTime + " 00:00:01", PullKit.DT);
        LocalDateTime e = StringUtils.hasText(endTime) ? LocalDateTime.parse(endTime + " 23:59:59", PullKit.DT) : LocalDateTime.parse(startTime + " 23:59:59", PullKit.DT);
        String pp = "{st:" + s.format(PullKit.DT) + "}";
        try {
            var r = xhsOrderApiHelper.pullOrderListVo(p.getAppKey(), p.getAppSecret(), p.getAccessToken(), s, e);
            if (r.getCode() != 0) return kit.errLog(shop, "ORDER", r.getMsg(), pp, begin);
            int ins = 0, upd = 0, fail = 0;
            StringBuilder firstErr = new StringBuilder();
            if (r.getList() != null) for (var t : r.getList()) {
                int res = kit.saveAndSyncOrder(shop, xhsOrder(t), "XHS", firstErr);
                if (res == 1) ins++; else if (res == 2) upd++; else fail++;
            }
            return kit.finishOrderBatch(shop, "XHS", pp, begin, ins, upd, fail, firstErr);
        } catch (Exception ex) { return kit.err(shop, "ORDER", "XHS:" + ex.getMessage(), begin); }
    }
    private ShopOrder xhsOrder(OrderResponse t) {
        ShopOrder o = new ShopOrder(); o.setPlatformType("XHS");
        o.setOrderId(t.getOrderId());
        o.setOrderTime(t.getCreatedTime() != null ? t.getCreatedTime() / 1000 : null);
        o.setUpdateTime(t.getUpdateTime() != null ? t.getUpdateTime() / 1000 : null);
        o.setOrderTimeText(t.getCreatedTime() != null ? String.valueOf(t.getCreatedTime()) : null);
        o.setOrderStatus(PlatformRefundStatusMapper.xhsOrderStatus(t.getOrderStatus()));
        o.setPlatformOrderStatus(t.getOrderStatus() != null ? String.valueOf(t.getOrderStatus()) : null);
        o.setRefundStatus(t.getOrderAfterSalesStatus());
        // 金额（分）
        o.setGoodsAmount(t.getTotalPayAmount() != null ? t.getTotalPayAmount() : 0);
        o.setOrderAmount(t.getTotalPayAmount() != null ? t.getTotalPayAmount() : 0);
        o.setPaymentAmount(t.getTotalPayAmount() != null ? t.getTotalPayAmount() : 0);
        o.setFreight(t.getTotalShippingFree() != null ? t.getTotalShippingFree() : 0);
        o.setDiscountAmount(t.getTotalMerchantDiscount() != null ? t.getTotalMerchantDiscount() : 0);
        o.setPlatformDiscount(t.getTotalRedDiscount() != null ? t.getTotalRedDiscount() : 0);
        o.setPayTime(t.getPaidTime() != null ? t.getPaidTime() / 1000 : null);
        o.setPaymentMethod(t.getPaymentType() != null ? String.valueOf(t.getPaymentType()) : null);
        o.setBuyerMemo(t.getCustomerRemark());
        o.setRemark(t.getSellerRemark());
        o.setFinishTime(t.getFinishTime() != null ? t.getFinishTime() / 1000 : null);
        // 地址
        o.setProvince(t.getReceiverProvinceName()); o.setCity(t.getReceiverCityName());
        o.setCounty(t.getReceiverDistrictName());
        o.setAddress(t.getAddress()); o.setReceiverName(t.getReceiver()); o.setReceiverPhone(t.getPhone());
        // 子订单
        List<ShopOrderItem> items = new ArrayList<>();
        if (t.getItemList() != null) for (var it : t.getItemList()) {
            ShopOrderItem i = new ShopOrderItem(); i.setOrderId(t.getOrderId());
            i.setProductId(it.getItemId()); i.setSkuId(it.getSkuId());
            i.setTitle(it.getItemName() != null ? it.getItemName() : it.getSkuName());
            i.setSkuName(it.getSkuSpec()); i.setImg(it.getSkuImage());
            i.setQuantity(it.getSkuQuantity() != null ? it.getSkuQuantity() : 0);
            i.setSalePrice(it.getTotalPaidAmount() != null && it.getSkuQuantity() != null && it.getSkuQuantity() > 0
                ? it.getTotalPaidAmount() / it.getSkuQuantity() : 0);
            i.setOuterSkuId(it.getErpcode());
            i.setOrderTime(o.getOrderTime()); items.add(i);
        }
        o.setItems(items);
        o.setOrderType(0); o.setOrderMode(0); o.setErpShipStatus(0); o.setConfirmStatus(0);
        finalizeItems(o);
        return o;
    }
    public ResultVo<String> pullXhsOrderDetail(OShop shop, String orderId, long begin) {
        var p = kit.chk(shop, 700); if (p == null) return kit.err(shop, "ORDER", "校验失败", begin);
        try {
            var r = xhsOrderApiHelper.getOrderDetailVo(p.getAppKey(), p.getAppSecret(), p.getAccessToken(), orderId);
            if (r.getCode() != 0 || r.getData() == null) return kit.errLog(shop, "ORDER", r.getMsg(), "{orderId:" + orderId + "}", begin);
            return kit.finishSingleOrder(shop, "XHS", orderId, "{orderId:" + orderId + "}", begin, xhsOrder(r.getData()), new StringBuilder());
        } catch (Exception ex) { return kit.err(shop, "ORDER", "XHS detail:" + ex.getMessage(), begin); }
    }
    public ResultVo<String> pullXhsRefund(OShop shop, long begin) {
        var p = kit.chk(shop, 700); if (p == null) return kit.err(shop, "REFUND", "校验失败", begin);
        var lt = kit.pullLasttimeService.getLasttimeByShop(shop.getId(), "REFUND");
        LocalDateTime st = lt == null ? LocalDateTime.now().minusDays(1) : lt.getLasttime().minusMinutes(5);
        LocalDateTime et = LocalDateTime.now();
        String pp = "{st:" + st.format(PullKit.DT) + "}";
        try {
            var r = xhsRefundApiHelper.pullRefundListVo(p.getAppKey(), p.getAppSecret(), p.getAccessToken(), st, et);
            if (r.getCode() != 0) return kit.errLog(shop, "REFUND", r.getMsg(), pp, begin);
            int ins = 0, fail = 0;
            StringBuilder firstErr = new StringBuilder();
            if (r.getList() != null) for (var rf : r.getList()) {
                Long id = kit.saveAndSyncRefund(shop, xhsRefund(rf), "XHS", firstErr);
                if (id != null) ins++; else fail++;
            }
            return kit.finishRefundBatch(shop, "REFUND", "XHS", pp, et, lt, begin, ins, fail, firstErr);
        } catch (Exception ex) { return kit.err(shop, "REFUND", "XHS:" + ex.getMessage(), begin); }
    }
    public ResultVo<String> pullXhsRefundDetail(OShop shop, String afterId, long begin) {
        var p = kit.chk(shop, 700); if (p == null) return kit.err(shop, "REFUND", "校验失败", begin);
        try {
            var r = xhsRefundApiHelper.getRefundDetailVo(p.getAppKey(), p.getAppSecret(), p.getAccessToken(), afterId);
            if (r.getCode() != 0 || r.getData() == null) return kit.errLog(shop, "REFUND", r.getMsg(), "{afterId:" + afterId + "}", begin);
            return kit.finishSingleRefund(shop, "XHS", afterId, "{afterId:" + afterId + "}", begin, xhsRefund(r.getData()), new StringBuilder());
        } catch (Exception ex) { return kit.err(shop, "REFUND", "XHS detail:" + ex.getMessage(), begin); }
    }
    private ShopRefund xhsRefund(AfterSaleInfoResponse rf) {
        ShopRefund r = new ShopRefund(); r.setPlatformType("XHS");
        r.setAfterId(rf.getReturnsId());
        r.setType(PlatformRefundStatusMapper.xhsType(rf.getReturnType()));
        int st = PlatformRefundStatusMapper.xhsStatus(rf.getStatus());
        r.setStatus(st);
        r.setStatusCode(PlatformRefundStatusMapper.codeOrUnknown(rf.getStatus()));
        r.setStatusName(PlatformRefundStatusMapper.truncate(PlatformRefundStatusMapper.xhsStatusLabel(rf.getStatus()), 34));
        r.setRefundStatus(PlatformRefundStatusMapper.omsRefundStatus(st));
        r.setOrderId(rf.getOrderId());
        int refundFen = (int) Math.round(rf.getRefundAmountYuan() * 100);
        int orderFen = (int) Math.round(rf.getAppliedSkusAmountYuan() * 100);
        r.setRefundAmount(refundFen);
        r.setOrderAmount(orderFen > 0 ? orderFen : refundFen);
        int cnt = 1, sellCnt = 1;
        r.setCreateTime(rf.getApplyTime() != null ? rf.getApplyTime() : null);
        r.setUpdateTime(rf.getUpdatedAt() != null ? rf.getUpdatedAt() : null);
        r.setReason(StringUtils.hasText(rf.getDesc()) ? rf.getDesc() : rf.getReasonNameZh());
        if (rf.getSkus() != null && !rf.getSkus().isEmpty() && rf.getSkus().get(0) != null) {
            var sku = rf.getSkus().get(0);
            r.setSkuId(sku.getSkuId());
            r.setOuterId(sku.getScskucode());
            r.setGoodsName(sku.getSkuName());
            r.setGoodsImage(sku.getImage());
            r.setGoodsPrice(sku.getPrice() != null ? (int) Math.round(sku.getPrice() * 100) : 0);
            if (sku.getAppliedCount() != null && sku.getAppliedCount() > 0) cnt = sku.getAppliedCount();
            sellCnt = sku.getBoughtCount() != null && sku.getBoughtCount() > 0 ? sku.getBoughtCount() : cnt;
            if (orderFen <= 0 && sku.getAppliedTotalAmountYuan() != null) {
                int lineFen = (int) Math.round(sku.getAppliedTotalAmountYuan() * 100);
                if (lineFen > 0) r.setOrderAmount(lineFen);
            }
        }
        r.setCount(cnt); r.setSellCount(sellCnt);
        r.setUserShipStatus(0); r.setDisputeRefundStatus(0); r.setOrderStatus("UNKNOWN");
        return r;
    }
    public ResultVo<String> pullXhsGoods(OShop shop, long begin) {
        var p = kit.chk(shop, 700); if (p == null) return kit.err(shop, "GOODS", "校验失败", begin);
        try {
            var r = xhsGoodsApiHelper.pullGoodsItemListVo(p.getAppKey(), p.getAppSecret(), p.getAccessToken());
            if (r.getCode() != 0) return kit.errLog(shop, "GOODS", r.getMsg(), "{}", begin);
            int success = 0;
            if (r.getList() != null) for (var g : r.getList()) {
                try { kit.shopGoodsService.savePddGoods(xhsGoods(g), shop.getId()); success++; } catch (Exception ex) { log.error("XHS商品保存失败", ex); }
            }
            kit.logMsg(shop, "GOODS", "{}", "{success:" + success + "}", begin);
            return ResultVo.success("拉取成功" + success + "件");
        } catch (Exception ex) { return kit.err(shop, "GOODS", "XHS:" + ex.getMessage(), begin); }
    }
    private ShopGoods xhsGoods(GoodsItemInfo g) {
        ShopGoods sg = new ShopGoods(); if (g == null) return sg;
        sg.setProductId(g.getId()); sg.setTitle(g.getName());
        sg.setOuterProductId(g.getArticleNo());
        sg.setSpuCode(g.getArticleNo());
        if (g.getImages() != null && g.getImages().length > 0) {
            sg.setImg(g.getImages()[0]);
            sg.setImgs(String.join(",", g.getImages()));
        }
        List<ShopGoodsSku> skuList = new ArrayList<>();
        if (g.getSkus() != null) for (var s : g.getSkus()) {
            ShopGoodsSku sk = new ShopGoodsSku(); sk.setSkuId(s.getId());
            sk.setOuterSkuId(s.getErpCode()); sk.setPrice(s.getPrice());
            sk.setStockNum(s.getStock()); sk.setSkuName(s.getName());
            sk.setImg(s.getSpecImage()); sk.setSkuCode(s.getScSkucode());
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