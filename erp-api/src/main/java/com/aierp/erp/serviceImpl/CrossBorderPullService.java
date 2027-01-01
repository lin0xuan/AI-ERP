package com.aierp.erp.serviceImpl;

import com.aierp.common.ResultVo;
import com.aierp.enums.EnumShopType;
import com.aierp.model.entity.OShop;
import com.aierp.model.entity.OShopPullLogs;
import com.aierp.model.entity.ShopGoods;
import com.aierp.model.entity.ShopGoodsSku;
import com.aierp.model.entity.ShopOrder;
import com.aierp.model.entity.ShopOrderItem;
import com.aierp.model.entity.ShopRefund;
import com.aierp.model.util.OrderItemNormalizer;
import com.aierp.open.amazon.AmazonSpApiClient;
import com.aierp.open.shopify.ShopifyAdminClient;
import com.aierp.open.shopify.ShopifyAdminClient.OrderConnection;
import com.aierp.service.OShopPullLogsService;
import com.aierp.service.ShopGoodsService;
import com.aierp.service.ShopOrderService;
import com.aierp.service.ShopRefundService;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 把 Amazon、Shopify 的平台响应写入统一的店铺订单和商品表。
 * 认不出订单结构时返回错误，不会记成拉取成功。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CrossBorderPullService {

    private final ShopOrderService shopOrderService;
    private final ShopGoodsService shopGoodsService;
    private final ShopRefundService shopRefundService;
    private final ShopSyncService shopSyncService;
    private final OShopPullLogsService pullLogsService;

    public ResultVo<String> pullOrders(OShop shop, String startTime, String endTime, long begin) {
        boolean isShopify = shop.getType() == EnumShopType.SHOPIFY.getIndex();
        try {
            String startIso = toIso(startTime);
            String endIso = StringUtils.hasText(endTime) ? toIso(endTime) : null;
            validateTimeRange(isShopify, startIso, endIso);

            // 先拉全所有分页再落库；任一页失败/游标异常均判为分页中断，绝不把半截结果报全量成功
            List<JSONObject> orders = fetchAllOrders(shop, isShopify, startIso, endIso);
            int[] counters = new int[3]; // ins, upd, fail
            StringBuilder firstErr = new StringBuilder();
            for (JSONObject node : orders) {
                try {
                    ShopOrder order = isShopify ? shopifyOrder(node) : amazonOrder(node);
                    if (!StringUtils.hasText(order.getOrderId())) {
                        counters[2]++;
                        if (firstErr.length() == 0) firstErr.append("平台返回缺少订单号");
                        continue;
                    }
                    List<ShopRefund> refundRows = isShopify ? shopifyRefundsOf(shop, node, order) : List.of();
                    saveOrderAndRefunds(shop, order, refundRows, counters, firstErr);
                } catch (Exception ex) {
                    log.warn("跨境订单保存失败 shopId={}: {}", shop.getId(), ex.getMessage());
                    if (firstErr.length() == 0) firstErr.append(ex.getMessage());
                    counters[2]++;
                }
            }
            if (counters[2] > 0) {
                return fail(shop, "ORDER", "跨境订单同步存在失败：新增" + counters[0] + "，更新" + counters[1] + "，失败" + counters[2]
                        + "；示例原因：" + firstErr, begin);
            }
            log(shop, "ORDER", "{start:" + startTime + ",end:" + endTime + "}",
                    "{ins:" + counters[0] + ",upd:" + counters[1] + ",fail:0}", begin);
            return ok("成功，新增" + counters[0] + "，更新" + counters[1] + "，失败0");
        } catch (Exception ex) {
            return fail(shop, "ORDER", safeMsg(ex), begin);
        }
    }

    private void saveOrderAndRefunds(OShop shop, ShopOrder order, List<ShopRefund> refundRows,
                                     int[] counters, StringBuilder firstErr) {
        var saved = shopOrderService.saveOrder(shop.getId(), shop.getMerchantId(), shop.getType(), order);
        boolean saveOk = saved != null && saved.getData() != null && saved.getData() > 0
                && (saved.getCode() == 0 || saved.getCode() == 1800);
        if (!saveOk) {
            counters[2]++;
            if (firstErr.length() == 0) firstErr.append("订单保存失败:").append(saved == null ? "无响应" : saved.getMsg());
            return;
        }
        var sync = shopSyncService.syncOrder(saved.getData());
        if (sync == null || sync.getCode() != 0) {
            counters[2]++;
            if (firstErr.length() == 0) firstErr.append("订单汇聚ERP失败(id=").append(saved.getData()).append("):")
                    .append(sync == null ? "无响应" : sync.getMsg());
            return;
        }
        if (saved.getCode() == 0) counters[0]++; else counters[1]++;
        for (ShopRefund rf : refundRows) {
            try {
                var rr = shopRefundService.saveRefund(shop.getId(), rf);
                if (rr == null || rr.getCode() != 0 || rr.getData() == null) {
                    counters[2]++;
                    if (firstErr.length() == 0) firstErr.append("退款保存失败:").append(rr == null ? "无响应" : rr.getMsg());
                    continue;
                }
                var rsync = shopSyncService.syncRefund(rr.getData());
                if (rsync == null || rsync.getCode() != 0) {
                    counters[2]++;
                    if (firstErr.length() == 0) firstErr.append("退款汇聚ERP失败:").append(rsync == null ? "无响应" : rsync.getMsg());
                }
            } catch (Exception ex) {
                counters[2]++;
                if (firstErr.length() == 0) firstErr.append("退款同步异常:").append(safeMsg(ex));
            }
        }
    }

    public ResultVo<String> pullOrderDetail(OShop shop, String orderId, long begin) {
        try {
            if (!StringUtils.hasText(orderId)) {
                return fail(shop, "ORDER", "orderId 不能为空", begin);
            }
            String targetOrderId = orderId.trim();
            boolean isShopify = shop.getType() == EnumShopType.SHOPIFY.getIndex();
            ShopOrder order;
            List<ShopRefund> refundRows;
            if (isShopify) {
                ShopifyAdminClient client = shopify(shop);
                JSONObject node = client.order(targetOrderId);
                if (node == null || node.isEmpty()) {
                    return fail(shop, "ORDER", "Shopify 没有找到订单 " + targetOrderId, begin);
                }
                completeShopifyOrder(client, node);
                order = shopifyOrder(node);
                if (!StringUtils.hasText(order.getOrderId())) order.setOrderId(targetOrderId);
                refundRows = shopifyRefundsOf(shop, node, order);
            } else {
                JSONObject payload = amazon(shop).getOrder(targetOrderId);
                List<JSONObject> found = amazonOrders(payload);
                JSONObject node = found.isEmpty() ? null : found.get(0);
                if (node == null || node.isEmpty()
                        || !StringUtils.hasText(firstText(node, "orderId", "AmazonOrderId", "amazonOrderId", "id"))) {
                    return fail(shop, "ORDER", "Amazon 未返回有效订单对象，未写入任何合成订单: " + targetOrderId, begin);
                }
                order = amazonOrder(node);
                if (!StringUtils.hasText(order.getOrderId())) order.setOrderId(targetOrderId);
                refundRows = List.of();
            }
            int[] counters = new int[3];
            StringBuilder firstErr = new StringBuilder();
            saveOrderAndRefunds(shop, order, refundRows, counters, firstErr);
            if (counters[2] > 0) {
                return fail(shop, "ORDER", "订单[" + targetOrderId + "]同步存在失败：" + firstErr, begin);
            }
            log(shop, "ORDER", "{orderId:" + targetOrderId + "}", "{ins:" + counters[0] + ",upd:" + counters[1] + ",fail:0}", begin);
            return ok("订单[" + targetOrderId + "]同步完成");
        } catch (Exception ex) {
            return fail(shop, "ORDER", safeMsg(ex), begin);
        }
    }

    public ResultVo<String> pullRefunds(OShop shop, long begin) {
        if (shop.getType() != EnumShopType.SHOPIFY.getIndex()) {
            return fail(shop, "REFUND", "Amazon Orders API(v2026-01-01) 不包含退款资金执行明细，仅凭订单取消或支付方式无法确认真实退款；"
                    + "为避免伪造退款账目已停止伪同步，真实退款需接入 Amazon Finances API。", begin);
        }
        String start = LocalDateTime.now().minusDays(7).toLocalDate().toString();
        ResultVo<String> orders = pullOrders(shop, start, null, begin);
        if (orders.getCode() != 0) return orders;
        return ok("已按近 7 天订单同步 Shopify 退款明细与资金交易状态。" + orders.getMsg());
    }

    public ResultVo<String> pullGoods(OShop shop, long begin) {
        try {
            JSONObject payload = shop.getType() == EnumShopType.SHOPIFY.getIndex()
                    ? shopify(shop).products(null, 50)
                    : amazon(shop).searchListings(require(shop.getSellerId(), "Amazon sellerId"), marketplace(shop), null, 20);
            List<JSONObject> products = shop.getType() == EnumShopType.SHOPIFY.getIndex()
                    ? edges(payload, "products") : listings(payload);
            if (products.isEmpty()) {
                return fail(shop, "GOODS", "平台没有返回可识别的商品，未写入。", begin);
            }
            int ok = 0;
            int fail = 0;
            String firstErr = null;
            for (JSONObject node : products) {
                try {
                    ShopGoods goods = shop.getType() == EnumShopType.SHOPIFY.getIndex()
                            ? shopifyGoods(node) : amazonGoods(node);
                    if (!StringUtils.hasText(goods.getProductId())) {
                        fail++;
                        if (firstErr == null) firstErr = "平台商品缺少商品标识(sku/productId)";
                        continue;
                    }
                    var savedGoods = shopGoodsService.saveOrUpdateGoods(shop.getId(), shop.getMerchantId(), shop.getType(), goods);
                    if (savedGoods == null || savedGoods.getCode() != 0) {
                        fail++;
                        if (firstErr == null) firstErr = "商品保存失败:" + (savedGoods == null ? "无响应" : savedGoods.getMsg());
                        continue;
                    }
                    ok++;
                } catch (Exception ex) {
                    fail++;
                    if (firstErr == null) firstErr = safeMsg(ex);
                }
            }
            if (fail > 0) {
                return fail(shop, "GOODS", "商品同步存在失败：成功" + ok + "，失败" + fail
                        + (firstErr != null ? "；示例原因：" + firstErr : ""), begin);
            }
            log(shop, "GOODS", "{}", "{ok:" + ok + ",fail:0}", begin);
            return ok("商品同步完成，成功" + ok + "，失败0");
        } catch (Exception ex) {
            return fail(shop, "GOODS", safeMsg(ex), begin);
        }
    }

    private ShopOrder shopifyOrder(JSONObject node) {
        ShopOrder order = baseOrder("SHOPIFY", gidTail(node.getString("id")), node.getString("createdAt"), node.getString("updatedAt"));
        order.setOrderStatus(shopifyStatus(node.getString("displayFulfillmentStatus"), node.getString("displayFinancialStatus"), node.getString("cancelledAt")));
        JSONObject money = dig(node, "totalPriceSet", "shopMoney");
        if (money != null) order.setOrderAmount(fen(money.getString("amount")));
        JSONObject address = node.getJSONObject("shippingAddress");
        if (address != null) {
            order.setReceiverName(address.getString("name"));
            order.setReceiverPhone(address.getString("phone"));
            order.setProvince(address.getString("province"));
            order.setCity(address.getString("city"));
            order.setAddress(address.getString("address1"));
        }
        List<ShopOrderItem> items = new ArrayList<>();
        JSONObject lineItems = node.getJSONObject("lineItems");
        JSONArray nodes = lineItems == null ? null : lineItems.getJSONArray("nodes");
        if (nodes != null) {
            for (int i = 0; i < nodes.size(); i++) {
                JSONObject line = nodes.getJSONObject(i);
                if (line == null) continue;
                ShopOrderItem item = new ShopOrderItem();
                item.setOrderId(order.getOrderId());
                item.setSubOrderId(gidTail(line.getString("id")));
                item.setProductId(gidTail(digString(line, "product", "id")));
                item.setSkuId(firstText(line, "sku", digString(line, "variant", "sku")));
                item.setTitle(firstText(line, "title", "name"));
                item.setQuantity(line.getInteger("quantity"));
                JSONObject price = dig(line, "originalUnitPriceSet", "shopMoney");
                if (price != null) item.setSalePrice(fen(price.getString("amount")));
                item.setOrderTime(order.getOrderTime());
                items.add(item);
            }
        }
        order.setItems(items);
        OrderItemNormalizer.normalizeItems(order);
        return order;
    }

    private ShopOrder amazonOrder(JSONObject node) {
        if (node == null) return baseOrder("AMAZON", null, null, null);
        String orderId = firstText(node, "orderId", "AmazonOrderId", "amazonOrderId", "id");
        ShopOrder order = baseOrder("AMAZON", orderId,
                firstText(node, "createdTime", "PurchaseDate", "purchaseDate", "createdAt"),
                firstText(node, "lastUpdatedTime", "LastUpdateDate", "lastUpdateDate", "updatedAt"));
        String statusText = firstText(dig(node, "fulfillment"), "fulfillmentStatus");
        if (statusText == null) statusText = firstText(node, "OrderStatus", "orderStatus", "status");
        order.setOrderStatus(amazonStatus(statusText));

        String amount = moneyText(dig(node, "proceeds", "grandTotal"));
        if (amount == null) {
            JSONObject total = node.getJSONObject("OrderTotal");
            if (total == null) total = node.getJSONObject("orderTotal");
            if (total != null) {
                amount = firstText(total, "Amount", "amount");
                if (amount == null) amount = moneyText(total.get("totalAmount"));
            }
        }
        if (amount == null) amount = moneyText(node.get("amount"));
        if (amount != null) {
            try {
                order.setOrderAmount(fen(amount));
            } catch (Exception ignored) {
                log.warn("Amazon 订单金额解析失败 orderId={} amount={}", orderId, amount);
            }
        }

        JSONObject address = dig(node, "recipient", "deliveryAddress");
        if (address == null) address = node.getJSONObject("ShippingAddress");
        if (address != null) {
            order.setReceiverName(firstText(address, "name", "Name"));
            order.setReceiverPhone(firstText(address, "phone", "phoneNumber", "Phone"));
            order.setProvince(firstText(address, "stateOrRegion", "StateOrRegion"));
            order.setCity(firstText(address, "city", "City"));
            String line1 = firstText(address, "addressLine1", "AddressLine1");
            String line2 = firstText(address, "addressLine2", "AddressLine2");
            String full = line1 == null ? line2 : (line2 == null ? line1 : line1 + " " + line2);
            order.setAddress(full);
        }

        JSONArray itemNodes = node.getJSONArray("orderItems");
        if (itemNodes == null) itemNodes = node.getJSONArray("OrderItems");
        if (itemNodes != null) {
            List<ShopOrderItem> items = new ArrayList<>();
            for (int i = 0; i < itemNodes.size(); i++) {
                JSONObject raw = itemNodes.getJSONObject(i);
                if (raw == null) continue;
                ShopOrderItem item = new ShopOrderItem();
                item.setOrderId(order.getOrderId());
                item.setSubOrderId(firstText(raw, "orderItemId", "OrderItemId"));
                JSONObject product = raw.getJSONObject("product");
                String asin = product != null ? firstText(product, "asin") : firstText(raw, "ASIN", "asin");
                String sellerSku = product != null ? firstText(product, "sellerSku") : firstText(raw, "SellerSKU");
                item.setProductId(asin != null ? asin : sellerSku);
                item.setSkuId(sellerSku != null ? sellerSku : asin);
                String title = product != null ? firstText(product, "title", "itemName") : null;
                if (title == null) title = firstText(raw, "Title", "title");
                item.setTitle(title);
                Integer qty = raw.getInteger("quantityOrdered");
                if (qty == null) qty = raw.getInteger("QuantityOrdered");
                item.setQuantity(qty);

                Integer unitFen = moneyFen(dig(product, "price", "unitPrice"));
                Integer totalFen = moneyFen(dig(raw, "proceeds", "proceedsTotal"));
                if (totalFen == null) {
                    JSONObject itemPrice = raw.getJSONObject("ItemPrice");
                    if (itemPrice != null) {
                        String itemAmt = firstText(itemPrice, "Amount", "amount");
                        if (itemAmt != null) {
                            try { totalFen = fen(itemAmt); } catch (Exception ignored) { }
                        }
                    }
                }
                item.setSalePrice(unitFen != null ? unitFen
                        : (totalFen != null && qty != null && qty > 0 ? (int) Math.round((double) totalFen / qty) : totalFen));
                item.setItemAmount(totalFen != null ? totalFen
                        : (unitFen != null && qty != null ? unitFen * qty : unitFen));
                item.setOrderTime(order.getOrderTime());
                items.add(item);
            }
            order.setItems(items);
        }
        return order;
    }

    private static Integer moneyFen(JSONObject moneyNode) {
        String text = moneyText(moneyNode);
        if (text == null) return null;
        try {
            return fen(text);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String moneyText(Object node) {
        if (node instanceof JSONObject obj) return obj.getString("amount");
        if (node instanceof String s && !s.isBlank()) return s;
        return null;
    }

    private ShopGoods shopifyGoods(JSONObject node) {
        ShopGoods goods = new ShopGoods();
        goods.setProductId(gidTail(node.getString("id")));
        goods.setTitle(node.getString("title"));
        goods.setOuterProductId(node.getString("handle"));
        JSONObject media = dig(node, "featuredMedia", "preview", "image");
        if (media != null) goods.setImg(media.getString("url"));
        List<ShopGoodsSku> skus = new ArrayList<>();
        JSONObject variants = node.getJSONObject("variants");
        JSONArray nodes = variants == null ? null : variants.getJSONArray("nodes");
        if (nodes != null) {
            for (int i = 0; i < nodes.size(); i++) {
                JSONObject variant = nodes.getJSONObject(i);
                ShopGoodsSku sku = new ShopGoodsSku();
                sku.setSkuId(gidTail(variant.getString("id")));
                sku.setSkuName(variant.getString("title"));
                sku.setOuterSkuId(variant.getString("sku"));
                sku.setStockNum(variant.getInteger("inventoryQuantity"));
                skus.add(sku);
            }
        }
        goods.setSkuList(skus);
        return goods;
    }

    private ShopGoods amazonGoods(JSONObject node) {
        ShopGoods goods = new ShopGoods();
        goods.setProductId(firstText(node, "sku", "sellerSku", "asin", "id"));
        goods.setTitle(firstText(node, "itemName", "title", "name"));
        JSONArray summaries = node.getJSONArray("summaries");
        if (summaries != null && !summaries.isEmpty()) {
            JSONObject summary = summaries.getJSONObject(0);
            if (!StringUtils.hasText(goods.getTitle())) goods.setTitle(summary.getString("itemName"));
            if (!StringUtils.hasText(goods.getProductId())) goods.setProductId(summary.getString("asin"));
        }
        // Listings 商品同步也必须生成 SKU 行，否则 SKU 库存无法写入 oms_shop_goods_sku
        List<ShopGoodsSku> skus = new ArrayList<>();
        String sellerSku = firstText(node, "sku", "sellerSku");
        if (sellerSku != null || goods.getProductId() != null) {
            ShopGoodsSku sku = new ShopGoodsSku();
            String skuKey = sellerSku != null ? sellerSku : goods.getProductId();
            sku.setSkuId(skuKey);
            sku.setOuterSkuId(sellerSku);
            sku.setSkuName(goods.getTitle());
            sku.setProductId(goods.getProductId());
            sku.setProductTitle(goods.getTitle());
            sku.setImg(goods.getImg());
            JSONArray availability = node.getJSONArray("fulfillmentAvailability");
            if (availability != null) {
                Integer defaultQty = null;
                Integer anyQty = null;
                for (int i = 0; i < availability.size(); i++) {
                    JSONObject entry = availability.getJSONObject(i);
                    if (entry == null || entry.getInteger("quantity") == null) continue;
                    if (anyQty == null) anyQty = entry.getInteger("quantity");
                    if ("DEFAULT".equals(entry.getString("fulfillmentChannelCode"))) {
                        defaultQty = entry.getInteger("quantity");
                        break;
                    }
                }
                sku.setStockNum(defaultQty != null ? defaultQty : anyQty);
            }
            skus.add(sku);
        }
        goods.setSkuList(skus);
        return goods;
    }

    /**
     * 将 Shopify Order.refunds 展开为 oms_shop_refund 行：
     * - 资金状态只认 OrderTransaction(kind=REFUND, status=SUCCESS/PENDING)，存在 Refund 对象不代表钱已退回；
     * - 未成功交易 refundAmount 一律记 0，绝不拿订单总额或预计退款额充当已退金额；
     * - 成功退款优先按 refundLineItems 归属到真实子单（subOrderId=LineItem ID），
     *   交易实退金额与退款行小计+税额之和的正差额（如退运费/订单级优惠补差）独立记为 ORDER-LEVEL 调整行(count=0)，
     *   保证各行 refundAmount 之和严格等于资金实退金额且不抬高子单已退数量。
     */
    private List<ShopRefund> shopifyRefundsOf(OShop shop, JSONObject node, ShopOrder order) {
        String financial = node.getString("displayFinancialStatus");
        JSONArray refunds = node.getJSONArray("refunds");
        List<JSONObject> refundList = new ArrayList<>();
        if (refunds != null) {
            for (int i = 0; i < refunds.size(); i++) {
                JSONObject r = refunds.getJSONObject(i);
                if (r != null) refundList.add(r);
            }
        }
        boolean platformFlaggedRefunded = "REFUNDED".equals(financial) || "PARTIALLY_REFUNDED".equals(financial);
        if (platformFlaggedRefunded && refundList.isEmpty()) {
            throw new IllegalStateException("订单[" + order.getOrderId() + "] 平台财务状态为 " + financial
                    + "，但响应未返回任何退款明细(refunds为空)，已中止以防伪造退款金额");
        }
        List<ShopRefund> result = new ArrayList<>();
        for (JSONObject r : refundList) {
            String rid = refundId(r);
            JSONObject rliConn = r.getJSONObject("refundLineItems");
            JSONObject txConn = r.getJSONObject("transactions");

            boolean hasSuccessRefundTx = false;
            boolean hasPendingRefundTx = false;
            int successTxFen = 0;
            JSONArray txNodes = txConn != null ? txConn.getJSONArray("nodes") : null;
            if (txNodes != null) {
                for (int i = 0; i < txNodes.size(); i++) {
                    JSONObject tx = txNodes.getJSONObject(i);
                    if (tx == null) continue;
                    String kind = tx.getString("kind");
                    String st = tx.getString("status");
                    if ("REFUND".equalsIgnoreCase(kind)) {
                        if ("SUCCESS".equalsIgnoreCase(st)) {
                            hasSuccessRefundTx = true;
                            Integer amt = moneySetFen(tx, "amountSet");
                            successTxFen += amt != null ? amt : 0;
                        } else if ("PENDING".equalsIgnoreCase(st)) {
                            hasPendingRefundTx = true;
                        }
                    }
                }
            }

            int status = hasSuccessRefundTx ? 4 : (hasPendingRefundTx ? 3 : 2);
            List<JSONObject> rliList = new ArrayList<>();
            JSONArray rliNodes = rliConn != null ? rliConn.getJSONArray("nodes") : null;
            if (rliNodes != null) {
                for (int i = 0; i < rliNodes.size(); i++) {
                    JSONObject rli = rliNodes.getJSONObject(i);
                    if (rli != null) rliList.add(rli);
                }
            }

            if (rliList.isEmpty()) {
                ShopRefund row = newShopifyRefund(shop, order, status);
                row.setAfterId(shopifyRefundAfterId(rid, "ORDER"));
                row.setSubOrderId("ORDER-LEVEL");
                row.setSkuId("");
                row.setCount(0);
                row.setSellCount(0);
                row.setOrderAmount(order.getOrderAmount() != null ? order.getOrderAmount() : 0);
                row.setRefundAmount(hasSuccessRefundTx ? successTxFen : 0);
                result.add(row);
                continue;
            }

            int allocated = 0;
            for (int i = 0; i < rliList.size(); i++) {
                JSONObject rli = rliList.get(i);
                int lineAmt = refundLineAmountFen(rli);
                ShopOrderItem matched = matchShopifyOrderItem(order, rli);
                String rliTail = gidTail(rli.getString("id"));

                ShopRefund row = newShopifyRefund(shop, order, status);
                row.setAfterId(shopifyRefundAfterId(rid, StringUtils.hasText(rliTail) ? rliTail : ("L" + i)));
                row.setType(Boolean.TRUE.equals(rli.getBoolean("restocked")) ? 10 : 11);
                row.setRefundAmount(hasSuccessRefundTx ? lineAmt : 0);
                if (matched != null) {
                    row.setSubOrderId(matched.getSubOrderId());
                    row.setSkuId(matched.getSkuId());
                    row.setProductId(matched.getProductId());
                    Integer itemAmt = matched.getItemAmount() != null ? matched.getItemAmount() : matched.getSalePrice();
                    row.setOrderAmount(itemAmt != null ? itemAmt : (order.getOrderAmount() != null ? order.getOrderAmount() : 0));
                    Integer qty = rli.getInteger("quantity");
                    int count = qty != null && qty >= 0 ? qty : (matched.getQuantity() != null ? matched.getQuantity() : 1);
                    row.setCount(count);
                    row.setSellCount(count);
                    row.setGoodsPrice(matched.getSalePrice());
                } else {
                    // 无法对应到订单真实商品行（如已删除自定义行）：按订单级调整行保留金额，不强挂子单、不带商品数量
                    row.setSubOrderId("ORDER-LEVEL");
                    row.setSkuId("");
                    row.setCount(0);
                    row.setSellCount(0);
                    row.setOrderAmount(order.getOrderAmount() != null ? order.getOrderAmount() : 0);
                }
                if (hasSuccessRefundTx) allocated += lineAmt;
                result.add(row);
            }

            if (hasSuccessRefundTx) {
                int remainder = successTxFen - allocated;
                if (remainder < 0) {
                    throw new IllegalStateException("退款单[" + rid + "] 退款行小计+税额合计(" + allocated
                            + "分)超过资金交易实退金额(" + successTxFen + "分)，账目不一致已中止");
                }
                if (remainder > 0) {
                    ShopRefund adj = newShopifyRefund(shop, order, 4);
                    adj.setAfterId(shopifyRefundAfterId(rid, "ADJ"));
                    adj.setSubOrderId("ORDER-LEVEL");
                    adj.setSkuId("");
                    adj.setCount(0);
                    adj.setSellCount(0);
                    adj.setOrderAmount(order.getOrderAmount() != null ? order.getOrderAmount() : 0);
                    adj.setRefundAmount(remainder);
                    result.add(adj);
                }
            }
        }
        return result;
    }

    private static ShopRefund newShopifyRefund(OShop shop, ShopOrder order, int status) {
        ShopRefund rf = new ShopRefund();
        rf.setShopId(shop.getId());
        rf.setMerchantId(shop.getMerchantId());
        rf.setShopType(shop.getType());
        rf.setPlatformType(order.getPlatformType());
        rf.setOrderId(order.getOrderId());
        rf.setStatus(status);
        rf.setRefundStatus(com.aierp.enums.PlatformRefundStatusMapper.omsRefundStatus(status));
        rf.setType(11);
        rf.setRefundPhase("AFTER_SALE");
        rf.setStatusCode(status == 4 ? "SHOPIFY_REFUND_SUCCESS" : (status == 3 ? "SHOPIFY_REFUND_PENDING" : "SHOPIFY_REFUND_PROCESSING"));
        rf.setStatusName(status == 4 ? "退款成功" : (status == 3 ? "退款中" : "售后处理中"));
        rf.setUserShipStatus(0);
        rf.setDisputeRefundStatus(0);
        rf.setOrderShipStatus(0);
        rf.setGoodsStatus(0);
        return rf;
    }

    private static boolean pageHasNext(JSONObject pageInfo) {
        if (pageInfo == null || !(pageInfo.get("hasNextPage") instanceof Boolean next)) {
            throw new IllegalStateException("分页中断：Shopify 缺少有效的 pageInfo.hasNextPage");
        }
        return next;
    }

    private static String refundId(JSONObject refund) {
        String id = gidTail(refund.getString("id"));
        if (!StringUtils.hasText(id)) id = refund.getString("legacyResourceId");
        if (!StringUtils.hasText(id)) {
            throw new IllegalStateException("Shopify 退款缺少 id 和 legacyResourceId，无法安全同步");
        }
        return id.trim();
    }

    // 在任何订单落库前补齐所有连接。各连接的游标只在其所属对象内有效。
    private static void completeShopifyOrder(ShopifyAdminClient client, JSONObject order) {
        completeConnection(client, order, order.getString("id"), OrderConnection.ITEMS);
        JSONArray refunds = order.getJSONArray("refunds");
        if (refunds == null || refunds.size() >= 250) {
            throw new IllegalStateException("Shopify 退款列表缺失或达到单页上限，无法确认完整性");
        }
        for (int i = 0; i < refunds.size(); i++) {
            JSONObject refund = refunds.getJSONObject(i);
            if (refund == null) throw new IllegalStateException("Shopify 退款节点为空");
            String id = refundId(refund);
            completeConnection(client, refund, id, OrderConnection.REFUND_ITEMS);
            completeConnection(client, refund, id, OrderConnection.TRANSACTIONS);
        }
    }

    private static void completeConnection(ShopifyAdminClient client, JSONObject owner, String id, OrderConnection kind) {
        JSONObject first = owner.getJSONObject(kind.field);
        JSONObject page = first;
        Set<String> seen = new HashSet<>();
        while (true) {
            if (page == null || !(page.get("nodes") instanceof JSONArray nodes)
                    || nodes.stream().anyMatch(node -> !(node instanceof JSONObject))) {
                throw new IllegalStateException("分页中断：Shopify " + kind.field + " 节点不完整");
            }
            if (page != first) first.getJSONArray("nodes").addAll(nodes);
            JSONObject info = page.getJSONObject("pageInfo");
            if (!pageHasNext(info)) {
                first.put("pageInfo", info);
                return;
            }
            if (!(info.get("endCursor") instanceof String cursor) || cursor.isBlank()
                    || !seen.add(cursor) || seen.size() >= 10000) {
                throw new IllegalStateException("分页中断：Shopify " + kind.field + " 游标缺失、重复或超限");
            }
            try {
                page = client.nextOrderPage(kind, id, cursor);
            } catch (java.io.IOException ex) {
                throw new IllegalStateException("分页中断：Shopify " + kind.field + " 续页失败：" + safeMsg(ex), ex);
            }
        }
    }

    private static Integer moneySetFen(JSONObject holder, String field) {
        JSONObject money = dig(holder, field, "shopMoney");
        if (money == null) return null;
        String amount = money.getString("amount");
        if (!StringUtils.hasText(amount)) return null;
        return fen(amount);
    }

    private static int refundLineAmountFen(JSONObject rli) {
        Integer sub = moneySetFen(rli, "subtotalSet");
        Integer tax = moneySetFen(rli, "totalTaxSet");
        if (sub != null) return sub + (tax != null ? tax : 0);
        Integer price = moneySetFen(rli, "priceSet");
        if (price == null) return 0;
        Integer qty = rli.getInteger("quantity");
        return price * (qty != null && qty > 0 ? qty : 1);
    }

    private static ShopOrderItem matchShopifyOrderItem(ShopOrder order, JSONObject rli) {
        List<ShopOrderItem> items = order.getItems();
        if (items == null || items.isEmpty()) return null;
        JSONObject li = rli.getJSONObject("lineItem");
        String lineItemTail = li != null ? gidTail(li.getString("id")) : null;
        if (StringUtils.hasText(lineItemTail)) {
            for (ShopOrderItem it : items) {
                if (it != null && lineItemTail.equals(it.getSubOrderId())) return it;
            }
        }
        String sku = li != null ? li.getString("sku") : null;
        if (!StringUtils.hasText(sku)) sku = rli.getString("sku");
        if (StringUtils.hasText(sku)) {
            for (ShopOrderItem it : items) {
                if (it != null && sku.equals(it.getSkuId())) return it;
            }
        }
        return null;
    }

    /** 生成确定性幂等 afterId（<=50 字符）：短退款 ID 原样可读拼接，长 ID 截断冲突由末段+SHA-256 摘要消除。 */
    private static String shopifyRefundAfterId(String refundIdTail, String discriminator) {
        String rid = refundIdTail.trim();
        String disc = StringUtils.hasText(discriminator) ? discriminator.trim() : "0";
        String plain = "SR-" + rid + "-" + disc;
        if (plain.length() <= 50) return plain;
        String hash = sha256Hex(rid + "|" + disc).substring(0, 12);
        String tail = rid.length() > 12 ? rid.substring(rid.length() - 12) : rid;
        String compact = "SR-" + tail + "-" + hash;
        return compact.length() <= 50 ? compact : "SR-" + hash;
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return String.format("%012d", Math.floorMod(input.hashCode(), 1000000000000L));
        }
    }

    private static ShopOrder baseOrder(String platform, String orderId, String created, String updated) {
        ShopOrder order = new ShopOrder();
        order.setPlatformType(platform);
        order.setOrderId(orderId);
        order.setOrderTime(epoch(created));
        order.setUpdateTime(epoch(updated));
        order.setOrderType(0);
        order.setOrderMode(0);
        order.setErpShipStatus(0);
        order.setConfirmStatus(0);
        order.setItems(new ArrayList<>());
        return order;
    }

    private static int shopifyStatus(String fulfillment, String financial, String cancelledAt) {
        // 取消（含已付款取消、未付款取消）优先映射已取消(11)；取消本身不等于已退款，退款由 refunds 明细独立同步
        if (StringUtils.hasText(cancelledAt)) return 11;
        if ("REFUNDED".equals(financial)) return 12;
        if ("FULFILLED".equals(fulfillment)) return 2;
        if ("PARTIALLY_FULFILLED".equals(fulfillment)) return 101;
        if ("PENDING".equals(financial)) return 21;
        // VOIDED 仅为支付授权作废，官方明确区别于退款与订单取消：未设置 cancelledAt 时不映射 12 也不误判 11
        return 1;
    }

    private static int amazonStatus(String status) {
        if (status == null) return 1;
        String normalized = status.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case "PENDING", "PENDINGAVAILABILITY", "PENDING_AVAILABILITY" -> 21;
            case "UNSHIPPED" -> 1;
            case "PARTIALLYSHIPPED", "PARTIALLY_SHIPPED" -> 101;
            case "SHIPPED" -> 2;
            case "CANCELED", "CANCELLED", "UNFULFILLABLE" -> 11;
            case "INVOICEUNCONFIRMED", "INVOICE_UNCONFIRMED" -> 3;
            default -> 1;
        };
    }

    private static void validateTimeRange(boolean isShopify, String startIso, String endIso) {
        Instant start = parseIsoInstant(startIso);
        if (endIso == null) return;
        Instant end = parseIsoInstant(endIso);
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("endTime(" + endIso + ") 不能早于 startTime(" + startIso + ")");
        }
        if (!isShopify && end.isAfter(Instant.now().minusSeconds(120))) {
            throw new IllegalArgumentException("Amazon lastUpdatedBefore(endTime) 必须至少早于当前时间 2 分钟（官方数据可见性约束），当前 endTime=" + endIso);
        }
    }

    private static Instant parseIsoInstant(String iso) {
        if (!StringUtils.hasText(iso)) throw new IllegalArgumentException("startTime 不能为空");
        String text = iso.trim();
        try {
            return Instant.parse(text);
        } catch (Exception ignored) {
            try {
                return OffsetDateTime.parse(text).toInstant();
            } catch (Exception ex) {
                throw new IllegalArgumentException("时间格式非法，需 ISO-8601 格式(如 2024-12-25 或 2024-12-25T00:00:00Z)：" + iso);
            }
        }
    }

    /**
     * 拉全所有分页后再统一落库：任一页异常、游标缺失/重复、返回结构不可识别均抛出“分页中断”异常，
     * 保证不会把前半截订单当作全量同步成功写入。
     */
    private List<JSONObject> fetchAllOrders(OShop shop, boolean isShopify, String startIso, String endIso) {
        return isShopify ? fetchAllShopifyOrders(shop, startIso, endIso) : fetchAllAmazonOrders(shop, startIso, endIso);
    }

    private List<JSONObject> fetchAllShopifyOrders(OShop shop, String startIso, String endIso) {
        List<JSONObject> all = new ArrayList<>();
        Set<String> seenCursors = new HashSet<>();
        String cursor = null;
        int pageNo = 0;
        ShopifyAdminClient client = shopify(shop);
        while (true) {
            pageNo++;
            if (pageNo > 10000) {
                throw new IllegalStateException("分页中断：Shopify 分页页数超过安全上限(10000页)，已拉取" + all.size() + "单但未完成全量同步，本次未写入半截结果");
            }
            JSONObject payload;
            try {
                payload = client.orders(startIso, endIso, cursor, 100);
            } catch (Exception ex) {
                throw new IllegalStateException("分页中断：Shopify 第 " + pageNo + " 页拉取失败（已拉取" + all.size()
                        + "单但未完成全量同步，本次未写入半截结果）：" + safeMsg(ex), ex);
            }
            JSONObject connection = dig(payload, "data", "orders");
            JSONArray edgeArr = connection != null ? connection.getJSONArray("edges") : null;
            if (edgeArr == null) {
                throw new IllegalStateException("分页中断：Shopify 第 " + pageNo + " 页响应缺少 data.orders.edges，结构不可识别（非全量结果，未写入任何订单）");
            }
            for (int i = 0; i < edgeArr.size(); i++) {
                JSONObject node = dig(edgeArr.getJSONObject(i), "node");
                if (node == null) throw new IllegalStateException("分页中断：Shopify 订单节点缺失");
                completeShopifyOrder(client, node);
                all.add(node);
            }
            JSONObject pageInfo = connection.getJSONObject("pageInfo");
            if (!pageHasNext(pageInfo)) {
                return all;
            }
            String nextCursor = pageInfo.get("endCursor") instanceof String value ? value : null;
            if (!StringUtils.hasText(nextCursor) || seenCursors.contains(nextCursor) || nextCursor.equals(cursor)) {
                throw new IllegalStateException("分页中断：Shopify 第 " + pageNo + " 页游标异常(hasNextPage=true 但 endCursor 为空或重复: "
                        + nextCursor + ")，已拉取" + all.size() + "单但未完成全量同步，本次未写入半截结果");
            }
            seenCursors.add(nextCursor);
            cursor = nextCursor;
        }
    }

    private List<JSONObject> fetchAllAmazonOrders(OShop shop, String startIso, String endIso) {
        List<JSONObject> all = new ArrayList<>();
        Set<String> seenTokens = new HashSet<>();
        String token = null;
        int pageNo = 0;
        AmazonSpApiClient client = amazon(shop);
        String mp = marketplace(shop);
        while (true) {
            pageNo++;
            if (pageNo > 10000) {
                throw new IllegalStateException("分页中断：Amazon 分页页数超过安全上限(10000页)，已拉取" + all.size() + "单但未完成全量同步，本次未写入半截结果");
            }
            JSONObject payload;
            try {
                payload = client.searchOrders(mp, startIso, endIso, token, 50);
            } catch (Exception ex) {
                throw new IllegalStateException("分页中断：Amazon 第 " + pageNo + " 页拉取失败（已拉取" + all.size()
                        + "单但未完成全量同步，本次未写入半截结果）：" + safeMsg(ex), ex);
            }
            JSONObject innerPayload = payload != null ? payload.getJSONObject("payload") : null;
            if (payload == null || (payload.getJSONArray("orders") == null
                    && payload.getJSONArray("Orders") == null
                    && (innerPayload == null || innerPayload.getJSONArray("Orders") == null))) {
                throw new IllegalStateException("分页中断：Amazon searchOrders 第 " + pageNo + " 页响应缺少 orders 数组，结构不可识别（非全量结果，未写入任何订单）");
            }
            all.addAll(amazonOrders(payload));
            String nextToken = amazonNextToken(payload);
            if (!StringUtils.hasText(nextToken)) return all;
            if (seenTokens.contains(nextToken) || nextToken.equals(token)) {
                throw new IllegalStateException("分页中断：Amazon 第 " + pageNo + " 页返回重复 pagination.nextToken(" + nextToken
                        + ")，已拉取" + all.size() + "单但未完成全量同步，本次未写入半截结果");
            }
            seenTokens.add(nextToken);
            token = nextToken;
        }
    }

    private static String amazonNextToken(JSONObject payload) {
        if (payload == null) return null;
        JSONObject pagination = payload.getJSONObject("pagination");
        if (pagination != null && StringUtils.hasText(pagination.getString("nextToken"))) {
            return pagination.getString("nextToken");
        }
        JSONObject inner = dig(payload, "payload", "pagination");
        if (inner != null && StringUtils.hasText(inner.getString("nextToken"))) {
            return inner.getString("nextToken");
        }
        String legacy = payload.getString("NextToken");
        if (StringUtils.hasText(legacy)) return legacy;
        JSONObject legacyPayload = payload.getJSONObject("payload");
        return legacyPayload != null ? legacyPayload.getString("NextToken") : null;
    }

    private static String safeMsg(Throwable ex) {
        if (ex == null) return "未知异常";
        return ex.getMessage() != null && !ex.getMessage().isBlank() ? ex.getMessage() : ex.toString();
    }

    private static List<JSONObject> edges(JSONObject payload, String field) {
        List<JSONObject> list = new ArrayList<>();
        JSONObject data = payload == null ? null : payload.getJSONObject("data");
        JSONObject connection = data == null ? null : data.getJSONObject(field);
        JSONArray edges = connection == null ? null : connection.getJSONArray("edges");
        if (edges == null) return list;
        for (int i = 0; i < edges.size(); i++) {
            JSONObject node = edges.getJSONObject(i).getJSONObject("node");
            if (node != null) list.add(node);
        }
        return list;
    }

    private static List<JSONObject> amazonOrders(JSONObject payload) {
        List<JSONObject> found = new ArrayList<>();
        if (payload == null) return found;
        // v2026-01-01 searchOrders 官方响应：{"orders":[...], "pagination":{...}}
        JSONArray v2026Orders = payload.getJSONArray("orders");
        if (v2026Orders != null) {
            for (int i = 0; i < v2026Orders.size(); i++) {
                JSONObject item = v2026Orders.getJSONObject(i);
                if (item != null) found.add(item);
            }
            return found;
        }
        // v2026-01-01 getOrder 官方响应：{"order": {...}}
        JSONObject single = payload.getJSONObject("order");
        if (single != null) {
            found.add(single);
            return found;
        }
        // 兼容 v0 Orders 数组或直接 Order 对象
        JSONArray legacy = payload.getJSONArray("Orders");
        if (legacy == null && payload.getJSONObject("payload") != null) {
            legacy = payload.getJSONObject("payload").getJSONArray("Orders");
        }
        if (legacy != null) {
            for (int i = 0; i < legacy.size(); i++) {
                JSONObject item = legacy.getJSONObject(i);
                if (item != null) found.add(item);
            }
            return found;
        }
        collectOrders(payload, found);
        return found;
    }

    private static List<JSONObject> listings(JSONObject payload) {
        List<JSONObject> found = new ArrayList<>();
        JSONArray items = payload == null ? null : payload.getJSONArray("items");
        if (items == null && payload != null && payload.getJSONObject("payload") != null) {
            items = payload.getJSONObject("payload").getJSONArray("items");
        }
        if (items == null) return found;
        for (int i = 0; i < items.size(); i++) found.add(items.getJSONObject(i));
        return found;
    }

    private static void collectOrders(Object node, List<JSONObject> found) {
        if (node instanceof JSONObject object) {
            if (StringUtils.hasText(firstText(object, "AmazonOrderId", "amazonOrderId", "orderId"))) {
                found.add(object);
                return;
            }
            for (String key : object.keySet()) collectOrders(object.get(key), found);
        } else if (node instanceof JSONArray array) {
            for (int i = 0; i < array.size(); i++) collectOrders(array.get(i), found);
        }
    }

    private AmazonSpApiClient amazon(OShop shop) {
        return new AmazonSpApiClient(shop.getApiRequestUrl(), shop.getAppKey(), shop.getAppSecret(), shop.getRefreshToken());
    }

    private ShopifyAdminClient shopify(OShop shop) {
        String version = StringUtils.hasText(shop.getApiRequestUrl()) && shop.getApiRequestUrl().matches("20\\d{2}-(01|04|07|10)")
                ? shop.getApiRequestUrl() : ShopifyAdminClient.DEFAULT_API_VERSION;
        return new ShopifyAdminClient(shop.getUrl(), shop.getAccessToken(), version);
    }

    private static String marketplace(OShop shop) {
        return require(shop.getSellerNum(), "Amazon marketplaceId（保存到 sellerNum）");
    }

    private static String require(String value, String name) {
        if (!StringUtils.hasText(value)) throw new IllegalArgumentException(name + "不能为空");
        return value.trim();
    }

    private static String toIso(String day) {
        if (!StringUtils.hasText(day)) return Instant.now().minusSeconds(86400).toString();
        return day.length() == 10 ? day + "T00:00:00Z" : day;
    }

    private static Long epoch(String text) {
        if (!StringUtils.hasText(text)) return null;
        try {
            return OffsetDateTime.parse(text).toEpochSecond();
        } catch (Exception ignored) {
            try {
                return LocalDateTime.parse(text.replace(" ", "T")).atZone(ZoneId.of("Asia/Shanghai")).toEpochSecond();
            } catch (Exception ignoredAgain) {
                return null;
            }
        }
    }

    private static Integer fen(String amount) {
        if (!StringUtils.hasText(amount)) return 0;
        return new BigDecimal(amount).movePointRight(2).intValue();
    }

    private static String gidTail(String gid) {
        if (!StringUtils.hasText(gid)) return null;
        int slash = gid.lastIndexOf('/');
        return slash >= 0 ? gid.substring(slash + 1) : gid;
    }

    private static JSONObject dig(JSONObject node, String... path) {
        JSONObject current = node;
        for (String key : path) {
            if (current == null) return null;
            current = current.getJSONObject(key);
        }
        return current;
    }

    private static String digString(JSONObject node, String objectKey, String field) {
        JSONObject child = node.getJSONObject(objectKey);
        return child == null ? null : child.getString(field);
    }

    private static String firstText(JSONObject node, String... keys) {
        if (node == null) return null;
        for (String key : keys) {
            String value = node.getString(key);
            if (StringUtils.hasText(value)) return value;
        }
        return null;
    }

    /** ResultVo.success(data) 默认把 msg 置为 SUCCESS；下游 MQ 通知与前端提示读取 msg，需显式写入可读摘要。 */
    private static ResultVo<String> ok(String message) {
        ResultVo<String> r = ResultVo.success(message);
        r.setMsg(message);
        return r;
    }

    private ResultVo<String> fail(OShop shop, String type, String message, long begin) {
        log(shop, type, "{}", "error:" + message, begin);
        return ResultVo.error(message);
    }

    private void log(OShop shop, String type, String params, String result, long begin) {
        try {
            OShopPullLogs row = new OShopPullLogs();
            row.setShopId(shop.getId());
            row.setShopType(shop.getType());
            row.setPullType(type);
            row.setPullParams(params);
            row.setPullResult(result);
            row.setPullWay("manual");
            row.setDuration(System.currentTimeMillis() - begin);
            pullLogsService.save(row);
        } catch (Exception ex) {
            log.warn("写入拉取日志失败: {}", ex.getMessage());
        }
    }
}
