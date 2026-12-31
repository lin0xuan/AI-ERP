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
import com.aierp.open.amazon.AmazonSpApiClient;
import com.aierp.open.shopify.ShopifyAdminClient;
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
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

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
        try {
            JSONObject payload = shop.getType() == EnumShopType.SHOPIFY.getIndex()
                    ? shopify(shop).orders(toIso(startTime), null, 50)
                    : amazon(shop).searchOrders(marketplace(shop), toIso(startTime), null, 50);
            List<JSONObject> orders = shop.getType() == EnumShopType.SHOPIFY.getIndex()
                    ? shopifyOrders(payload) : amazonOrders(payload);
            if (orders.isEmpty()) {
                return fail(shop, "ORDER", "平台没有返回可识别的订单，未写入。请先用跨境连通性检查核对凭证和站点。", begin);
            }
            int ins = 0;
            int upd = 0;
            int fail = 0;
            String firstErr = null;
            for (JSONObject node : orders) {
                try {
                    ShopOrder order = shop.getType() == EnumShopType.SHOPIFY.getIndex()
                            ? shopifyOrder(node) : amazonOrder(node);
                    if (!StringUtils.hasText(order.getOrderId())) {
                        fail++;
                        if (firstErr == null) firstErr = "平台返回缺少订单号";
                        continue;
                    }
                    var saved = shopOrderService.saveOrder(shop.getId(), shop.getMerchantId(), shop.getType(), order);
                    boolean saveOk = saved != null && saved.getData() != null && saved.getData() > 0
                            && (saved.getCode() == 0 || saved.getCode() == 1800);
                    if (!saveOk) {
                        fail++;
                        if (firstErr == null) firstErr = "订单保存失败:" + (saved == null ? "无响应" : saved.getMsg());
                        continue;
                    }
                    var sync = shopSyncService.syncOrder(saved.getData());
                    if (sync == null || sync.getCode() != 0) {
                        fail++;
                        if (firstErr == null) firstErr = "订单汇聚ERP失败(id=" + saved.getData() + "):" + (sync == null ? "无响应" : sync.getMsg());
                        continue;
                    }
                    if (saved.getCode() == 0) ins++; else upd++;
                    if (isRefunded(node, shop.getType())) {
                        ShopRefund rfObj = refundOf(shop, order);
                        var rr = shopRefundService.saveRefund(shop.getId(), rfObj);
                        if (rr == null || rr.getCode() != 0 || rr.getData() == null) {
                            fail++;
                            if (firstErr == null) firstErr = "退款保存失败:" + (rr == null ? "无响应" : rr.getMsg());
                            continue;
                        }
                        var rsync = shopSyncService.syncRefund(rr.getData());
                        if (rsync == null || rsync.getCode() != 0) {
                            fail++;
                            if (firstErr == null) firstErr = "退款汇聚ERP失败:" + (rsync == null ? "无响应" : rsync.getMsg());
                        }
                    }
                } catch (Exception ex) {
                    log.warn("跨境订单保存失败 shopId={}: {}", shop.getId(), ex.getMessage());
                    if (firstErr == null) firstErr = ex.getMessage();
                    fail++;
                }
            }
            if (fail > 0) {
                return fail(shop, "ORDER", "跨境订单同步存在失败：新增" + ins + "，更新" + upd + "，失败" + fail
                        + (firstErr != null ? "；示例原因：" + firstErr : ""), begin);
            }
            log(shop, "ORDER", "{start:" + startTime + "}", "{ins:" + ins + ",upd:" + upd + ",fail:0}", begin);
            return ResultVo.success("成功，新增" + ins + "，更新" + upd + "，失败0");
        } catch (Exception ex) {
            return fail(shop, "ORDER", ex.getMessage(), begin);
        }
    }

    public ResultVo<String> pullOrderDetail(OShop shop, String orderId, long begin) {
        try {
            if (shop.getType() == EnumShopType.SHOPIFY.getIndex()) {
                return pullOrders(shop, LocalDateTime.now().minusDays(7).toLocalDate().toString(), null, begin);
            }
            JSONObject payload = amazon(shop).getOrder(orderId);
            JSONObject node = firstObject(payload);
            if (node == null) return fail(shop, "ORDER", "没有找到订单 " + orderId, begin);
            ShopOrder order = amazonOrder(node);
            order.setOrderId(orderId);
            var saved = shopOrderService.saveOrder(shop.getId(), shop.getMerchantId(), shop.getType(), order);
            boolean saveOk = saved != null && saved.getData() != null && saved.getData() > 0
                    && (saved.getCode() == 0 || saved.getCode() == 1800);
            if (!saveOk) {
                return fail(shop, "ORDER", "订单[" + orderId + "]保存失败:" + (saved == null ? "无响应" : saved.getMsg()), begin);
            }
            var sync = shopSyncService.syncOrder(saved.getData());
            if (sync == null || sync.getCode() != 0) {
                return fail(shop, "ORDER", "订单[" + orderId + "]汇聚ERP失败:" + (sync == null ? "无响应" : sync.getMsg()), begin);
            }
            log(shop, "ORDER", "{orderId:" + orderId + "}", "{}", begin);
            return ResultVo.success("订单[" + orderId + "]同步完成");
        } catch (Exception ex) {
            return fail(shop, "ORDER", ex.getMessage(), begin);
        }
    }

    public ResultVo<String> pullRefunds(OShop shop, long begin) {
        String start = LocalDateTime.now().minusDays(7).toLocalDate().toString();
        ResultVo<String> orders = pullOrders(shop, start, null, begin);
        if (orders.getCode() != 0) return orders;
        return ResultVo.success("已按近 7 天订单同步退款状态。" + orders.getMsg());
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
                    if (firstErr == null) firstErr = ex.getMessage();
                }
            }
            if (fail > 0) {
                return fail(shop, "GOODS", "商品同步存在失败：成功" + ok + "，失败" + fail
                        + (firstErr != null ? "；示例原因：" + firstErr : ""), begin);
            }
            log(shop, "GOODS", "{}", "{ok:" + ok + ",fail:0}", begin);
            return ResultVo.success("商品同步完成，成功" + ok + "，失败0");
        } catch (Exception ex) {
            return fail(shop, "GOODS", ex.getMessage(), begin);
        }
    }

    private ShopOrder shopifyOrder(JSONObject node) {
        ShopOrder order = baseOrder("SHOPIFY", gidTail(node.getString("id")), node.getString("createdAt"), node.getString("updatedAt"));
        order.setOrderStatus(shopifyStatus(node.getString("displayFulfillmentStatus"), node.getString("displayFinancialStatus")));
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
                ShopOrderItem item = new ShopOrderItem();
                item.setOrderId(order.getOrderId());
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

    private ShopRefund refundOf(OShop shop, ShopOrder order) {
        ShopRefund refund = new ShopRefund();
        refund.setShopId(shop.getId());
        refund.setMerchantId(shop.getMerchantId());
        refund.setShopType(shop.getType());
        String afterId = order.getOrderId() + "-refund";
        refund.setAfterId(afterId.length() > 50 ? afterId.substring(0, 50) : afterId);
        refund.setOrderId(order.getOrderId());
        refund.setStatus(4);
        refund.setType(11);
        refund.setRefundStatus(3);
        refund.setStatusCode("PLATFORM_REFUNDED");
        refund.setStatusName("平台订单退款");
        refund.setRefundPhase("AFTER_SALE");
        refund.setUserShipStatus(0);
        refund.setDisputeRefundStatus(0);
        int amt = order.getOrderAmount() != null ? order.getOrderAmount() : 0;
        refund.setOrderAmount(amt);
        refund.setRefundAmount(amt);
        refund.setCount(1);
        refund.setSellCount(1);
        if (order.getItems() != null && !order.getItems().isEmpty()) {
            ShopOrderItem first = order.getItems().get(0);
            if (first != null) {
                refund.setSubOrderId(first.getSubOrderId());
                refund.setSkuId(first.getSkuId());
                refund.setProductId(first.getProductId());
                if (first.getItemAmount() != null) refund.setOrderAmount(first.getItemAmount());
            }
        }
        refund.setPlatformType(order.getPlatformType());
        return refund;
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

    private static int shopifyStatus(String fulfillment, String financial) {
        if ("REFUNDED".equals(financial) || "VOIDED".equals(financial)) return 12;
        if ("FULFILLED".equals(fulfillment)) return 2;
        if ("PARTIALLY_FULFILLED".equals(fulfillment)) return 101;
        if ("PENDING".equals(financial)) return 21;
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

    private static boolean isRefunded(JSONObject node, Integer shopType) {
        if (shopType == EnumShopType.SHOPIFY.getIndex()) {
            String financial = node.getString("displayFinancialStatus");
            return "REFUNDED".equals(financial) || "PARTIALLY_REFUNDED".equals(financial);
        }
        String status = firstText(dig(node, "fulfillment"), "fulfillmentStatus");
        if (status == null) status = firstText(node, "OrderStatus", "orderStatus", "status");
        return "Canceled".equalsIgnoreCase(status) || "Cancelled".equalsIgnoreCase(status);
    }

    private static List<JSONObject> shopifyOrders(JSONObject payload) {
        return edges(payload, "orders");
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

    private static JSONObject firstObject(JSONObject payload) {
        List<JSONObject> orders = amazonOrders(payload);
        return orders.isEmpty() ? payload : orders.get(0);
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
