package com.aierp.open.shopify;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONWriter;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** Shopify GraphQL Admin API client. */
public class ShopifyAdminClient {
    public static final String DEFAULT_API_VERSION = "2026-07";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final OkHttpClient HTTP = new OkHttpClient();
    private static final Pattern SHOP_DOMAIN = Pattern.compile("^[a-z0-9][a-z0-9-]*\\.myshopify\\.com$");
    private static final Pattern API_VERSION = Pattern.compile("^20\\d{2}-(01|04|07|10)$");

    private final String shopDomain;
    private final String accessToken;
    private final String apiVersion;

    public ShopifyAdminClient(String shopDomain, String accessToken, String apiVersion) {
        this.shopDomain = normalizeShopDomain(shopDomain);
        if (accessToken == null || accessToken.isBlank()) throw new IllegalArgumentException("Shopify accessToken不能为空");
        this.accessToken = accessToken.trim();
        this.apiVersion = apiVersion == null || apiVersion.isBlank() ? DEFAULT_API_VERSION : apiVersion.trim();
        if (!API_VERSION.matcher(this.apiVersion).matches()) throw new IllegalArgumentException("Shopify API版本格式错误");
    }

    public JSONObject shop() throws IOException {
        return graphql("query Shop { shop { id name myshopifyDomain currencyCode } }", new JSONObject());
    }

    public enum OrderConnection {
        ITEMS("Order", "lineItems", "id name title sku quantity originalUnitPriceSet{shopMoney{amount currencyCode}} "
                + "variant{id sku image{url}} product{id}"),
        REFUND_ITEMS("Refund", "refundLineItems", "id quantity restocked priceSet{shopMoney{amount currencyCode}} "
                + "subtotalSet{shopMoney{amount currencyCode}} totalTaxSet{shopMoney{amount currencyCode}} "
                + "lineItem{id sku variant{id sku}}"),
        TRANSACTIONS("Refund", "transactions", "id kind status amountSet{shopMoney{amount currencyCode}}");

        private final String type;
        public final String field;
        private final String fields;

        OrderConnection(String type, String field, String fields) {
            this.type = type;
            this.field = field;
            this.fields = fields;
        }

        private String selection(boolean next) {
            return field + "(first:250" + (next ? ",after:$after" : "") + "){nodes{" + fields
                    + "} pageInfo{hasNextPage endCursor}}";
        }
    }

    public JSONObject nextOrderPage(OrderConnection connection, String ownerId, String cursor) throws IOException {
        String id = gid(connection.type, ownerId);
        String query = "query OrderPage($id:ID!,$after:String!){node(id:$id){id ... on " + connection.type
                + "{" + connection.selection(true) + "}}}";
        JSONObject response = graphql(query, JSONObject.of("id", id, "after", cursor));
        JSONObject data = response == null ? null : response.getJSONObject("data");
        JSONObject node = data == null ? null : data.getJSONObject("node");
        if (node == null || !id.equals(node.getString("id"))) {
            throw new IOException("Shopify " + connection.field + " 分页对象缺失或 ID 不匹配");
        }
        return node.getJSONObject(connection.field);
    }

    /**
     * Shopify Admin GraphQL 2026-07 官方字段结构（已逐字段核对 shopify.dev 2026-07 schema）：
     * - Order.refunds 返回普通列表 [Refund!]!（支持 first 截断，但没有 edges/nodes），退款行与退款交易才是 Connection；
     * - 官方明确 Refund 对象存在不代表资金已退回，必须查询 Refund.transactions 的 kind/status/amountSet。
     */
    private static final String ORDER_FIELDS =
            "id name createdAt updatedAt cancelledAt displayFinancialStatus displayFulfillmentStatus email currencyCode "
                    + "totalPriceSet{shopMoney{amount currencyCode}} subtotalPriceSet{shopMoney{amount currencyCode}} "
                    + "totalShippingPriceSet{shopMoney{amount currencyCode}} "
                    + "shippingAddress{name phone address1 address2 city province provinceCode zip country countryCodeV2} "
                    + OrderConnection.ITEMS.selection(false)
                    + " refunds(first:250){id legacyResourceId createdAt processedAt updatedAt note "
                    + "totalRefundedSet{shopMoney{amount currencyCode}} "
                    + OrderConnection.REFUND_ITEMS.selection(false) + " "
                    + OrderConnection.TRANSACTIONS.selection(false) + "}";

    public JSONObject orders(String updatedAt, String cursor, Integer first) throws IOException {
        return orders(updatedAt, null, cursor, first);
    }

    public JSONObject orders(String updatedAt, String updatedBefore, String cursor, Integer first) throws IOException {
        String query = "query Orders($first:Int!,$after:String,$query:String){orders(first:$first,after:$after,query:$query,sortKey:UPDATED_AT){"
                + "edges{cursor node{" + ORDER_FIELDS + "}} pageInfo{hasNextPage endCursor}}}";
        String filter = null;
        if (updatedAt != null && !updatedAt.isBlank()) {
            filter = "updated_at:>='" + updatedAt.trim() + "'";
            if (updatedBefore != null && !updatedBefore.isBlank()) {
                filter = filter + " updated_at:<='" + updatedBefore.trim() + "'";
            }
        } else if (updatedBefore != null && !updatedBefore.isBlank()) {
            filter = "updated_at:<='" + updatedBefore.trim() + "'";
        }
        JSONObject vars = new JSONObject();
        vars.put("first", first == null ? 50 : Math.min(Math.max(first, 1), 250));
        vars.put("after", blankToNull(cursor));
        vars.put("query", filter);
        return graphql(query, vars);
    }

    /** 按订单 ID（数字尾号或完整 GID）精确查询单个订单；不存在时返回 null。 */
    public JSONObject order(String orderId) throws IOException {
        if (orderId == null || orderId.isBlank()) throw new IllegalArgumentException("orderId不能为空");
        String query = "query OrderById($id:ID!){order(id:$id){" + ORDER_FIELDS + "}}";
        JSONObject vars = new JSONObject();
        vars.put("id", gid("Order", orderId.trim()));
        JSONObject response = graphql(query, vars);
        JSONObject data = response == null ? null : response.getJSONObject("data");
        return data == null ? null : data.getJSONObject("order");
    }

    public JSONObject products(String cursor, Integer first) throws IOException {
        String query = "query Products($first:Int!,$after:String){products(first:$first,after:$after,sortKey:UPDATED_AT){edges{cursor node{id title handle status createdAt updatedAt featuredMedia{preview{image{url}}} variants(first:100){nodes{id title sku barcode price inventoryQuantity inventoryItem{id}}}}}pageInfo{hasNextPage endCursor}}}";
        JSONObject vars = new JSONObject();
        vars.put("first", first == null ? 50 : Math.min(Math.max(first, 1), 100));
        vars.put("after", blankToNull(cursor));
        return graphql(query, vars);
    }

    public JSONObject setInventory(String inventoryItemId, String locationId, int quantity,
                                   Integer compareQuantity, String referenceUri) throws IOException {
        String mutation = "mutation InventorySet($input:InventorySetQuantitiesInput!,$key:String!){inventorySetQuantities(input:$input) @idempotent(key:$key){inventoryAdjustmentGroup{createdAt reason referenceDocumentUri changes{name delta}} userErrors{field message code}}}";
        JSONObject level = new JSONObject();
        level.put("inventoryItemId", gid("InventoryItem", inventoryItemId));
        level.put("locationId", gid("Location", locationId));
        level.put("quantity", Math.max(quantity, 0));
        JSONObject input = new JSONObject();
        input.put("name", "available");
        input.put("reason", "correction");
        input.put("referenceDocumentUri", referenceUri == null || referenceUri.isBlank()
                ? "aierp://inventory-sync/" + UUID.randomUUID() : referenceUri);
        // 2026-07 起官方要求每个 quantity 必须带 changeFromQuantity（显式 null 表示跳过 CAS），取代 compareQuantity/ignoreCompareQuantity
        if (apiVersion.compareTo("2026-07") >= 0) {
            level.put("changeFromQuantity", compareQuantity);
        } else {
            if (compareQuantity != null) level.put("compareQuantity", compareQuantity);
            input.put("ignoreCompareQuantity", compareQuantity == null);
        }
        input.put("quantities", JSONArray.of(level));
        JSONObject vars = new JSONObject();
        vars.put("input", input);
        vars.put("key", UUID.randomUUID().toString());
        JSONObject json = graphql(mutation, vars);
        ensureNoUserErrors("Shopify 库存更新", resultNode(json, "inventorySetQuantities"), false);
        return json;
    }

    public JSONObject fulfillmentOrders(String orderId) throws IOException {
        String query = "query FulfillmentOrders($id:ID!){order(id:$id){id fulfillmentOrders(first:50){nodes{id status lineItems(first:100){nodes{id remainingQuantity}}}}}}";
        return graphql(query, JSONObject.of("id", gid("Order", orderId)));
    }

    public JSONObject createFulfillment(String fulfillmentOrderId, String company, String trackingNumber,
                                        String trackingUrl, boolean notifyCustomer) throws IOException {
        String mutation = "mutation Fulfill($fulfillment:FulfillmentInput!){fulfillmentCreate(fulfillment:$fulfillment){fulfillment{id status trackingInfo{company number url}} userErrors{field message}}}";
        JSONObject tracking = new JSONObject();
        tracking.put("company", company);
        tracking.put("number", trackingNumber);
        if (trackingUrl != null && !trackingUrl.isBlank()) tracking.put("url", trackingUrl);
        JSONObject byOrder = new JSONObject();
        byOrder.put("fulfillmentOrderId", gid("FulfillmentOrder", fulfillmentOrderId));
        JSONObject input = new JSONObject();
        input.put("lineItemsByFulfillmentOrder", JSONArray.of(byOrder));
        input.put("notifyCustomer", notifyCustomer);
        input.put("trackingInfo", tracking);
        JSONObject json = graphql(mutation, JSONObject.of("fulfillment", input));
        ensureNoUserErrors("Shopify 创建履约", resultNode(json, "fulfillmentCreate"), true);
        return json;
    }

    static String buildRequestBodyJson(String query, JSONObject variables) {
        JSONObject payload = new JSONObject();
        payload.put("query", query);
        payload.put("variables", variables == null ? new JSONObject() : variables);
        // GraphQL 变量与 changeFromQuantity 等字段允许显式 JSON null，默认省略 null 会导致必填键缺失
        return payload.toJSONString(JSONWriter.Feature.WriteMapNullValue);
    }

    private static JSONObject resultNode(JSONObject envelope, String field) {
        JSONObject data = envelope == null ? null : envelope.getJSONObject("data");
        return data == null ? null : data.getJSONObject(field);
    }

    private static void ensureNoUserErrors(String label, JSONObject result, boolean requireFulfillment) throws IOException {
        if (result == null) {
            throw new IOException(label + "失败: Shopify 响应缺少对应的结果对象");
        }
        JSONArray userErrors = result.getJSONArray("userErrors");
        if (userErrors != null && !userErrors.isEmpty()) {
            StringBuilder detail = new StringBuilder();
            int limit = Math.min(userErrors.size(), 3);
            for (int i = 0; i < limit; i++) {
                JSONObject ue = userErrors.getJSONObject(i);
                if (ue == null) continue;
                if (detail.length() > 0) detail.append("; ");
                String code = ue.getString("code");
                if (code != null && !code.isBlank()) detail.append('[').append(code).append("] ");
                detail.append(ue.getString("message"));
            }
            throw new IOException(label + "失败(userErrors): " + abbreviate(detail.toString()));
        }
        if (requireFulfillment && result.getJSONObject("fulfillment") == null) {
            throw new IOException(label + "失败: Shopify 未返回 fulfillment 对象");
        }
    }

    public JSONObject graphql(String query, JSONObject variables) throws IOException {
        HttpUrl url = HttpUrl.get("https://" + shopDomain + "/admin/api/" + apiVersion + "/graphql.json");
        Request request = new Request.Builder().url(url)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("X-Shopify-Access-Token", accessToken)
                .post(RequestBody.create(buildRequestBodyJson(query, variables), JSON)).build();
        try (Response response = HTTP.newCall(request).execute()) {
            String text = response.body() == null ? "" : response.body().string();
            if (!response.isSuccessful()) throw new IOException("Shopify HTTP " + response.code() + ": " + abbreviate(text));
            JSONObject json = text.isBlank() ? new JSONObject() : JSONObject.parseObject(text);
            if (json.getJSONArray("errors") != null && !json.getJSONArray("errors").isEmpty()) {
                throw new IOException("Shopify GraphQL: " + abbreviate(json.getJSONArray("errors").toJSONString()));
            }
            return json;
        }
    }

    private static String normalizeShopDomain(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Shopify店铺域名不能为空");
        String domain = value.trim().toLowerCase(Locale.ROOT)
                .replaceFirst("^https?://", "").replaceAll("/.*$", "");
        if (!SHOP_DOMAIN.matcher(domain).matches()) throw new IllegalArgumentException("Shopify域名必须为 *.myshopify.com");
        return domain;
    }

    private static String gid(String type, String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(type + " ID不能为空");
        return value.startsWith("gid://shopify/") ? value : "gid://shopify/" + type + "/" + value;
    }

    private static Object blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String abbreviate(String value) {
        if (value == null) return "";
        return value.length() <= 800 ? value : value.substring(0, 800) + "...";
    }
}
