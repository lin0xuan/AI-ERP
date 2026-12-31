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
public class PddShopPull {
    private final PullKit kit;

    public ResultVo<String> pullPddOrder(OShop shop, String startTime, String endTime, long begin) {
        var p = kit.chk(shop, 300); if (p == null) return kit.err(shop, "ORDER", "参数校验失败", begin);
        LocalDateTime s = LocalDateTime.parse(startTime + " 00:00:01", PullKit.DT);
        LocalDateTime e = StringUtils.hasText(endTime) ? LocalDateTime.parse(endTime + " 23:59:59", PullKit.DT) : LocalDateTime.parse(startTime + " 23:59:59", PullKit.DT);
        int ss = (int) s.toEpochSecond(ZoneOffset.ofHours(8)), ee = (int) e.toEpochSecond(ZoneOffset.ofHours(8));
        String pp = "{st:" + s.format(PullKit.DT) + "}";
        try {
            var r = PddOrderApiHelper.pullOrderList(p.getAppKey(), p.getAppSecret(), p.getAccessToken(), ss, ee, 1, 100);
            if (r.getCode() != 0) return kit.errLog(shop, "ORDER", r.getMsg(), pp, begin);
            int ins = 0, upd = 0, fail = 0;
            StringBuilder firstErr = new StringBuilder();
            if (r.getData() != null && r.getData().getOrderList() != null) for (var t : r.getData().getOrderList()) {
                int res = kit.saveAndSyncOrder(shop, toOrder(t), "PDD", firstErr);
                if (res == 1) ins++; else if (res == 2) upd++; else fail++;
            }
            return kit.finishOrderBatch(shop, "PDD", pp, begin, ins, upd, fail, firstErr);
        } catch (Exception ex) { return kit.err(shop, "ORDER", "PDD:" + ex.getMessage(), begin); }
    }
    public ResultVo<String> pullPddOrderDetail(OShop shop, String orderId, long begin) {
        var p = kit.chk(shop, 300); if (p == null) return kit.err(shop, "ORDER", "校验失败", begin);
        try {
            var r = PddOrderApiHelper.pullOrderDetail(p.getAppKey(), p.getAppSecret(), p.getAccessToken(), orderId);
            if (r.getCode() != 0 || r.getData() == null) return kit.errLog(shop, "ORDER", r.getMsg(), "{orderId:" + orderId + "}", begin);
            return kit.finishSingleOrder(shop, "PDD", orderId, "{orderId:" + orderId + "}", begin, toOrder(r.getData()), new StringBuilder());
        } catch (Exception ex) { return kit.err(shop, "ORDER", "PDD detail:" + ex.getMessage(), begin); }
    }
    private ShopOrder toOrder(com.aierp.open.pdd.model.Order t) {
        ShopOrder o = new ShopOrder(); o.setPlatformType("PDD"); o.setOrderId(t.getOrderSn());
        o.setOrderTime(kit.ts(t.getCreatedTime())); o.setUpdateTime(kit.ts(t.getUpdatedAt()));
        o.setOrderTimeText(t.getCreatedTime()); o.setOrderStatus(PlatformRefundStatusMapper.pddOrderStatus(t.getOrderStatus())); o.setPlatformOrderStatus(String.valueOf(t.getOrderStatus())); o.setRefundStatus(t.getRefundStatus());
        o.setGoodsAmount(kit.fen(t.getGoodsAmount())); o.setOrderAmount(kit.fen(t.getPayAmount())); o.setFreight(kit.fen(t.getPostage()));
        o.setPaymentAmount(kit.fen(t.getPayAmount())); o.setPayTime(kit.ts(t.getPayTime())); o.setPaymentMethod(t.getPayType());
        o.setDiscountAmount(kit.fen(t.getDiscountAmount())); o.setSellerDiscount(kit.fen(t.getSellerDiscount())); o.setPlatformDiscount(kit.fen(t.getPlatformDiscount()));
        o.setChangePrice(kit.fen(t.getOrderChangeAmount())); o.setBuyerMemo(t.getBuyerMemo()); o.setRemark(t.getRemark());
        o.setProvince(t.getProvince()); o.setCity(t.getCity()); o.setCounty(t.getTown()); o.setAddress(t.getReceiverAddress());
        o.setReceiverName(t.getReceiverName()); o.setReceiverPhone(t.getReceiverPhone());
        o.setShipDoneTime(kit.ts(t.getShippingTime())); o.setFinishTime(kit.ts(t.getReceiveTime())); o.setLatestDeliveryTime(kit.ts(t.getLastShipTime()));
        List<ShopOrderItem> items = new ArrayList<>();
        if (t.getItemList() != null) for (var it : t.getItemList()) {
            ShopOrderItem i = new ShopOrderItem(); i.setOrderId(t.getOrderSn());
            Object gidObj = it.getGoodsId(); Object skuObj = it.getSkuId();
            i.setProductId(gidObj == null ? null : String.valueOf(gidObj)); i.setSkuId(skuObj == null ? null : String.valueOf(skuObj));
            i.setTitle(it.getGoodsName()); i.setImg(it.getGoodsImg()); i.setQuantity(it.getGoodsCount());
            i.setSalePrice(kit.fen(it.getGoodsPrice())); i.setOuterProductId(it.getOuterGoodsId());
            i.setOuterSkuId(it.getOuterId()); i.setSkuName(it.getGoodsSpec()); i.setOrderTime(o.getOrderTime());
            items.add(i);
        }
        o.setItems(items);
        // saveOrder 需要这些默认值
        o.setOrderType(0); o.setOrderMode(0); o.setErpShipStatus(0); o.setConfirmStatus(0);
        finalizeItems(o);
        return o;
    }
    public ResultVo<String> pullPddRefund(OShop shop, long begin) {
        var p = kit.chk(shop, 300); if (p == null) return kit.err(shop, "REFUND", "校验失败", begin);
        var lt = kit.pullLasttimeService.getLasttimeByShop(shop.getId(), "REFUND");
        LocalDateTime st = lt == null ? LocalDateTime.now().minusMinutes(30) : lt.getLasttime().minusMinutes(5);
        LocalDateTime et = LocalDateTime.now();
        int ss = (int) st.toEpochSecond(ZoneOffset.ofHours(8)), ee = (int) et.toEpochSecond(ZoneOffset.ofHours(8));
        String pp = "{st:" + st.format(PullKit.DT) + "}";
        try {
            var r = PddRefundApiHelper.pullRefundList(p.getAppKey(), p.getAppSecret(), p.getAccessToken(), ss, ee, 1, 20);
            if (r.getCode() != 0) return kit.errLog(shop, "REFUND", r.getMsg(), pp, begin);
            int ins = 0, fail = 0;
            StringBuilder firstErr = new StringBuilder();
            if (r.getList() != null) for (var rf : r.getList()) {
                Long id = kit.saveAndSyncRefund(shop, toRefund(rf), "PDD", firstErr);
                if (id != null) ins++; else fail++;
            }
            return kit.finishRefundBatch(shop, "REFUND", "PDD", pp, et, lt, begin, ins, fail, firstErr);
        } catch (Exception ex) { return kit.err(shop, "REFUND", "PDD:" + ex.getMessage(), begin); }
    }
    private ShopRefund toRefund(com.aierp.open.pdd.model.AfterSale rf) {
        ShopRefund r = new ShopRefund(); r.setPlatformType("PDD");
        r.setAfterId(rf.getId() == null ? null : rf.getId().toString());
        r.setType(PlatformRefundStatusMapper.pddType(rf.getAfterSalesType()));
        int st = PlatformRefundStatusMapper.pddStatus(rf.getAfterSalesStatus());
        r.setStatus(st);
        r.setStatusCode(PlatformRefundStatusMapper.codeOrUnknown(rf.getAfterSalesStatus()));
        r.setStatusName(PlatformRefundStatusMapper.truncate(PlatformRefundStatusMapper.pddStatusLabel(rf.getAfterSalesStatus()), 34));
        r.setRefundStatus(PlatformRefundStatusMapper.omsRefundStatus(st));
        r.setOrderId(rf.getOrderSn());
        r.setOrderAmount(kit.fen(rf.getOrderAmount()));
        r.setProductId(rf.getGoodsId() == null ? null : rf.getGoodsId().toString());
        r.setGoodsName(rf.getGoodsName()); r.setGoodsImage(rf.getGoodImage()); r.setSkuId(rf.getSkuId());
        int cnt = rf.getGoodsNumber() != null && rf.getGoodsNumber() > 0 ? rf.getGoodsNumber() : 1;
        r.setCount(cnt); r.setSellCount(cnt); r.setRefundAmount(kit.fen(rf.getRefundAmount()));
        r.setReturnWaybillId(rf.getTrackingNumber()); r.setReturnDeliveryName(rf.getShippingName());
        r.setCreateTime(kit.ts(rf.getCreatedTime())); r.setUpdateTime(kit.ts(rf.getUpdatedTime()));
        r.setReason(rf.getAfterSaleReason()); r.setOuterId(rf.getOuterId());
        r.setGoodsPrice(kit.fen(rf.getGoodsPrice())); r.setDisputeRefundStatus(rf.getDisputeRefundStatus());
        r.setUserShipStatus(0); r.setOrderStatus("UNKNOWN");
        return r;
    }
    public ResultVo<String> pullPddRefundDetail(OShop shop, String afterId, long begin) {
        var p = kit.chk(shop, 300); if (p == null) return kit.err(shop, "REFUND", "校验失败", begin);
        try {
            var r = PddRefundApiHelper.pullRefundDetil(p.getAppKey(), p.getAppSecret(), p.getAccessToken(), afterId, null);
            if (r.getCode() != 0) return kit.errLog(shop, "REFUND", r.getMsg(), "{afterId:" + afterId + "}", begin);
            if (r.getData() == null) return kit.errLog(shop, "REFUND", "平台返回空售后详情", "{afterId:" + afterId + "}", begin);
            return kit.finishSingleRefund(shop, "PDD", afterId, "{afterId:" + afterId + "}", begin, toRefund(r.getData()), new StringBuilder());
        } catch (Exception ex) { return kit.err(shop, "REFUND", "PDD detail:" + ex.getMessage(), begin); }
    }
    public ResultVo<String> pullPddGoods(OShop shop, Integer pullType, long begin) {
        var p = kit.chk(shop, 300); if (p == null) return kit.err(shop, "GOODS", "校验失败", begin);
        try {
            var r = PddGoodsApiHelper.pullGoodsList(p.getAppKey(), p.getAppSecret(), p.getAccessToken(), 1, 20);
            if (r.getCode() != 0) return kit.errLog(shop, "GOODS", r.getMsg(), "{}", begin);
            int success = 0;
            if (r.getData() != null && r.getData().getGoodsList() != null) for (var g : r.getData().getGoodsList()) {
                try { kit.shopGoodsService.savePddGoods(toGoods(g), shop.getId()); success++; } catch (Exception ex) { log.error("PDD商品保存失败", ex); }
            }
            kit.upsertLt(shop.getId(), "GOODS", LocalDateTime.now(), null);
            kit.logMsg(shop, "GOODS", "{pullType:" + pullType + "}", "{success:" + success + "}", begin);
            return ResultVo.success("拉取成功" + success + "件");
        } catch (Exception ex) { return kit.err(shop, "GOODS", "PDD:" + ex.getMessage(), begin); }
    }
    private ShopGoods toGoods(com.aierp.open.pdd.model.Goods g) {
        ShopGoods sg = new ShopGoods(); sg.setProductId(String.valueOf(g.getGoodsId())); sg.setTitle(g.getGoodsName());
        sg.setImg(g.getThumbUrl()); sg.setImgs(g.getImageUrl()); sg.setQuantity(g.getGoodsQuantity());
        sg.setStatus(g.getIsOnsale()); sg.setAddTime((long) g.getCreatedAt());
        List<ShopGoodsSku> skuList = new ArrayList<>();
        if (g.getSkuList() != null) for (var s : g.getSkuList()) {
            ShopGoodsSku sk = new ShopGoodsSku(); sk.setSkuId(String.valueOf(s.getSkuId())); sk.setOuterSkuId(s.getOuterId());
            sk.setOuterProductId(s.getOuterGoodsId()); sk.setStockNum(s.getSkuQuantity()); sk.setStatus(s.getIsSkuOnsale());
            sk.setSkuName(s.getSpec()); skuList.add(sk);
            if (!StringUtils.hasText(sg.getOuterProductId()) && StringUtils.hasText(s.getOuterGoodsId())) sg.setOuterProductId(s.getOuterGoodsId());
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