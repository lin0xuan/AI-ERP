package com.aierp.erp.serviceImpl;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 跨境拉单/商品解析与落库契约测试（BUG-118）。
 * 报文严格采用 amzn/selling-partner-api-models 官方 orders_2026-01-01.json / listingsItems_2021-08-01.json 结构，
 * 以及 Shopify Admin GraphQL 2026-07 orders/products 连接结构；通过 mockConstruction 拦截客户端实例化，全程零网络。
 */
class CrossBorderPullContractTest {

    private ShopOrderService shopOrderService;
    private ShopGoodsService shopGoodsService;
    private ShopRefundService shopRefundService;
    private ShopSyncService shopSyncService;
    private OShopPullLogsService pullLogsService;
    private CrossBorderPullService service;

    @BeforeEach
    void setUp() {
        shopOrderService = mock(ShopOrderService.class);
        shopGoodsService = mock(ShopGoodsService.class);
        shopRefundService = mock(ShopRefundService.class);
        shopSyncService = mock(ShopSyncService.class);
        pullLogsService = mock(OShopPullLogsService.class);
        service = new CrossBorderPullService(shopOrderService, shopGoodsService, shopRefundService, shopSyncService, pullLogsService);

        when(shopOrderService.saveOrder(any(), any(), any(), any(ShopOrder.class))).thenReturn(ResultVo.success(9001L));
        when(shopSyncService.syncOrder(any())).thenReturn(ResultVo.success(9001L));
        when(shopSyncService.syncRefund(any())).thenReturn(ResultVo.success(8001L));
        when(shopRefundService.saveRefund(any(), any(ShopRefund.class))).thenReturn(ResultVo.success(8001L));
        when(shopGoodsService.saveOrUpdateGoods(any(), any(), any(), any(ShopGoods.class))).thenReturn(ResultVo.success());
    }

    private static OShop amazonShop() {
        OShop shop = new OShop();
        shop.setId(77L);
        shop.setMerchantId(11L);
        shop.setType(EnumShopType.AMAZON.getIndex());
        shop.setSellerNum("ATVPDKIKX0DER");
        shop.setSellerId("A1SELLERXYZ");
        shop.setAppKey("amzn1.application-oa2-client.test");
        shop.setAppSecret("secret-placeholder");
        shop.setRefreshToken("Atzr|refresh-token-placeholder");
        shop.setApiRequestUrl("https://sellingpartnerapi-na.amazon.com");
        return shop;
    }

    private static OShop shopifyShop() {
        OShop shop = new OShop();
        shop.setId(88L);
        shop.setMerchantId(11L);
        shop.setType(EnumShopType.SHOPIFY.getIndex());
        shop.setUrl("preset-shop.myshopify.com");
        shop.setAccessToken("shpat_placeholder_token");
        shop.setApiRequestUrl("2026-07");
        return shop;
    }

    /** 严格对应官方 orders_2026-01-01.json 示例字段 */
    private static String orderJson(String orderId, String fulfillmentStatus) {
        return "{"
                + "\"orderId\":\"" + orderId + "\","
                + "\"createdTime\":\"2024-12-25T10:30:00Z\","
                + "\"lastUpdatedTime\":\"2024-12-25T14:45:00Z\","
                + "\"programs\":[\"PRIME\"],"
                + "\"salesChannel\":{\"channelName\":\"AMAZON\",\"marketplaceId\":\"ATVPDKIKX0DER\"},"
                + "\"buyer\":{\"buyerName\":\"Buyer Zhang\"},"
                + "\"recipient\":{\"deliveryAddress\":{"
                + "  \"name\":\"Receiver Chen\",\"phone\":\"555-123-4567\",\"addressLine1\":\"123 Main Street\",\"addressLine2\":\"Suite 456\","
                + "  \"city\":\"Seattle\",\"stateOrRegion\":\"WA\",\"postalCode\":\"98101\",\"countryCode\":\"US\"}},"
                + "\"proceeds\":{\"grandTotal\":{\"amount\":\"154.99\",\"currencyCode\":\"USD\"}},"
                + "\"fulfillment\":{\"fulfillmentStatus\":\"" + fulfillmentStatus + "\",\"fulfilledBy\":\"MERCHANT\"},"
                + "\"orderItems\":[{\"orderItemId\":\"12345678901234\",\"quantityOrdered\":2,"
                + "  \"product\":{\"asin\":\"B08N5WRWNW\",\"sellerSku\":\"AMZ-SKU-RED\",\"title\":\"Amazon Red Shoe\","
                + "    \"price\":{\"unitPrice\":{\"amount\":\"74.99\",\"currencyCode\":\"USD\"}}},"
                + "  \"proceeds\":{\"proceedsTotal\":{\"amount\":\"149.98\",\"currencyCode\":\"USD\"}}}]"
                + "}";
    }

    private static String searchOrdersEnvelope(String... orderEntries) {
        return "{\"orders\":[" + String.join(",", orderEntries) + "],\"lastUpdatedBefore\":\"2024-12-26T00:00:00Z\"}";
    }

    private static MockedConstruction<AmazonSpApiClient> mockAmazonSearch(String searchJson) {
        return Mockito.mockConstruction(AmazonSpApiClient.class, (mock, ctx) -> {
            try {
                when(mock.searchOrders(any(), any(), any(), any())).thenReturn(com.alibaba.fastjson2.JSONObject.parseObject(searchJson));
                when(mock.searchOrders(any(), any(), any(), any(), any())).thenReturn(com.alibaba.fastjson2.JSONObject.parseObject(searchJson));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private static MockedConstruction<AmazonSpApiClient> mockAmazonGetOrder(String getOrderJson) {
        return Mockito.mockConstruction(AmazonSpApiClient.class, (mock, ctx) -> {
            try {
                when(mock.getOrder(any())).thenReturn(com.alibaba.fastjson2.JSONObject.parseObject(getOrderJson));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    @Test
    void amazonV2026SearchOrdersParsedIntoCompleteShopOrder() {
        String json = searchOrdersEnvelope(orderJson("123-4567890-1234567", "SHIPPED"));
        try (MockedConstruction<AmazonSpApiClient> ignored = mockAmazonSearch(json)) {
            ResultVo<String> res = service.pullOrders(amazonShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
            assertEquals(0, res.getCode(), "Amazon v2026-01-01 返回的 orders 数组必须能被识别并成功落库，实际 msg=" + res.getMsg());

            ArgumentCaptor<ShopOrder> cap = ArgumentCaptor.forClass(ShopOrder.class);
            verify(shopOrderService).saveOrder(eq(77L), eq(11L), eq(EnumShopType.AMAZON.getIndex()), cap.capture());
            ShopOrder order = cap.getValue();
            assertEquals("123-4567890-1234567", order.getOrderId());
            assertEquals(Integer.valueOf(15499), order.getOrderAmount(), "金额必须取 proceeds.grandTotal.amount=154.99 转为分 15499");
            assertEquals(OffsetDateTime.parse("2024-12-25T10:30:00Z").toEpochSecond(), order.getOrderTime(), "下单时间取 createdTime");
            assertEquals(OffsetDateTime.parse("2024-12-25T14:45:00Z").toEpochSecond(), order.getUpdateTime(), "更新时间取 lastUpdatedTime");
            assertEquals(Integer.valueOf(2), order.getOrderStatus(), "fulfillment.fulfillmentStatus=SHIPPED 映射为已发货 2");
            assertEquals("Receiver Chen", order.getReceiverName());
            assertEquals("555-123-4567", order.getReceiverPhone());
            assertEquals("WA", order.getProvince());
            assertEquals("Seattle", order.getCity());
            assertNotNull(order.getAddress());
            assertTrue(order.getAddress().contains("123 Main Street"), "收货详细地址必须包含 addressLine1");

            assertNotNull(order.getItems());
            assertEquals(1, order.getItems().size(), "orderItems 明细必须解析并随主单保存");
            ShopOrderItem item = order.getItems().get(0);
            assertEquals("123-4567890-1234567", item.getOrderId());
            assertEquals("12345678901234", item.getSubOrderId());
            assertEquals("B08N5WRWNW", item.getProductId());
            assertEquals("AMZ-SKU-RED", item.getSkuId());
            assertEquals("Amazon Red Shoe", item.getTitle());
            assertEquals(Integer.valueOf(2), item.getQuantity());
            assertEquals(Integer.valueOf(7499), item.getSalePrice(), "单价取 product.price.unitPrice.amount=74.99 转为分");
            assertEquals(Integer.valueOf(14998), item.getItemAmount(), "行总价取 proceeds.proceedsTotal.amount=149.98 转为分");
        }
    }

    @Test
    void amazonV2026GetOrderEnvelopeUnwrappedAndMapped() {
        String getOrderJson = "{\"order\":" + orderJson("111-2223333-4445555", "UNSHIPPED") + "}";
        try (MockedConstruction<AmazonSpApiClient> ignored = mockAmazonGetOrder(getOrderJson)) {
            ResultVo<String> res = service.pullOrderDetail(amazonShop(), "111-2223333-4445555", System.currentTimeMillis());
            assertEquals(0, res.getCode(), "getOrder 同步应成功，实际 msg=" + res.getMsg());

            ArgumentCaptor<ShopOrder> cap = ArgumentCaptor.forClass(ShopOrder.class);
            verify(shopOrderService).saveOrder(eq(77L), eq(11L), eq(EnumShopType.AMAZON.getIndex()), cap.capture());
            ShopOrder order = cap.getValue();
            assertEquals("111-2223333-4445555", order.getOrderId());
            assertEquals(Integer.valueOf(15499), order.getOrderAmount(), "官方 getOrder 响应包在 {\"order\":{...}} 中，必须解包到内层订单对象读取金额");
            assertEquals(OffsetDateTime.parse("2024-12-25T10:30:00Z").toEpochSecond(), order.getOrderTime());
            assertEquals(Integer.valueOf(1), order.getOrderStatus(), "UNSHIPPED 映射为 1");
            assertEquals("Receiver Chen", order.getReceiverName());
            assertEquals(1, order.getItems() == null ? 0 : order.getItems().size(), "getOrder 内层明细同样要解析");
        }
    }

    @Test
    void amazonV2026StatusEnumMappingAndCancelledDoesNotFabricateRefund() {
        JSONObject paidCancel = JSONObject.parseObject(orderJson("O-CANCEL-PAID", "CANCELLED"));
        paidCancel.put("payment", parseJson("{"
                + "\"paymentExecutions\":[{\"paymentMethod\":\"CREDIT_CARD\",\"paymentAmount\":{\"amount\":\"154.99\",\"currencyCode\":\"USD\"}}],"
                + "\"paymentMethods\":[{\"type\":\"CREDIT_CARD\"}]}"));
        String json = searchOrdersEnvelope(
                orderJson("O-PEND-AVAIL", "PENDING_AVAILABILITY"),
                orderJson("O-PEND", "PENDING"),
                orderJson("O-UNSHIP", "UNSHIPPED"),
                orderJson("O-PART", "PARTIALLY_SHIPPED"),
                orderJson("O-SHIP", "SHIPPED"),
                orderJson("O-CANCEL", "CANCELLED"),
                paidCancel.toJSONString()
        );
        try (MockedConstruction<AmazonSpApiClient> ignored = mockAmazonSearch(json)) {
            ResultVo<String> res = service.pullOrders(amazonShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
            assertEquals(0, res.getCode(), "含官方大写枚举状态的订单应全部同步成功，实际 msg=" + res.getMsg());

            ArgumentCaptor<ShopOrder> cap = ArgumentCaptor.forClass(ShopOrder.class);
            verify(shopOrderService, times(7)).saveOrder(eq(77L), eq(11L), eq(EnumShopType.AMAZON.getIndex()), cap.capture());
            Map<String, Integer> statusMap = new HashMap<>();
            for (ShopOrder o : cap.getAllValues()) statusMap.put(o.getOrderId(), o.getOrderStatus());
            assertEquals(Integer.valueOf(21), statusMap.get("O-PEND-AVAIL"), "PENDING_AVAILABILITY -> 21");
            assertEquals(Integer.valueOf(21), statusMap.get("O-PEND"), "PENDING -> 21");
            assertEquals(Integer.valueOf(1), statusMap.get("O-UNSHIP"), "UNSHIPPED -> 1");
            assertEquals(Integer.valueOf(101), statusMap.get("O-PART"), "PARTIALLY_SHIPPED -> 101");
            assertEquals(Integer.valueOf(2), statusMap.get("O-SHIP"), "SHIPPED -> 2");
            assertEquals(Integer.valueOf(11), statusMap.get("O-CANCEL"), "CANCELLED -> 11");
            assertEquals(Integer.valueOf(11), statusMap.get("O-CANCEL-PAID"), "已付款后取消同样映射为订单取消 11，而非伪造退款完成");

            verify(shopRefundService, never()).saveRefund(any(), any(ShopRefund.class));
            verify(shopSyncService, never()).syncRefund(any());
        }
    }

    @Test
    void legacyV0OrderStructureStillSupported() {
        String legacy = "{\"payload\":{\"Orders\":[{\"AmazonOrderId\":\"112-1111111-2222222\",\"PurchaseDate\":\"2024-12-24T08:00:00Z\","
                + "\"LastUpdateDate\":\"2024-12-24T09:00:00Z\",\"OrderStatus\":\"Unshipped\",\"OrderTotal\":{\"Amount\":\"88.50\",\"CurrencyCode\":\"USD\"}}]}}";
        try (MockedConstruction<AmazonSpApiClient> ignored = mockAmazonSearch(legacy)) {
            ResultVo<String> res = service.pullOrders(amazonShop(), "2024-12-24", null, System.currentTimeMillis());
            assertEquals(0, res.getCode(), "旧版 v0 兼容路径不应因新增 v2026 支持而退化，实际 msg=" + res.getMsg());
            ArgumentCaptor<ShopOrder> cap = ArgumentCaptor.forClass(ShopOrder.class);
            verify(shopOrderService).saveOrder(eq(77L), eq(11L), any(), cap.capture());
            assertEquals(Integer.valueOf(8850), cap.getValue().getOrderAmount());
            assertEquals(Integer.valueOf(1), cap.getValue().getOrderStatus());
        }
    }

    private static MockedConstruction<ShopifyAdminClient> mockShopifyProducts(String json) {
        return Mockito.mockConstruction(ShopifyAdminClient.class, (mock, ctx) -> {
            try {
                when(mock.products(any(), any())).thenReturn(com.alibaba.fastjson2.JSONObject.parseObject(json));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private static String shopifyProductsFixture() {
        return "{\"data\":{\"products\":{\"edges\":[{\"node\":{\"id\":\"gid://shopify/Product/1001\",\"title\":\"Preset T-Shirt\",\"handle\":\"preset-tshirt\","
                + "\"variants\":{\"nodes\":[{\"id\":\"gid://shopify/ProductVariant/2001\",\"sku\":\"SKU-001\",\"title\":\"Black / M\",\"inventoryQuantity\":25}]}}}]}}}";
    }

    @Test
    void pullGoodsDoesNotReportSuccessWhenSaveReturnsErrorResultVo() {
        when(shopGoodsService.saveOrUpdateGoods(any(), any(), any(), any(ShopGoods.class)))
                .thenReturn(ResultVo.error("商品写入数据库失败: 唯一索引冲突"));
        try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyProducts(shopifyProductsFixture())) {
            ResultVo<String> res = service.pullGoods(shopifyShop(), System.currentTimeMillis());
            assertNotEquals(0, res.getCode(), "saveOrUpdateGoods 返回非 0 错误码时商品同步绝不能返回 code=0 成功（假成功）");
        }
    }

    @Test
    void pullGoodsDoesNotReportSuccessWhenEveryItemThrows() {
        when(shopGoodsService.saveOrUpdateGoods(any(), any(), any(), any(ShopGoods.class)))
                .thenThrow(new IllegalStateException("DB deadlock while saving goods"));
        try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyProducts(shopifyProductsFixture())) {
            ResultVo<String> res = service.pullGoods(shopifyShop(), System.currentTimeMillis());
            assertNotEquals(0, res.getCode(), "成功0失败1时商品同步绝不能返回 code=0 成功");
            assertTrue(res.getMsg() == null || res.getMsg().contains("失败") || res.getMsg().contains("deadlock"));
        }
    }

    @Test
    void pullGoodsStillSucceedsWhenAllSavesReturnSuccess() {
        try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyProducts(shopifyProductsFixture())) {
            ResultVo<String> res = service.pullGoods(shopifyShop(), System.currentTimeMillis());
            assertEquals(0, res.getCode(), "全部商品保存成功时应正常返回成功");
            ArgumentCaptor<ShopGoods> cap = ArgumentCaptor.forClass(ShopGoods.class);
            verify(shopGoodsService).saveOrUpdateGoods(eq(88L), eq(11L), eq(EnumShopType.SHOPIFY.getIndex()), cap.capture());
            assertEquals("1001", cap.getValue().getProductId());
            assertEquals(1, cap.getValue().getSkuList().size());
        }
    }

    @Test
    void amazonGoodsBuildsSkuRowsFromOfficialListingsItemFields() {
        String listingsJson = "{\"numberOfResults\":1,\"items\":[{\"sku\":\"AMZ-SKU-RED\","
                + "\"summaries\":[{\"asin\":\"B08N5WRWNW\",\"itemName\":\"Amazon Red Shoe\",\"marketplaceId\":\"ATVPDKIKX0DER\"}],"
                + "\"fulfillmentAvailability\":[{\"fulfillmentChannelCode\":\"DEFAULT\",\"quantity\":37}]}]}";
        try (MockedConstruction<AmazonSpApiClient> ignored = Mockito.mockConstruction(AmazonSpApiClient.class, (mock, ctx) -> {
            try {
                when(mock.searchListings(any(), any(), any(), any())).thenReturn(com.alibaba.fastjson2.JSONObject.parseObject(listingsJson));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        })) {
            ResultVo<String> res = service.pullGoods(amazonShop(), System.currentTimeMillis());
            assertEquals(0, res.getCode(), "Amazon 商品同步应成功，实际 msg=" + res.getMsg());
            ArgumentCaptor<ShopGoods> cap = ArgumentCaptor.forClass(ShopGoods.class);
            verify(shopGoodsService).saveOrUpdateGoods(eq(77L), eq(11L), eq(EnumShopType.AMAZON.getIndex()), cap.capture());
            ShopGoods goods = cap.getValue();
            assertEquals("Amazon Red Shoe", goods.getTitle());
            assertNotNull(goods.getSkuList(), "Listings 商品必须生成对应 SKU 列表，否则 SKU 库存无法落库");
            assertEquals(1, goods.getSkuList().size());
            ShopGoodsSku sku = goods.getSkuList().get(0);
            assertEquals("AMZ-SKU-RED", sku.getSkuId());
            assertEquals(Integer.valueOf(37), sku.getStockNum(), "SKU 可售库存取 fulfillmentAvailability.quantity");
        }
    }

    // ==================== 评审问题复现：退款/取消/分页/endTime/零订单/pullOrderDetail ====================

    @Test
    void shopifyPartialRefundUsesRefundAmountAndLineAttributionNotOrderTotal() {
        List<JSONObject> lines = List.of(
                shopifyLine("501", "SKU-A", "300.00", 2),
                shopifyLine("502", "SKU-B", "200.00", 2)
        );
        List<JSONObject> refunds = List.of(shopifyRefund("9001", "100.00",
                List.of(shopifyRefundLine("7001", "502", "SKU-B", 1, "100.00", "0.00", true)),
                List.of(shopifyRefundTx("8001", "REFUND", "SUCCESS", "100.00"))));
        JSONObject node = shopifyOrderNode("555001", "1000.00", "PARTIALLY_REFUNDED", "UNFULFILLED", null, lines, refunds);

        try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, b, c, f) -> shopifyPage(pageInfo(false, null), node))) {
            ResultVo<String> res = service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
            assertEquals(0, res.getCode(), "含真实部分退款的 Shopify 订单应同步成功: " + res.getMsg());

            ArgumentCaptor<ShopOrder> orderCap = ArgumentCaptor.forClass(ShopOrder.class);
            verify(shopOrderService).saveOrder(eq(88L), eq(11L), eq(EnumShopType.SHOPIFY.getIndex()), orderCap.capture());
            ShopOrder savedOrder = orderCap.getValue();
            assertEquals(Integer.valueOf(100000), savedOrder.getOrderAmount(), "订单总额必须保持 1000 元(100000 分)不被部分退款覆盖");
            assertEquals(2, savedOrder.getItems().size());
            assertEquals("501", savedOrder.getItems().get(0).getSubOrderId(), "子单号应稳定映射 Shopify LineItem ID 以便行级退款对账");
            assertEquals("502", savedOrder.getItems().get(1).getSubOrderId());

            ArgumentCaptor<ShopRefund> refundCap = ArgumentCaptor.forClass(ShopRefund.class);
            verify(shopRefundService, times(1)).saveRefund(eq(88L), refundCap.capture());
            ShopRefund rf = refundCap.getValue();
            assertEquals(Integer.valueOf(10000), rf.getRefundAmount(), "部分退款 100 元必须记录 10000 分，绝不能用订单总额 1000 元");
            assertEquals(Integer.valueOf(40000), rf.getOrderAmount(), "行级退款的原订单金额必须取对应子单 B(400 元)，不能取首行 A");
            assertEquals("502", rf.getSubOrderId(), "退款必须归属实际发生退款的子单 B，不能固定取第一条明细");
            assertEquals("SKU-B", rf.getSkuId(), "退款 SKU 必须是子单 B 的 SKU");
            assertEquals(Integer.valueOf(1), rf.getCount(), "部分退款数量必须取退款明细 quantity");
            assertEquals(Integer.valueOf(4), rf.getStatus(), "SUCCESS 的 REFUND 交易才是退款成功(4)");
            assertEquals(Integer.valueOf(10), rf.getType(), "restocked=true 的退货应标为退货退款(10)");
            assertNotNull(rf.getAfterId());
            assertTrue(rf.getAfterId().length() <= 50, "afterId 不能超过库列长度 50");
            assertFalse(rf.getAfterId().equals(savedOrder.getOrderId() + "-refund") || rf.getAfterId().startsWith("555001-refund"),
                    "退款单号必须关联真实退款记录 ID，不能仅按订单号拼接导致多次退款互相覆盖");
            assertTrue(rf.getAfterId().contains("9001"), "afterId 应包含可识别的平台退款单 ID");
            verify(shopSyncService, times(1)).syncRefund(any());
        }
    }

    @Test
    void shopifyMultipleRefundsGetDistinctIdempotentAfterIdsIncludingLongIds() {
        List<JSONObject> lines = List.of(shopifyLine("501", "SKU-A", "100.00", 2));
        // 同一子单两次独立部分退款：60 元 + 40 元；且两笔退款 ID 前 40 位相同，专门检验长 ID 截断碰撞
        String prefix = "1000000000000000000000000000000000000000";
        List<JSONObject> refunds = List.of(
                shopifyRefund(prefix + "00001", "60.00",
                        List.of(shopifyRefundLine("7101", "501", "SKU-A", 1, "60.00", "0.00", false)),
                        List.of(shopifyRefundTx("8101", "REFUND", "SUCCESS", "60.00"))),
                shopifyRefund(prefix + "00099", "40.00",
                        List.of(shopifyRefundLine("7102", "501", "SKU-A", 1, "40.00", "0.00", false)),
                        List.of(shopifyRefundTx("8102", "REFUND", "SUCCESS", "40.00")))
        );
        JSONObject node = shopifyOrderNode("999888777666555444333222111000999888777666555", "1000.00", "PARTIALLY_REFUNDED", "UNFULFILLED", null, lines, refunds);

        try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, b, c, f) -> shopifyPage(pageInfo(false, null), node))) {
            long begin = System.currentTimeMillis();
            assertEquals(0, service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26", begin).getCode());
            assertEquals(0, service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26", begin).getCode(), "重复同步同一订单必须可幂等执行");

            ArgumentCaptor<ShopRefund> cap = ArgumentCaptor.forClass(ShopRefund.class);
            verify(shopRefundService, times(4)).saveRefund(eq(88L), cap.capture());
            List<ShopRefund> all = cap.getAllValues();

            Set<String> round1Ids = new HashSet<>();
            Set<String> round2Ids = new HashSet<>();
            int sum1 = 0;
            int sum2 = 0;
            for (int i = 0; i < all.size(); i++) {
                ShopRefund r = all.get(i);
                assertTrue(r.getAfterId() != null && r.getAfterId().length() <= 50, "afterId 长度必须 <= 50");
                assertEquals("501", r.getSubOrderId());
                assertEquals("SKU-A", r.getSkuId());
                assertEquals(Integer.valueOf(1), r.getCount());
                assertEquals(Integer.valueOf(4), r.getStatus());
                if (i < 2) {
                    round1Ids.add(r.getAfterId());
                    sum1 += r.getRefundAmount();
                } else {
                    round2Ids.add(r.getAfterId());
                    sum2 += r.getRefundAmount();
                }
            }
            assertEquals(2, round1Ids.size(), "同一订单的两次独立退款必须使用不同 afterId，即使长前缀截断后也不能碰撞");
            assertEquals(10000, sum1, "两次部分退款金额合计必须等于 100 元(10000 分)");
            assertEquals(10000, sum2);
            assertEquals(round1Ids, round2Ids, "重复拉取同一批退款必须生成完全一致的 afterId，不能每次产生新单号导致重复退款入账");
        }
    }

    @Test
    void shopifyRefundStatesRespectRefundTransactionsNotOrderLabel() {
        List<JSONObject> lines = List.of(shopifyLine("501", "SKU-A", "100.00", 10));
        List<JSONObject> refunds = List.of(
                shopifyRefund("9101", "50.00",
                        List.of(shopifyRefundLine("7201", "501", "SKU-A", 1, "50.00", "0.00", false)),
                        List.of(shopifyRefundTx("8201", "REFUND", "PENDING", "50.00"))),
                shopifyRefund("9102", "30.00",
                        List.of(shopifyRefundLine("7202", "501", "SKU-A", 1, "30.00", "0.00", false)),
                        List.of()),
                shopifyRefund("9103", "20.00",
                        List.of(shopifyRefundLine("7203", "501", "SKU-A", 1, "20.00", "0.00", false)),
                        List.of(shopifyRefundTx("8203", "REFUND", "FAILURE", "20.00"))),
                shopifyRefund("9104", "15.00",
                        List.of(shopifyRefundLine("7204", "501", "SKU-A", 1, "15.00", "0.00", false)),
                        List.of(shopifyRefundTx("8204", "SUGGESTED_REFUND", "SUCCESS", "15.00")))
        );
        JSONObject node = shopifyOrderNode("555004", "1000.00", "PARTIALLY_REFUNDED", "UNFULFILLED", null, lines, refunds);

        try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, b, c, f) -> shopifyPage(pageInfo(false, null), node))) {
            ResultVo<String> res = service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
            assertEquals(0, res.getCode(), "退款行以各自真实交易状态同步时应正常完成: " + res.getMsg());

            ArgumentCaptor<ShopRefund> cap = ArgumentCaptor.forClass(ShopRefund.class);
            verify(shopRefundService, times(4)).saveRefund(eq(88L), cap.capture());
            Map<String, ShopRefund> byRefundKey = new HashMap<>();
            for (ShopRefund r : cap.getAllValues()) {
                assertNotEquals(Integer.valueOf(4), r.getStatus(), "未发生 SUCCESS 的 REFUND 资金交易，绝不能标为退款成功(4)");
                assertEquals(Integer.valueOf(0), r.getRefundAmount(), "尚未有退款成功交易时实际已退金额应为 0，不能把预计退款额记成已退钱");
                for (String key : List.of("9101", "9102", "9103", "9104")) {
                    if (r.getAfterId().contains(key)) byRefundKey.put(key, r);
                }
            }
            assertEquals(4, byRefundKey.size(), "每笔退款记录都必须独立落库");
            assertEquals(Integer.valueOf(3), byRefundKey.get("9101").getStatus(), "交易 PENDING 对应退款中(3)");
            assertEquals(Integer.valueOf(2), byRefundKey.get("9102").getStatus(), "仅有 Refund 对象但无交易记录，官方明确不代表钱已退，只能记为处理中(2)");
            assertEquals(Integer.valueOf(2), byRefundKey.get("9103").getStatus(), "交易 FAILURE 记为未退款完成的处理中状态而非成功");
            assertEquals(Integer.valueOf(2), byRefundKey.get("9104").getStatus(), "SUGGESTED_REFUND 只是退款建议而非资金退回，不能当成已退款");
        }
    }

    @Test
    void shopifyFinancialStatusRefundedButRefundsMissingDoesNotFakeAmountOrReportSuccess() {
        JSONObject node = shopifyOrderNode("555005", "1000.00", "REFUNDED", "FULFILLED", null,
                List.of(shopifyLine("501", "SKU-A", "1000.00", 1)), List.of());
        try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, b, c, f) -> shopifyPage(pageInfo(false, null), node))) {
            ResultVo<String> res = service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
            assertNotEquals(0, res.getCode(), "平台标了 REFUNDED 但响应无退款明细时绝不能假报同步成功，也绝不能拿订单总额凑退款");
            assertTrue(res.getMsg() == null || res.getMsg().contains("退款"), "报错信息应指向退款明细缺失: " + res.getMsg());
            verify(shopRefundService, never()).saveRefund(any(), any(ShopRefund.class));
            verify(shopSyncService, never()).syncRefund(any());
        }
    }

    @Test
    void shopifyCancelledAndVoidedOrdersSyncCancelledOrNormalStatusWithoutFakeRefund() {
        List<JSONObject> lines = List.of(shopifyLine("501", "SKU-A", "100.00", 1));
        JSONObject cancelledPaid = shopifyOrderNode("333001", "100.00", "PAID", "UNFULFILLED", "2024-12-25T15:00:00Z", lines, List.of());
        JSONObject cancelledUnpaid = shopifyOrderNode("333002", "100.00", "PENDING", "UNFULFILLED", "2024-12-25T16:00:00Z", lines, List.of());
        JSONObject voidedAuth = shopifyOrderNode("333003", "100.00", "VOIDED", "UNFULFILLED", null, lines, List.of());

        try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, b, c, f) ->
                shopifyPage(pageInfo(false, null), cancelledPaid, cancelledUnpaid, voidedAuth))) {
            ResultVo<String> res = service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
            assertEquals(0, res.getCode(), "取消/作废授权订单本身应正常同步: " + res.getMsg());

            ArgumentCaptor<ShopOrder> cap = ArgumentCaptor.forClass(ShopOrder.class);
            verify(shopOrderService, times(3)).saveOrder(eq(88L), eq(11L), eq(EnumShopType.SHOPIFY.getIndex()), cap.capture());
            Map<String, Integer> statusMap = new HashMap<>();
            for (ShopOrder o : cap.getAllValues()) statusMap.put(o.getOrderId(), o.getOrderStatus());
            assertEquals(Integer.valueOf(11), statusMap.get("333001"), "有 cancelledAt 的已付款取消订单状态应为已取消(11)，而非退款中(12)");
            assertEquals(Integer.valueOf(11), statusMap.get("333002"), "有 cancelledAt 的未付款取消订单状态应为已取消(11)");
            assertNotEquals(Integer.valueOf(12), statusMap.get("333003"), "VOIDED 只是未捕获授权作废，官方明确区分于退款，不能映射成退款中(12)");
            assertNotEquals(Integer.valueOf(11), statusMap.get("333003"), "VOIDED 但订单未取消时不得仅凭支付状态当成已取消订单");

            verify(shopRefundService, never()).saveRefund(any(), any(ShopRefund.class));
            verify(shopSyncService, never()).syncRefund(any());
        }
    }

    @Test
    void shopifyOrderAdjustmentOrShippingRemainderDoesNotInflateLineQuantity() {
        List<JSONObject> lines = List.of(shopifyLine("501", "SKU-A", "100.00", 1));
        // 退商品 100 元 + 退运费 10 元：交易实退 110 元，refundLineItems 只含商品 100 元，差额 10 元必须作为订单级调整行保留
        List<JSONObject> refunds = List.of(shopifyRefund("9009", "110.00",
                List.of(shopifyRefundLine("7901", "501", "SKU-A", 1, "100.00", "0.00", false)),
                List.of(shopifyRefundTx("8901", "REFUND", "SUCCESS", "110.00"))));
        JSONObject node = shopifyOrderNode("555009", "110.00", "PARTIALLY_REFUNDED", "FULFILLED", null, lines, refunds);

        try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, b, c, f) -> shopifyPage(pageInfo(false, null), node))) {
            ResultVo<String> res = service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
            assertEquals(0, res.getCode(), "含运费退款的订单应同步成功: " + res.getMsg());

            ArgumentCaptor<ShopRefund> cap = ArgumentCaptor.forClass(ShopRefund.class);
            verify(shopRefundService, times(2)).saveRefund(eq(88L), cap.capture());
            List<ShopRefund> rows = cap.getAllValues();
            ShopRefund lineRow = null;
            ShopRefund adjRow = null;
            for (ShopRefund r : rows) {
                if ("501".equals(r.getSubOrderId())) lineRow = r; else adjRow = r;
            }
            assertNotNull(lineRow, "必须有一行归属子单 501 的商品退款行");
            assertNotNull(adjRow, "运费差额 10 元必须有一行独立的订单级调整行，不能摊丢也不能伪装成商品行");
            assertEquals(Integer.valueOf(10000), lineRow.getRefundAmount());
            assertEquals(Integer.valueOf(1), lineRow.getCount());

            assertNotEquals(lineRow.getAfterId(), adjRow.getAfterId(), "调整行与商品行的幂等单号必须不同");
            assertTrue(adjRow.getAfterId().length() <= 50);
            assertNotNull(adjRow.getSubOrderId());
            assertFalse(adjRow.getSubOrderId().isBlank());
            assertFalse("501".equals(adjRow.getSubOrderId()), "调整行子单标识不能指向商品子单 501");
            assertEquals(Integer.valueOf(1000), adjRow.getRefundAmount(), "运费调整行退款金额应为 10 元(1000 分)");
            assertEquals(Integer.valueOf(0), adjRow.getCount(), "非商品数量的运费/调整行数量必须显式为 0");
            assertEquals(Integer.valueOf(4), adjRow.getStatus());
            assertEquals(11000, lineRow.getRefundAmount() + adjRow.getRefundAmount(), "各行退款金额合计必须与交易实退 110 元严格对账");
        }
    }

    @Test
    void zeroOrdersAcrossAmazonAndShopifyIsSuccessWithZeroCountsAndNormalLog() {
        JSONObject shopifyEmpty = shopifyPage(pageInfo(false, null));
        try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, b, c, f) -> shopifyEmpty)) {
            ResultVo<String> res = service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
            assertEquals(0, res.getCode(), "Shopify 合法返回空订单数组是正常业务结果，不能判为失败: " + res.getMsg());
            assertTrue(res.getMsg() == null || res.getMsg().contains("0"), "消息应体现 0 单同步: " + res.getMsg());
        }

        try (MockedConstruction<AmazonSpApiClient> ignored = mockAmazonSearchResponder((mp, after, before, tok, max) -> amazonPage(null))) {
            ResultVo<String> res = service.pullOrders(amazonShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
            assertEquals(0, res.getCode(), "Amazon 合法返回 orders:[] 是正常零订单结果，不能判为失败: " + res.getMsg());
        }

        verify(shopOrderService, never()).saveOrder(any(), any(), any(), any(ShopOrder.class));
        ArgumentCaptor<OShopPullLogs> logCap = ArgumentCaptor.forClass(OShopPullLogs.class);
        verify(pullLogsService, times(2)).save(logCap.capture());
        for (OShopPullLogs row : logCap.getAllValues()) {
            assertNotNull(row.getPullResult());
            assertFalse(row.getPullResult().startsWith("error:"), "零订单拉取日志不得记为 error: " + row.getPullResult());
        }
    }

    @Test
    void shopifyPaginationConsumesAllCursorsPassesEndTimeAndFailsClosedOnAbnormalPages() throws Exception {
        JSONObject o1 = shopifyOrderNode("600001", "10.00", "PAID", "UNFULFILLED", null, List.of(shopifyLine("1", "S1", "10.00", 1)), List.of());
        JSONObject o2 = shopifyOrderNode("600002", "10.00", "PAID", "UNFULFILLED", null, List.of(shopifyLine("2", "S1", "10.00", 1)), List.of());
        JSONObject o3 = shopifyOrderNode("600003", "10.00", "PAID", "UNFULFILLED", null, List.of(shopifyLine("3", "S1", "10.00", 1)), List.of());
        Map<String, JSONObject> pages = new HashMap<>();
        pages.put("__FIRST__", shopifyPage(pageInfo(true, "c1"), o1));
        pages.put("c1", shopifyPage(pageInfo(true, "c2"), o2));
        pages.put("c2", shopifyPage(pageInfo(false, null), o3));

        List<String> seenCursors = new ArrayList<>();
        List<String> seenBefores = new ArrayList<>();
        ResultVo<String> multi = withTimeout(15, () -> {
            try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, before, cursor, f) -> {
                seenCursors.add(cursor);
                seenBefores.add(before);
                return pages.get(cursor == null ? "__FIRST__" : cursor);
            })) {
                return service.pullOrders(shopifyShop(), "2024-12-25T00:00:00Z", "2024-12-26T00:00:00Z", System.currentTimeMillis());
            }
        });
        assertEquals(0, multi.getCode(), "多页订单拉全后应成功: " + multi.getMsg());
        assertEquals(Arrays.asList(null, "c1", "c2"), seenCursors, "必须按 endCursor 逐页消费游标直到 hasNextPage=false");
        for (String before : seenBefores) {
            assertEquals("2024-12-26T00:00:00Z", before, "每一页查询都必须传递 endTime 上界");
        }
        verify(shopOrderService, times(3)).saveOrder(eq(88L), eq(11L), eq(EnumShopType.SHOPIFY.getIndex()), any(ShopOrder.class));

        // 游标重复：必须在超时护栏内主动报错中止，绝不能死循环
        clearInvocations(shopOrderService);
        AtomicInteger dupCalls = new AtomicInteger();
        ResultVo<String> dup = withTimeout(10, () -> {
            try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, before, cursor, f) -> {
                dupCalls.incrementAndGet();
                return shopifyPage(pageInfo(true, "dup-cursor"), o1);
            })) {
                return service.pullOrders(shopifyShop(), "2024-12-25T00:00:00Z", "2024-12-26T00:00:00Z", System.currentTimeMillis());
            }
        });
        assertNotEquals(0, dup.getCode(), "分页游标重复必须判为失败而非死循环或假成功");
        assertTrue(dup.getMsg() != null && dup.getMsg().contains("分页中断"), "游标异常报错需说明分页中断非全量: " + dup.getMsg());
        assertTrue(dupCalls.get() <= 3, "重复游标应立即中止，调用次数=" + dupCalls.get());

        // hasNextPage=true 但缺少 endCursor
        ResultVo<String> noCursor = withTimeout(10, () -> {
            try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, before, cursor, f) ->
                    shopifyPage(pageInfo(true, null), o1))) {
                return service.pullOrders(shopifyShop(), "2024-12-25T00:00:00Z", "2024-12-26T00:00:00Z", System.currentTimeMillis());
            }
        });
        assertNotEquals(0, noCursor.getCode(), "hasNextPage=true 却无 endCursor 时必须判为失败");
        assertTrue(noCursor.getMsg() != null && noCursor.getMsg().contains("分页中断"), "缺少游标报错需说明分页中断: " + noCursor.getMsg());

        // 第 2 页限流/超时：前半页已拉取但绝不能报全量成功
        ResultVo<String> secondPageErr = withTimeout(10, () -> {
            try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, before, cursor, f) -> {
                if (cursor == null) return shopifyPage(pageInfo(true, "c1"), o1);
                throw new IOException("Shopify GraphQL HTTP 429 Too Many Requests");
            })) {
                return service.pullOrders(shopifyShop(), "2024-12-25T00:00:00Z", "2024-12-26T00:00:00Z", System.currentTimeMillis());
            }
        });
        assertNotEquals(0, secondPageErr.getCode(), "中途分页失败绝不能返回 code=0 让调用方以为全量同步完成");
        assertTrue(secondPageErr.getMsg() != null && secondPageErr.getMsg().contains("分页中断"), "中途失败消息必须明确标注分页中断非全量: " + secondPageErr.getMsg());
    }

    private static ResultVo<String> withTimeout(long seconds, java.util.concurrent.Callable<ResultVo<String>> body) throws Exception {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "crossborder-test-guard");
            t.setDaemon(true);
            return t;
        });
        try {
            java.util.concurrent.Future<ResultVo<String>> future = pool.submit(body);
            try {
                return future.get(seconds, java.util.concurrent.TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Exception ex) throw ex;
                if (cause instanceof Error err) throw err;
                throw new RuntimeException(cause);
            } catch (java.util.concurrent.TimeoutException e) {
                future.cancel(true);
                throw new AssertionError("分页拉取未在 " + seconds + " 秒内结束，疑似死循环", e);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void amazonPaginationConsumesNextTokensPassesEndTimeAndFailsClosedOnAbnormalPages() throws Exception {
        JSONObject o1 = JSONObject.parseObject(orderJson("111-0000001-0000001", "UNSHIPPED"));
        JSONObject o2 = JSONObject.parseObject(orderJson("111-0000002-0000002", "SHIPPED"));
        JSONObject o3 = JSONObject.parseObject(orderJson("111-0000003-0000003", "CANCELLED"));
        Map<String, JSONObject> pages = new HashMap<>();
        pages.put("__FIRST__", amazonPage("tok-1", o1));
        pages.put("tok-1", amazonPage("tok-2", o2));
        pages.put("tok-2", amazonPage(null, o3));

        List<String> seenTokens = new ArrayList<>();
        List<String> seenBefores = new ArrayList<>();
        ResultVo<String> multi = withTimeout(15, () -> {
            try (MockedConstruction<AmazonSpApiClient> ignored = mockAmazonSearchResponder((mp, after, before, token, max) -> {
                seenTokens.add(token);
                seenBefores.add(before);
                return pages.get(token == null ? "__FIRST__" : token);
            })) {
                return service.pullOrders(amazonShop(), "2024-12-25T00:00:00Z", "2024-12-26T00:00:00Z", System.currentTimeMillis());
            }
        });
        assertEquals(0, multi.getCode(), "Amazon 按 nextToken 翻完全部页后应成功: " + multi.getMsg());
        assertEquals(Arrays.asList(null, "tok-1", "tok-2"), seenTokens, "必须消费 pagination.nextToken 作为后续 paginationToken 入参");
        for (String before : seenBefores) {
            assertEquals("2024-12-26T00:00:00Z", before, "Amazon 每页都必须携带一致的 lastUpdatedBefore(endTime)");
        }
        verify(shopOrderService, times(3)).saveOrder(eq(77L), eq(11L), eq(EnumShopType.AMAZON.getIndex()), any(ShopOrder.class));

        // 重复 nextToken 护栏
        clearInvocations(shopOrderService);
        AtomicInteger dupCalls = new AtomicInteger();
        ResultVo<String> dup = withTimeout(10, () -> {
            try (MockedConstruction<AmazonSpApiClient> ignored = mockAmazonSearchResponder((mp, after, before, token, max) -> {
                dupCalls.incrementAndGet();
                return amazonPage("tok-repeat", o1);
            })) {
                return service.pullOrders(amazonShop(), "2024-12-25T00:00:00Z", "2024-12-26T00:00:00Z", System.currentTimeMillis());
            }
        });
        assertNotEquals(0, dup.getCode(), "Amazon nextToken 重复时必须中止并返回失败");
        assertTrue(dup.getMsg() != null && dup.getMsg().contains("分页中断"), "重复 nextToken 需报分页中断: " + dup.getMsg());
        assertTrue(dupCalls.get() <= 3, "重复 nextToken 应立即中止");

        // 第 2 页 429 限流异常不得假成功
        ResultVo<String> page2Err = withTimeout(10, () -> {
            try (MockedConstruction<AmazonSpApiClient> ignored = mockAmazonSearchResponder((mp, after, before, token, max) -> {
                if (token == null) return amazonPage("tok-1", o1);
                throw new IOException("Amazon SP-API HTTP 429 QuotaExceeded");
            })) {
                return service.pullOrders(amazonShop(), "2024-12-25T00:00:00Z", "2024-12-26T00:00:00Z", System.currentTimeMillis());
            }
        });
        assertNotEquals(0, page2Err.getCode(), "Amazon 第 2 页 429 时绝不能把首页结果报成全量成功");
        assertTrue(page2Err.getMsg() != null && page2Err.getMsg().contains("分页中断"), "第 2 页失败需明确分页中断: " + page2Err.getMsg());

        // 无法识别的空结构仍必须报错（区别于 orders:[]）
        try (MockedConstruction<AmazonSpApiClient> ignored = mockAmazonSearch("{}")) {
            ResultVo<String> res = service.pullOrders(amazonShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
            assertNotEquals(0, res.getCode(), "响应里连 orders 数组都没有时属于不可识别结构，必须报错");
        }
    }

    @Test
    void endTimeRangeValidationRejectsInvalidRangeBeforeCallingPlatform() {
        try (MockedConstruction<AmazonSpApiClient> amz = mockAmazonSearch(searchOrdersEnvelope(orderJson("O-R1", "UNSHIPPED")));
             MockedConstruction<ShopifyAdminClient> shp = mockShopifyOrders((u, b, c, f) -> shopifyPage(pageInfo(false, null)))) {

            ResultVo<String> invertedAmz = service.pullOrders(amazonShop(), "2024-12-26", "2024-12-25", System.currentTimeMillis());
            assertNotEquals(0, invertedAmz.getCode(), "Amazon endTime 早于 startTime 必须在本地拒绝");

            ResultVo<String> tooRecentAmz = service.pullOrders(amazonShop(), "2024-12-25",
                    Instant.now().minusSeconds(30).toString(), System.currentTimeMillis());
            assertNotEquals(0, tooRecentAmz.getCode(), "Amazon 官方要求 lastUpdatedBefore 至少早于当前 2 分钟，不足 2 分钟不能发请求");
            assertTrue(tooRecentAmz.getMsg() != null && tooRecentAmz.getMsg().contains("2 分钟"),
                    "Amazon endTime 过于接近当前时间时错误提示应说明 2 分钟约束: " + tooRecentAmz.getMsg());

            ResultVo<String> invertedShopify = service.pullOrders(shopifyShop(), "2024-12-26", "2024-12-25", System.currentTimeMillis());
            assertNotEquals(0, invertedShopify.getCode(), "Shopify endTime 早于 startTime 也必须在本地拒绝");

            verify(shopOrderService, never()).saveOrder(any(), any(), any(), any(ShopOrder.class));
        }
    }

    @Test
    void shopifyPullOrderDetailFetchesSpecificOrderByIdAndFailsWhenNotFound() throws Exception {
        JSONObject specificNode = shopifyOrderNode("555666", "200.00", "PARTIALLY_REFUNDED", "FULFILLED", null,
                List.of(shopifyLine("900", "SKU-D", "200.00", 1)),
                List.of(shopifyRefund("9501", "20.00",
                        List.of(shopifyRefundLine("7901", "900", "SKU-D", 1, "20.00", "0.00", false)),
                        List.of(shopifyRefundTx("8501", "REFUND", "SUCCESS", "20.00")))));
        JSONObject unrelatedNode = shopifyOrderNode("999000", "999.00", "PAID", "UNFULFILLED", null,
                List.of(shopifyLine("901", "SKU-X", "999.00", 1)), List.of());

        try (MockedConstruction<ShopifyAdminClient> mc = Mockito.mockConstruction(ShopifyAdminClient.class, (mock, ctx) -> {
            try {
                when(mock.order(any())).thenAnswer(inv -> "555666".equals(inv.getArgument(0)) ? specificNode : null);
                when(mock.orders(any(), any(), any())).thenReturn(shopifyPage(pageInfo(false, null), unrelatedNode));
                when(mock.orders(any(), any(), any(), any())).thenReturn(shopifyPage(pageInfo(false, null), unrelatedNode));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        })) {
            ResultVo<String> res = service.pullOrderDetail(shopifyShop(), "555666", System.currentTimeMillis());
            assertEquals(0, res.getCode(), "指定订单存在时 pullOrderDetail 应成功: " + res.getMsg());

            ShopifyAdminClient clientMock = mc.constructed().get(0);
            verify(clientMock, times(1)).order("555666");
            verify(clientMock, never()).orders(any(), any(), any());
            verify(clientMock, never()).orders(any(), any(), any(), any());

            ArgumentCaptor<ShopOrder> cap = ArgumentCaptor.forClass(ShopOrder.class);
            verify(shopOrderService, times(1)).saveOrder(eq(88L), eq(11L), eq(EnumShopType.SHOPIFY.getIndex()), cap.capture());
            assertEquals("555666", cap.getValue().getOrderId(), "pullOrderDetail 必须拉取并写入指定的订单 555666，而不是重拉最近 7 天首页别的订单");

            clearInvocations(shopOrderService);
            ResultVo<String> missing = service.pullOrderDetail(shopifyShop(), "404404", System.currentTimeMillis());
            assertNotEquals(0, missing.getCode(), "Shopify 返回 order=null 时必须返回失败，不能保存无关订单");
            verify(shopOrderService, never()).saveOrder(any(), any(), any(), any(ShopOrder.class));
        }
    }

    @Test
    void amazonPullRefundsDoesNotPretendRefundSyncFromOrdersApi() {
        try (MockedConstruction<AmazonSpApiClient> ignored = mockAmazonSearch(
                searchOrdersEnvelope(orderJson("O-C-REFUND", "CANCELLED")))) {
            ResultVo<String> res = service.pullRefunds(amazonShop(), System.currentTimeMillis());
            assertNotEquals(0, res.getCode(), "Amazon Orders API 不含退款执行明细时，pullRefunds 绝不能宣称已同步退款状态");
            assertTrue(res.getMsg() != null && res.getMsg().contains("退款"), "错误提示应说明退款明细来源限制: " + res.getMsg());
            verify(shopRefundService, never()).saveRefund(any(), any(ShopRefund.class));
            verify(shopSyncService, never()).syncRefund(any());
        }
    }

    @Test
    void amazonPullOrderDetailWithoutOrderObjectFailsInsteadOfCreatingSyntheticOrder() {
        for (String body : List.of("{}", "{\"order\":null}", "{\"order\":{}}")) {
            try (MockedConstruction<AmazonSpApiClient> ignored = mockAmazonGetOrder(body)) {
                clearInvocations(shopOrderService);
                ResultVo<String> res = service.pullOrderDetail(amazonShop(), "111-NOT-FOUND", System.currentTimeMillis());
                assertNotEquals(0, res.getCode(), "Amazon getOrder 响应 " + body + " 不含有效订单对象时必须失败，不能拿入参 orderId 凭空造单");
                verify(shopOrderService, never()).saveOrder(any(), any(), any(), any(ShopOrder.class));
            }
        }
    }

    // ---------- 测试夹具 helpers ----------

    private static JSONObject parseJson(String json) {
        return JSONObject.parseObject(json);
    }

    private static JSONObject money(String amount) {
        JSONObject shopMoney = new JSONObject();
        shopMoney.put("amount", amount);
        shopMoney.put("currencyCode", "USD");
        JSONObject m = new JSONObject();
        m.put("shopMoney", shopMoney);
        return m;
    }

    private static JSONArray jsonArr(List<JSONObject> items) {
        JSONArray arr = new JSONArray();
        if (items != null) arr.addAll(items);
        return arr;
    }

    private static JSONObject pageInfo(boolean hasNext, String endCursor) {
        JSONObject pi = new JSONObject();
        pi.put("hasNextPage", hasNext);
        pi.put("endCursor", endCursor);
        return pi;
    }

    private static JSONObject shopifyLine(String lineId, String sku, String unitPrice, int qty) {
        JSONObject line = new JSONObject();
        line.put("id", "gid://shopify/LineItem/" + lineId);
        line.put("name", "商品-" + sku);
        line.put("title", "商品-" + sku);
        line.put("sku", sku);
        line.put("quantity", qty);
        line.put("originalUnitPriceSet", money(unitPrice));
        JSONObject product = new JSONObject();
        product.put("id", "gid://shopify/Product/88001");
        line.put("product", product);
        return line;
    }

    private static JSONObject shopifyRefundLine(String rliId, String lineId, String sku, int qty, String subtotal, String tax, boolean restocked) {
        JSONObject li = new JSONObject();
        li.put("id", "gid://shopify/LineItem/" + lineId);
        li.put("sku", sku);
        JSONObject rli = new JSONObject();
        rli.put("id", "gid://shopify/RefundLineItem/" + rliId);
        rli.put("quantity", qty);
        rli.put("restocked", restocked);
        rli.put("priceSet", money(subtotal));
        rli.put("subtotalSet", money(subtotal));
        rli.put("totalTaxSet", money(tax));
        rli.put("lineItem", li);
        return rli;
    }

    private static JSONObject shopifyRefundTx(String txId, String kind, String status, String amount) {
        JSONObject tx = new JSONObject();
        tx.put("id", "gid://shopify/OrderTransaction/" + txId);
        tx.put("kind", kind);
        tx.put("status", status);
        tx.put("amountSet", money(amount));
        return tx;
    }

    private static JSONObject shopifyRefund(String refundId, String totalAmount, List<JSONObject> lines, List<JSONObject> txs) {
        JSONObject r = new JSONObject();
        r.put("id", "gid://shopify/Refund/" + refundId);
        r.put("createdAt", "2024-12-26T01:00:00Z");
        r.put("processedAt", "2024-12-26T01:01:00Z");
        r.put("totalRefundedSet", money(totalAmount));
        JSONObject rli = new JSONObject();
        rli.put("nodes", jsonArr(lines));
        rli.put("pageInfo", pageInfo(false, null));
        r.put("refundLineItems", rli);
        JSONObject txObj = new JSONObject();
        txObj.put("nodes", jsonArr(txs));
        txObj.put("pageInfo", pageInfo(false, null));
        r.put("transactions", txObj);
        return r;
    }

    private static JSONObject shopifyOrderNode(String idTail, String totalAmount, String financial, String fulfillment,
                                               String cancelledAt, List<JSONObject> lines, List<JSONObject> refunds) {
        JSONObject o = new JSONObject();
        o.put("id", "gid://shopify/Order/" + idTail);
        o.put("name", "#" + idTail);
        o.put("createdAt", "2024-12-25T10:00:00Z");
        o.put("updatedAt", "2024-12-26T09:00:00Z");
        o.put("cancelledAt", cancelledAt);
        o.put("displayFinancialStatus", financial);
        o.put("displayFulfillmentStatus", fulfillment);
        o.put("currencyCode", "USD");
        o.put("email", "buyer@example.com");
        o.put("totalPriceSet", money(totalAmount));
        o.put("subtotalPriceSet", money(totalAmount));
        JSONObject shipping = new JSONObject();
        shipping.put("name", "Receiver Li");
        shipping.put("phone", "13800000000");
        shipping.put("address1", "No.1 CrossBorder Road");
        o.put("shippingAddress", shipping);
        JSONObject lineItems = new JSONObject();
        lineItems.put("nodes", jsonArr(lines));
        lineItems.put("pageInfo", pageInfo(false, null));
        o.put("lineItems", lineItems);
        if (refunds != null) o.put("refunds", jsonArr(refunds));
        return o;
    }

    private ResultVo<String> pullShopifyPage(JSONObject page) {
        try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, b, c, f) -> page)) {
            return service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
        }
    }

    private static JSONObject sampleOrder(String id, JSONObject... refunds) {
        return shopifyOrderNode(id, "20.00", "PAID", "FULFILLED", null,
                List.of(shopifyLine("1", "A", "10.00", 1)), Arrays.asList(refunds));
    }

    @Test
    void rejectsMissingRefundIdentityBeforeWritingBatch() {
        JSONObject refund = shopifyRefund("12", "1.00", List.of(),
                List.of(shopifyRefundTx("7", "REFUND", "SUCCESS", "1.00")));
        refund.remove("id");
        ResultVo<String> result = pullShopifyPage(shopifyPage(pageInfo(false, null), sampleOrder("11"), sampleOrder("22", refund)));
        assertNotEquals(0, result.getCode());
        verifyNoInteractions(shopOrderService, shopRefundService);
        refund.put("legacyResourceId", 12L);
        assertEquals(0, pullShopifyPage(shopifyPage(pageInfo(false, null), sampleOrder("22", refund))).getCode());
        verify(shopRefundService).saveRefund(eq(88L), argThat(r -> "SR-12-ORDER".equals(r.getAfterId())));
    }

    @Test
    void rejectsIncompleteShopifyPageMetadata() {
        for (JSONObject info : Arrays.asList(null, new JSONObject(), JSONObject.of("hasNextPage", "false"))) {
            assertNotEquals(0, pullShopifyPage(shopifyPage(info, sampleOrder("11"))).getCode());
        }
        JSONObject order = sampleOrder("22");
        order.getJSONObject("lineItems").remove("pageInfo");
        assertNotEquals(0, pullShopifyPage(shopifyPage(pageInfo(false, null), sampleOrder("11"), order)).getCode());
        verifyNoInteractions(shopOrderService, shopRefundService);
    }

    @Test
    void followsNestedShopifyPagesForListAndDetail() throws Exception {
        for (boolean detail : List.of(false, true)) {
            JSONObject refund = shopifyRefund("33", "20.00",
                    List.of(shopifyRefundLine("41", "1", "A", 1, "10.00", "0", false)),
                    List.of(shopifyRefundTx("51", "REFUND", "SUCCESS", "10.00")));
            JSONObject order = sampleOrder("11", refund);
            order.getJSONObject("lineItems").put("pageInfo", pageInfo(true, "a"));
            refund.getJSONObject("refundLineItems").put("pageInfo", pageInfo(true, "b"));
            refund.getJSONObject("transactions").put("pageInfo", pageInfo(true, "c"));
            try (MockedConstruction<ShopifyAdminClient> ignored = Mockito.mockConstruction(ShopifyAdminClient.class,
                    Mockito.withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS), (client, ctx) -> {
                Mockito.doAnswer(call -> {
                    String query = call.getArgument(0);
                    JSONObject vars = call.getArgument(1);
                    if (query.contains("orders(")) return shopifyPage(pageInfo(false, null), order);
                    if (query.contains("order(id:")) return JSONObject.of("data", JSONObject.of("order", order));
                    String cursor = vars.getString("after");
                    String field = switch (cursor) {
                        case "a" -> "lineItems";
                        case "b" -> "refundLineItems";
                        case "c" -> "transactions";
                        default -> throw new AssertionError(cursor);
                    };
                    assertTrue(query.contains(field + "(") && query.contains("after:$after"));
                    String id = "a".equals(cursor) ? order.getString("id") : refund.getString("id");
                    assertEquals(id, vars.getString("id"));
                    JSONObject next = switch (cursor) {
                        case "a" -> shopifyLine("2", "B", "10.00", 1);
                        case "b" -> shopifyRefundLine("42", "2", "B", 1, "10.00", "0", false);
                        default -> shopifyRefundTx("52", "REFUND", "SUCCESS", "10.00");
                    };
                    JSONObject page = JSONObject.of("nodes", jsonArr(List.of(next)), "pageInfo", pageInfo(false, null));
                    return JSONObject.of("data", JSONObject.of("node", JSONObject.of("id", id, field, page)));
                }).when(client).graphql(anyString(), any());
            })) {
                ResultVo<String> result = detail ? service.pullOrderDetail(shopifyShop(), "11", System.currentTimeMillis())
                        : service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
                assertEquals(0, result.getCode(), result.getMsg());
                verify(shopOrderService).saveOrder(any(), any(), any(), argThat((ShopOrder o) -> o.getItems().size() == 2));
                ArgumentCaptor<ShopRefund> rows = ArgumentCaptor.forClass(ShopRefund.class);
                verify(shopRefundService, times(2)).saveRefund(eq(88L), rows.capture());
                assertEquals(2000, rows.getAllValues().stream().mapToInt(ShopRefund::getRefundAmount).sum());
                clearInvocations(shopOrderService, shopRefundService);
            }
        }
    }
    @Test
    void abortsWholeBatchOnBrokenNestedContinuation() throws Exception {
        for (String mode : List.of("repeat", "missing", "timeout")) {
            JSONObject order = sampleOrder("22");
            order.getJSONObject("lineItems").put("pageInfo", pageInfo(true, "dup"));
            JSONObject batch = shopifyPage(pageInfo(false, null), sampleOrder("11"), order);
            try (MockedConstruction<ShopifyAdminClient> ignored = Mockito.mockConstruction(ShopifyAdminClient.class, (client, ctx) -> {
                when(client.orders(any(), any(), any(), any())).thenReturn(batch);
                when(client.nextOrderPage(eq(ShopifyAdminClient.OrderConnection.ITEMS), eq(order.getString("id")), eq("dup")))
                        .thenAnswer(call -> {
                            if ("timeout".equals(mode)) throw new IOException("timeout");
                            JSONObject page = JSONObject.of("nodes", new JSONArray());
                            if ("repeat".equals(mode)) page.put("pageInfo", pageInfo(true, "dup"));
                            return page;
                        });
            })) {
                ResultVo<String> result = service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
                assertNotEquals(0, result.getCode());
                assertTrue(result.getMsg().contains("分页中断"), result.getMsg());
                verify(ignored.constructed().get(0)).nextOrderPage(any(), any(), any());
                verifyNoInteractions(shopOrderService, shopRefundService);
            }
        }
    }

    private void assertPaginationRejected(ResultVo<String> result, String reason) {
        assertNotEquals(0, result.getCode());
        assertTrue(result.getMsg().contains(reason), result.getMsg());
        verifyNoInteractions(shopOrderService, shopRefundService, shopSyncService);
    }

    @Test
    void rejectsInvalidNestedEndCursors() {
        for (Object cursor : Arrays.asList(null, "", "  ", 123)) {
            JSONObject order = sampleOrder("22");
            JSONObject info = JSONObject.of("hasNextPage", true);
            if (cursor != null) info.put("endCursor", cursor);
            order.getJSONObject("lineItems").put("pageInfo", info);
            assertPaginationRejected(pullShopifyPage(shopifyPage(pageInfo(false, null), sampleOrder("11"), order)),
                    "lineItems 游标缺失");
        }
    }

    @Test
    void rejectsMissingPageInfoOnSecondOrderPage() {
        List<String> cursors = new ArrayList<>();
        try (MockedConstruction<ShopifyAdminClient> ignored = mockShopifyOrders((u, b, cursor, f) -> {
            cursors.add(cursor);
            if (cursor == null) return shopifyPage(pageInfo(true, "outer-2"), sampleOrder("11"));
            JSONObject second = shopifyPage(null, sampleOrder("22"));
            second.getJSONObject("data").getJSONObject("orders").remove("pageInfo");
            return second;
        })) {
            assertPaginationRejected(service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26",
                    System.currentTimeMillis()), "pageInfo.hasNextPage");
            assertEquals(Arrays.asList(null, "outer-2"), cursors);
        }
    }

    @Test
    void rejectsMissingMetadataOnEachRefundConnection() {
        for (String field : List.of("refundLineItems", "transactions")) {
            JSONObject refund = shopifyRefund("33", "10.00", List.of(),
                    List.of(shopifyRefundTx("51", "REFUND", "SUCCESS", "10.00")));
            refund.getJSONObject(field).remove("pageInfo");
            assertPaginationRejected(pullShopifyPage(shopifyPage(pageInfo(false, null),
                    sampleOrder("11"), sampleOrder("22", refund))), "pageInfo.hasNextPage");
        }
    }

    @Test
    void rejectsNestedPagesFromDifferentOrdersOrRefunds() {
        for (String field : List.of("lineItems", "refundLineItems", "transactions")) {
            JSONObject refund = shopifyRefund("33", "10.00", List.of(), List.of());
            JSONObject order = sampleOrder("22", refund);
            JSONObject owner = field.equals("lineItems") ? order : refund;
            owner.getJSONObject(field).put("pageInfo", pageInfo(true, "next"));
            String expectedId = owner.getString("id");
            String otherId = expectedId.substring(0, expectedId.lastIndexOf('/') + 1) + "999";
            try (MockedConstruction<ShopifyAdminClient> ignored = Mockito.mockConstruction(ShopifyAdminClient.class,
                    Mockito.withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS), (client, ctx) -> {
                doAnswer(call -> {
                    String query = call.getArgument(0);
                    if (query.contains("orders(")) return shopifyPage(pageInfo(false, null), sampleOrder("11"), order);
                    JSONObject vars = call.getArgument(1);
                    assertEquals(expectedId, vars.getString("id"));
                    assertEquals("next", vars.getString("after"));
                    assertTrue(query.contains(field + "("), query);
                    JSONObject page = JSONObject.of("nodes", new JSONArray(), "pageInfo", pageInfo(false, null));
                    return JSONObject.of("data", JSONObject.of("node", JSONObject.of("id", otherId, field, page)));
                }).when(client).graphql(anyString(), any());
            })) {
                assertPaginationRejected(service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26",
                        System.currentTimeMillis()), "ID 不匹配");
            }
        }
    }

    @Test
    void followsThreePagesForEveryNestedConnection() {
        JSONObject refund = shopifyRefund("33", "60.00",
                List.of(shopifyRefundLine("41", "1", "A", 1, "10.00", "0", false)),
                List.of(shopifyRefundTx("51", "REFUND", "SUCCESS", "10.00")));
        JSONObject order = shopifyOrderNode("11", "60.00", "REFUNDED", "FULFILLED", null,
                List.of(shopifyLine("1", "A", "10.00", 1)), List.of(refund));
        for (JSONObject connection : List.of(order.getJSONObject("lineItems"),
                refund.getJSONObject("refundLineItems"), refund.getJSONObject("transactions"))) {
            // 同一游标值可以出现在不同连接中，去重范围必须限定在各自连接内。
            connection.put("pageInfo", pageInfo(true, "p2"));
        }
        Map<String, List<String>> visited = new HashMap<>();
        try (MockedConstruction<ShopifyAdminClient> ignored = Mockito.mockConstruction(ShopifyAdminClient.class, (client, ctx) -> {
            when(client.orders(any(), any(), any(), any())).thenReturn(shopifyPage(pageInfo(false, null), order));
            when(client.nextOrderPage(any(), any(), any())).thenAnswer(call -> {
                ShopifyAdminClient.OrderConnection kind = call.getArgument(0);
                String cursor = call.getArgument(2);
                visited.computeIfAbsent(kind.field, key -> new ArrayList<>()).add(cursor);
                assertTrue(List.of("p2", "p3").contains(cursor), cursor);
                boolean second = "p2".equals(cursor);
                String id = second ? "2" : "3";
                String sku = second ? "B" : "C";
                String amount = second ? "20.00" : "30.00";
                JSONObject node = switch (kind) {
                    case ITEMS -> shopifyLine(id, sku, amount, 1);
                    case REFUND_ITEMS -> shopifyRefundLine("4" + id, id, sku, 1, amount, "0", false);
                    case TRANSACTIONS -> shopifyRefundTx("5" + id, "REFUND", "SUCCESS", amount);
                };
                return JSONObject.of("nodes", jsonArr(List.of(node)), "pageInfo", pageInfo(second, second ? "p3" : null));
            });
        })) {
            ResultVo<String> result = service.pullOrders(shopifyShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
            assertEquals(0, result.getCode(), result.getMsg());
            for (String field : List.of("lineItems", "refundLineItems", "transactions")) {
                assertEquals(List.of("p2", "p3"), visited.get(field), field);
            }
            ArgumentCaptor<ShopOrder> saved = ArgumentCaptor.forClass(ShopOrder.class);
            verify(shopOrderService).saveOrder(any(), any(), any(), saved.capture());
            assertEquals(List.of("1", "2", "3"), saved.getValue().getItems().stream().map(ShopOrderItem::getSubOrderId).toList());
            ArgumentCaptor<ShopRefund> rows = ArgumentCaptor.forClass(ShopRefund.class);
            verify(shopRefundService, times(3)).saveRefund(eq(88L), rows.capture());
            assertEquals(List.of("1", "2", "3"), rows.getAllValues().stream().map(ShopRefund::getSubOrderId).toList());
            assertEquals(List.of(1000, 2000, 3000), rows.getAllValues().stream().map(ShopRefund::getRefundAmount).toList());
        }
    }

    private static JSONObject shopifyPage(JSONObject pageInfo, JSONObject... nodes) {
        JSONArray edges = new JSONArray();
        for (JSONObject n : nodes) {
            JSONObject edge = new JSONObject();
            edge.put("cursor", "cursor-" + n.getString("id"));
            edge.put("node", n);
            edges.add(edge);
        }
        JSONObject orders = new JSONObject();
        orders.put("edges", edges);
        orders.put("pageInfo", pageInfo);
        JSONObject data = new JSONObject();
        data.put("orders", orders);
        JSONObject root = new JSONObject();
        root.put("data", data);
        return root;
    }

    private static JSONObject amazonPage(String nextToken, JSONObject... orders) {
        JSONArray arr = new JSONArray();
        for (JSONObject o : orders) arr.add(o);
        JSONObject root = new JSONObject();
        root.put("orders", arr);
        JSONObject pagination = new JSONObject();
        if (nextToken != null) pagination.put("nextToken", nextToken);
        root.put("pagination", pagination);
        return root;
    }

    @FunctionalInterface
    private interface ShopifyOrdersResponder {
        JSONObject respond(String updatedAt, String updatedBefore, String cursor, int first) throws Exception;
    }

    private static MockedConstruction<ShopifyAdminClient> mockShopifyOrders(ShopifyOrdersResponder responder) {
        return Mockito.mockConstruction(ShopifyAdminClient.class, (mock, ctx) -> {
            try {
                when(mock.orders(any(), any(), any())).thenAnswer(inv -> {
                    Integer first = inv.getArgument(2);
                    return responder.respond(inv.getArgument(0), null, inv.getArgument(1), first == null ? 50 : first);
                });
                when(mock.orders(any(), any(), any(), any())).thenAnswer(inv -> {
                    Integer first = inv.getArgument(3);
                    return responder.respond(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), first == null ? 50 : first);
                });
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    @FunctionalInterface
    private interface AmazonSearchResponder {
        JSONObject respond(String marketplaceId, String updatedAfter, String updatedBefore, String token, int maxResults) throws Exception;
    }

    private static MockedConstruction<AmazonSpApiClient> mockAmazonSearchResponder(AmazonSearchResponder responder) {
        return Mockito.mockConstruction(AmazonSpApiClient.class, (mock, ctx) -> {
            try {
                when(mock.searchOrders(any(), any(), any(), any())).thenAnswer(inv -> {
                    Integer max = inv.getArgument(3);
                    return responder.respond(inv.getArgument(0), inv.getArgument(1), null, inv.getArgument(2), max == null ? 50 : max);
                });
                when(mock.searchOrders(any(), any(), any(), any(), any())).thenAnswer(inv -> {
                    Integer max = inv.getArgument(4);
                    return responder.respond(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3), max == null ? 50 : max);
                });
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
