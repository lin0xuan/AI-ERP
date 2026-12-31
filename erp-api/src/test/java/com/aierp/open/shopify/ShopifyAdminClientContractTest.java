package com.aierp.open.shopify;

import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Shopify Admin GraphQL 客户端契约测试（BUG-117）。
 * 官方依据（shopify.dev Admin GraphQL 2026-07）：
 * - 2026-07 起 inventorySetQuantities 的每个 quantity 必须携带 changeFromQuantity（显式 null 表示跳过 CAS 校验，省略返回错误），
 *   取代旧版 compareQuantity / ignoreCompareQuantity；
 * - mutation 业务失败返回 HTTP 200 + data.<mutation>.userErrors 非空，必须抛异常而非当作成功返回。
 */
class ShopifyAdminClientContractTest {

    private static class StubGraphqlClient extends ShopifyAdminClient {
        private final JSONObject stubbedEnvelope;
        JSONObject lastVariables;
        String lastQuery;

        StubGraphqlClient(String apiVersion, JSONObject stubbedEnvelope) {
            super("preset-shop.myshopify.com", "shpat_preset_token", apiVersion);
            this.stubbedEnvelope = stubbedEnvelope;
        }

        @Override
        public JSONObject graphql(String query, JSONObject variables) {
            this.lastQuery = query;
            this.lastVariables = variables;
            return stubbedEnvelope;
        }
    }

    private static JSONObject parse(String json) {
        return JSONObject.parseObject(json);
    }

    @Test
    void inventorySetQuantities202607SendsChangeFromQuantityAndOmitsLegacyFields() {
        StubGraphqlClient client = new StubGraphqlClient("2026-07", parse(
                "{\"data\":{\"inventorySetQuantities\":{\"inventoryAdjustmentGroup\":{\"reason\":\"correction\"},\"userErrors\":[]}}}"));

        assertDoesNotThrow(() -> client.setInventory("30322695", "124656943", 42, 40, "gid://shopify/Order/1"),
                "userErrors 为空的合法库存更新应正常返回");
        assertNotNull(client.lastVariables);
        JSONObject input = client.lastVariables.getJSONObject("input");
        JSONObject q0 = input.getJSONArray("quantities").getJSONObject(0);
        assertTrue(q0.containsKey("changeFromQuantity"), "2026-07 版本 quantities 必须携带 changeFromQuantity");
        assertEquals(Integer.valueOf(40), q0.getInteger("changeFromQuantity"));
        assertFalse(q0.containsKey("compareQuantity"), "2026-07 已弃用 compareQuantity，应改用 changeFromQuantity");
        assertFalse(input.containsKey("ignoreCompareQuantity"), "2026-07 已用 changeFromQuantity=null 取代 ignoreCompareQuantity");
        assertTrue(client.lastQuery.contains("@idempotent(key:$key)"), "inventorySetQuantities 必须带幂等指令");
    }

    @Test
    void inventorySetQuantities202607SerializesNullChangeFromQuantityExplicitly() throws Exception {
        StubGraphqlClient client = new StubGraphqlClient("2026-07", parse(
                "{\"data\":{\"inventorySetQuantities\":{\"userErrors\":[]}}}"));
        assertDoesNotThrow(() -> client.setInventory("30322695", "124656943", 42, null, null));

        JSONObject input = client.lastVariables.getJSONObject("input");
        JSONObject q0 = input.getJSONArray("quantities").getJSONObject(0);
        assertTrue(q0.containsKey("changeFromQuantity"), "compareQuantity 为 null（opt-out）时也必须显式包含 changeFromQuantity 键");
        assertNull(q0.get("changeFromQuantity"));

        // 直接验证 graphql 实际用于构造 RequestBody 的序列化输出：JSON null 不能被 fastjson2 默认配置丢弃。
        Method m = ShopifyAdminClient.class.getDeclaredMethod("buildRequestBodyJson", String.class, JSONObject.class);
        m.setAccessible(true);
        String jsonBody = (String) m.invoke(null, "mutation X($input:InventorySetQuantitiesInput!){...}", client.lastVariables);
        assertTrue(jsonBody.matches("(?s).*\"changeFromQuantity\"\\s*:\\s*null.*"),
                "发往 Shopify 的 JSON 报文必须包含显式的 \"changeFromQuantity\":null，不能被序列化省略，实际: " + jsonBody);
    }

    @Test
    void inventorySetQuantitiesPre202607KeepsBackwardCompatibleLegacyFields() {
        StubGraphqlClient client = new StubGraphqlClient("2025-10", parse(
                "{\"data\":{\"inventorySetQuantities\":{\"userErrors\":[]}}}"));
        assertDoesNotThrow(() -> client.setInventory("30322695", "124656943", 42, null, null));
        JSONObject input = client.lastVariables.getJSONObject("input");
        JSONObject q0 = input.getJSONArray("quantities").getJSONObject(0);
        assertEquals(Boolean.TRUE, input.getBoolean("ignoreCompareQuantity"), "2026-07 之前店铺固定旧版本时保留 ignoreCompareQuantity");
        assertFalse(q0.containsKey("changeFromQuantity"), "旧版本不应混入 changeFromQuantity");
    }

    @Test
    void inventorySetQuantitiesUserErrorsRaiseIOExceptionInsteadOfFakeSuccess() {
        StubGraphqlClient client = new StubGraphqlClient("2026-07", parse(
                "{\"data\":{\"inventorySetQuantities\":{\"inventoryAdjustmentGroup\":null,"
                        + "\"userErrors\":[{\"field\":[\"input\",\"quantities\",\"0\",\"changeFromQuantity\"],"
                        + "\"message\":\"Persisted quantity does not match changeFromQuantity\",\"code\":\"CHANGE_FROM_QUANTITY_STALE\"}]}}}"));

        IOException ex = assertThrows(IOException.class,
                () -> client.setInventory("30322695", "124656943", 42, 40, null),
                "HTTP 200 + userErrors 非空（如 CHANGE_FROM_QUANTITY_STALE）绝不能当作库存更新成功");
        assertTrue(ex.getMessage().contains("CHANGE_FROM_QUANTITY_STALE") || ex.getMessage().contains("does not match"),
                "异常消息应透出 userErrors 业务原因，实际: " + ex.getMessage());
    }

    @Test
    void inventorySetQuantitiesMissingResultNodeAlsoRaisesIOException() {
        StubGraphqlClient client = new StubGraphqlClient("2026-07", parse("{\"data\":{\"inventorySetQuantities\":null}}"));
        assertThrows(IOException.class, () -> client.setInventory("30322695", "124656943", 42, 40, null),
                "data.inventorySetQuantities 为 null 也不能当作成功");
    }

    @Test
    void fulfillmentCreateUserErrorsRaiseIOExceptionAndSuccessStillPasses() {
        StubGraphqlClient rejected = new StubGraphqlClient("2026-07", parse(
                "{\"data\":{\"fulfillmentCreate\":{\"fulfillment\":null,"
                        + "\"userErrors\":[{\"field\":[\"fulfillment\"],\"message\":\"Line item has already been fulfilled\",\"code\":\"INVALID\"}]}}}"));
        IOException ex = assertThrows(IOException.class,
                () -> rejected.createFulfillment("gid://shopify/FulfillmentOrder/99", "SF", "SF123456", null, false),
                "Shopify 履约创建 userErrors 非空必须抛异常，不能由 Controller 包成 success");
        assertTrue(ex.getMessage().contains("already been fulfilled") || ex.getMessage().contains("INVALID"),
                "异常消息应包含履约失败原因，实际: " + ex.getMessage());

        StubGraphqlClient missing = new StubGraphqlClient("2026-07", parse("{\"data\":{\"fulfillmentCreate\":null}}"));
        assertThrows(IOException.class, () -> missing.createFulfillment("gid://shopify/FulfillmentOrder/99", null, null, null, false));

        StubGraphqlClient ok = new StubGraphqlClient("2026-07", parse(
                "{\"data\":{\"fulfillmentCreate\":{\"fulfillment\":{\"id\":\"gid://shopify/Fulfillment/1\",\"status\":\"SUCCESS\"},\"userErrors\":[]}}}"));
        assertDoesNotThrow(() -> ok.createFulfillment("gid://shopify/FulfillmentOrder/99", "SF", "SF123456", "https://sf.example.com", true));
    }

    @Test
    void productionDomainValidationStillEnforcesMyshopifyHttpsBoundary() {
        assertThrows(IllegalArgumentException.class, () -> new ShopifyAdminClient("evil.example.com", "tok", "2026-07"));
        assertThrows(IllegalArgumentException.class, () -> new ShopifyAdminClient("shop.myshopify.com.evil.com", "tok", "2026-07"));
    }
}
