package com.aierp.erp.serviceImpl;

import com.aierp.common.ResultVo;
import com.aierp.enums.EnumShopType;
import com.aierp.model.entity.OShop;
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
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
    void amazonV2026StatusEnumMappingAndCancelledTriggersRefundSync() {
        String json = searchOrdersEnvelope(
                orderJson("O-PEND-AVAIL", "PENDING_AVAILABILITY"),
                orderJson("O-PEND", "PENDING"),
                orderJson("O-UNSHIP", "UNSHIPPED"),
                orderJson("O-PART", "PARTIALLY_SHIPPED"),
                orderJson("O-SHIP", "SHIPPED"),
                orderJson("O-CANCEL", "CANCELLED")
        );
        try (MockedConstruction<AmazonSpApiClient> ignored = mockAmazonSearch(json)) {
            ResultVo<String> res = service.pullOrders(amazonShop(), "2024-12-25", "2024-12-26", System.currentTimeMillis());
            assertEquals(0, res.getCode(), "含官方大写枚举状态的订单应全部同步成功，实际 msg=" + res.getMsg());

            ArgumentCaptor<ShopOrder> cap = ArgumentCaptor.forClass(ShopOrder.class);
            verify(shopOrderService, times(6)).saveOrder(eq(77L), eq(11L), eq(EnumShopType.AMAZON.getIndex()), cap.capture());
            Map<String, Integer> statusMap = new HashMap<>();
            for (ShopOrder o : cap.getAllValues()) statusMap.put(o.getOrderId(), o.getOrderStatus());
            assertEquals(Integer.valueOf(21), statusMap.get("O-PEND-AVAIL"), "PENDING_AVAILABILITY -> 21");
            assertEquals(Integer.valueOf(21), statusMap.get("O-PEND"), "PENDING -> 21");
            assertEquals(Integer.valueOf(1), statusMap.get("O-UNSHIP"), "UNSHIPPED -> 1");
            assertEquals(Integer.valueOf(101), statusMap.get("O-PART"), "PARTIALLY_SHIPPED -> 101");
            assertEquals(Integer.valueOf(2), statusMap.get("O-SHIP"), "SHIPPED -> 2");
            assertEquals(Integer.valueOf(11), statusMap.get("O-CANCEL"), "CANCELLED -> 11");

            ArgumentCaptor<ShopRefund> refundCap = ArgumentCaptor.forClass(ShopRefund.class);
            verify(shopRefundService, times(1)).saveRefund(eq(77L), refundCap.capture());
            assertEquals("O-CANCEL", refundCap.getValue().getOrderId(), "CANCELLED 订单必须触发售后退款同步");
            assertEquals("AMZ-SKU-RED", refundCap.getValue().getSkuId(), "退款单 SKU 应从订单明细继承");
            verify(shopSyncService, times(1)).syncRefund(any());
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
}
