package com.aierp.open.amazon;

import com.alibaba.fastjson2.JSONObject;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Amazon SP-API 客户端真实报文与回环 HTTP 契约测试（BUG-115 / BUG-116）。
 * 全部通过本地 HttpServer(127.0.0.1:0) 或纯内存方法调用执行，不访问任何外部平台。
 * 官方模型依据：models/orders-api-model/listings-items-api-model（amzn/selling-partner-api-models）。
 */
class AmazonSpApiClientContractTest {

    private HttpServer server;
    private String serverBase;
    private final List<String> serverPaths = new CopyOnWriteArrayList<>();
    private final List<String> serverTokens = new CopyOnWriteArrayList<>();
    private final List<String> serverMethods = new CopyOnWriteArrayList<>();
    private final List<String> serverQueries = new CopyOnWriteArrayList<>();
    private volatile String stubResponseBody = "{}";
    private volatile int stubStatusCode = 200;
    private final List<String> cacheKeysAdded = new ArrayList<>();

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            serverMethods.add(exchange.getRequestMethod());
            serverPaths.add(exchange.getRequestURI().getRawPath());
            serverTokens.add(exchange.getRequestHeaders().getFirst("x-amz-access-token"));
            serverQueries.add(exchange.getRequestURI().getRawQuery());
            byte[] bytes = stubResponseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(stubStatusCode, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        serverBase = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() throws Exception {
        if (server != null) server.stop(0);
        Field f = AmazonSpApiClient.class.getDeclaredField("TOKENS");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> tokens = (Map<String, Object>) f.get(null);
        for (String k : cacheKeysAdded) tokens.remove(k);
    }

    @SuppressWarnings("unchecked")
    private void seedTokenCache(String clientId, String refreshToken, String tokenValue) throws Exception {
        Field f = AmazonSpApiClient.class.getDeclaredField("TOKENS");
        f.setAccessible(true);
        Map<String, Object> tokens = (Map<String, Object>) f.get(null);

        Class<?> cachedClass = Class.forName("com.aierp.open.amazon.AmazonSpApiClient$CachedToken");
        var ctor = cachedClass.getDeclaredConstructor(String.class, long.class);
        ctor.setAccessible(true);
        Object cached = ctor.newInstance(tokenValue, Instant.now().getEpochSecond() + 3600);

        String legacyKey = clientId + ":" + Integer.toHexString(refreshToken.hashCode());
        String shaKey = clientId + ":" + sha256Hex(refreshToken);
        tokens.put(legacyKey, cached);
        tokens.put(shaKey, cached);
        cacheKeysAdded.add(legacyKey);
        cacheKeysAdded.add(shaKey);
    }

    private static String sha256Hex(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Object invokePrivateStatic(String name, Class<?>[] types, Object... args) {
        try {
            Method m = AmazonSpApiClient.class.getDeclaredMethod(name, types);
            m.setAccessible(true);
            return m.invoke(null, args);
        } catch (NoSuchMethodException e) {
            fail("缺少方法 " + name);
            return null;
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) throw re;
            if (cause instanceof Error err) throw err;
            throw new IllegalStateException(cause);
        } catch (IllegalAccessException e) {
            fail("无法访问方法 " + name, e);
            return null;
        }
    }

    @Test
    void encodePathEncodesSlashInsideSkuAsSinglePathSegment() {
        Object encoded = invokePrivateStatic("encodePath", new Class<?>[]{String.class}, "ABC/RED");
        assertEquals("ABC%2FRED", encoded, "sellerSku 内含 / 时必须整体编码为 %2F，不能被当成路径分隔符截断");
        Object orderId = invokePrivateStatic("encodePath", new Class<?>[]{String.class}, "123-4567890-1234567");
        assertEquals("123-4567890-1234567", orderId, "常规订单号编码不应改变");
    }

    @Test
    @SuppressWarnings("unchecked")
    void tokenCacheDoesNotMixShopsWhenRefreshTokensShareHashCode() throws Exception {
        String refreshA = "Atzr|seller-Aa-refresh-token";
        String refreshB = "Atzr|seller-BB-refresh-token";
        assertEquals(refreshA.hashCode(), refreshB.hashCode(), "测试前提：构造出 String.hashCode 相同但值不同的两个 refreshToken");
        assertNotEquals(refreshA, refreshB);

        AmazonSpApiClient clientB = new AmazonSpApiClient(AmazonSpApiClient.ENDPOINT_NA, "shared-lwa-client", "secret", refreshB);

        // 模拟店铺 A 此前已缓存了 access_token，同时店铺 B 的 SHA-256 键缓存中存有它自己的 token。
        Field f = AmazonSpApiClient.class.getDeclaredField("TOKENS");
        f.setAccessible(true);
        Map<String, Object> tokens = (Map<String, Object>) f.get(null);
        Class<?> cachedClass = Class.forName("com.aierp.open.amazon.AmazonSpApiClient$CachedToken");
        var ctor = cachedClass.getDeclaredConstructor(String.class, long.class);
        ctor.setAccessible(true);
        long expires = Instant.now().getEpochSecond() + 3600;
        String legacySharedKey = "shared-lwa-client:" + Integer.toHexString(refreshA.hashCode());
        String shaKeyB = "shared-lwa-client:" + sha256Hex(refreshB);
        tokens.put(legacySharedKey, ctor.newInstance("Atza|TOKEN_OF_SHOP_A", expires));
        tokens.put(shaKeyB, ctor.newInstance("Atza|TOKEN_OF_SHOP_B", expires));
        cacheKeysAdded.add(legacySharedKey);
        cacheKeysAdded.add(shaKeyB);

        Method m = AmazonSpApiClient.class.getDeclaredMethod("accessToken");
        m.setAccessible(true);
        String tokenUsedForB = (String) m.invoke(clientB);

        assertEquals("Atza|TOKEN_OF_SHOP_B", tokenUsedForB,
                "相同 clientId 下 refreshToken.hashCode() 碰撞时绝不能串用其他店铺的 access_token");
    }

    @Test
    void endpointWhitelistSupportsOfficialSandboxAndLoopbackButRejectsCleartextRemote() {
        String sandboxNa = (String) assertDoesNotThrow(() ->
                invokePrivateStatic("normalizeEndpoint", new Class<?>[]{String.class}, "https://sandbox.sellingpartnerapi-na.amazon.com"),
                "Amazon 官方北美 sandbox 端点必须被允许");
        assertEquals("https://sandbox.sellingpartnerapi-na.amazon.com", sandboxNa);
        assertDoesNotThrow(() -> invokePrivateStatic("normalizeEndpoint", new Class<?>[]{String.class}, "https://sandbox.sellingpartnerapi-eu.amazon.com"));
        assertDoesNotThrow(() -> invokePrivateStatic("normalizeEndpoint", new Class<?>[]{String.class}, "https://sandbox.sellingpartnerapi-fe.amazon.com"));
        assertDoesNotThrow(() -> invokePrivateStatic("normalizeEndpoint", new Class<?>[]{String.class}, "http://127.0.0.1:23456"));

        // 安全红线：非回环明文 HTTP 与非 Amazon 主机仍必须拒绝（防 refresh_token 泄露/SSRF）
        assertThrows(RuntimeException.class, () -> invokePrivateStatic("normalizeEndpoint", new Class<?>[]{String.class}, "http://sellingpartnerapi-na.amazon.com"));
        assertThrows(RuntimeException.class, () -> invokePrivateStatic("normalizeEndpoint", new Class<?>[]{String.class}, "http://evil.example.com"));
        assertThrows(RuntimeException.class, () -> invokePrivateStatic("normalizeEndpoint", new Class<?>[]{String.class}, "https://evil.example.com"));
    }

    @Test
    void updateInventoryThrowsOnHttp200InvalidStatusAndErrorIssuesOverLoopbackHttp() throws Exception {
        stubResponseBody = "{\"sku\":\"SKU-1\",\"status\":\"INVALID\",\"submissionId\":\"sub-123\","
                + "\"issues\":[{\"code\":\"90220\",\"message\":\"Fulfillment availability quantity is invalid\","
                + "\"severity\":\"ERROR\",\"attributeName\":\"fulfillment_availability\"}]}";
        stubStatusCode = 200;

        String clientId = "cid-http-" + UUID.randomUUID();
        String refreshToken = "rt-http-" + UUID.randomUUID();
        AmazonSpApiClient client = new AmazonSpApiClient(AmazonSpApiClient.ENDPOINT_NA, clientId, "secret", refreshToken);
        seedTokenCache(clientId, refreshToken, "Atza|loopback-test-token");
        setField(client, "endpoint", serverBase);

        IOException ex = assertThrows(IOException.class, () -> client.updateInventory("SELLER1", "ATVPDKIKX0DER", "SKU-1", 15),
                "Amazon Listings 返回 HTTP 200 + status=INVALID + ERROR issues 时绝不能当作库存更新成功");
        assertTrue(ex.getMessage().contains("90220") || ex.getMessage().contains("INVALID") || ex.getMessage().contains("quantity is invalid"),
                "异常消息应包含 Amazon 业务拒绝原因，实际: " + ex.getMessage());

        assertEquals(List.of("PATCH"), serverMethods, "Listings 更新应发送真实 HTTP PATCH 到配置的 SP-API endpoint");
        assertTrue(serverPaths.get(0).startsWith("/listings/2021-08-01/items/SELLER1/"), "请求路径应符合官方 Listings Items 2021-08-01 格式: " + serverPaths.get(0));
        assertTrue(serverQueries.get(0).contains("marketplaceIds=ATVPDKIKX0DER"), "query 必须携带 marketplaceIds");
        assertEquals("Atza|loopback-test-token", serverTokens.get(0), "请求头必须携带缓存命中的 x-amz-access-token");
    }

    @Test
    void updateInventoryWithSlashInSellerSkuSendsFullEncodedSkuAndSucceedsWhenAccepted() throws Exception {
        stubResponseBody = "{\"sku\":\"ABC/RED\",\"status\":\"ACCEPTED\",\"submissionId\":\"sub-ok\","
                + "\"issues\":[{\"code\":\"W100\",\"message\":\"non-blocking notice\",\"severity\":\"WARNING\"}]}";
        stubStatusCode = 200;

        String clientId = "cid-http-" + UUID.randomUUID();
        String refreshToken = "rt-http-" + UUID.randomUUID();
        AmazonSpApiClient client = new AmazonSpApiClient(AmazonSpApiClient.ENDPOINT_NA, clientId, "secret", refreshToken);
        seedTokenCache(clientId, refreshToken, "Atza|loopback-test-token");
        setField(client, "endpoint", serverBase);

        JSONObject result = assertDoesNotThrow(() -> client.updateInventory("SELLER1", "ATVPDKIKX0DER", "ABC/RED", 20),
                "ACCEPTED（仅含 WARNING 提示）属于官方成功语义，不应误报异常");
        assertNotNull(result);
        assertEquals(1, serverPaths.size());
        assertEquals("/listings/2021-08-01/items/SELLER1/ABC%2FRED", serverPaths.get(0),
                "SKU 含 / 时发往 Amazon 的真实 HTTP 路径必须把斜杠作为 SKU 的一部分编码为 %2F，不能截断 SKU");
    }

    @Test
    void searchOrdersV2026SendsLastUpdatedBeforeAndPaginationTokenOverHttp() throws Exception {
        stubResponseBody = "{\"orders\":[],\"pagination\":{}}";
        stubStatusCode = 200;
        String clientId = "cid-orders-" + UUID.randomUUID();
        String refreshToken = "rt-orders-" + UUID.randomUUID();
        AmazonSpApiClient client = new AmazonSpApiClient(AmazonSpApiClient.ENDPOINT_NA, clientId, "secret", refreshToken);
        seedTokenCache(clientId, refreshToken, "Atza|orders-loopback-token");
        setField(client, "endpoint", serverBase);

        JSONObject result = client.searchOrders("ATVPDKIKX0DER", "2024-12-25T00:00:00Z", "2024-12-26T00:00:00Z", "tok-2", 50);

        assertNotNull(result);
        assertEquals(List.of("GET"), serverMethods, "searchOrders 必须发送真实 HTTP GET");
        assertEquals(List.of("/orders/2026-01-01/orders"), serverPaths);
        String rawQuery = serverQueries.get(0);
        assertEquals("2024-12-25T00:00:00Z", queryParam(rawQuery, "lastUpdatedAfter"));
        assertEquals("2024-12-26T00:00:00Z", queryParam(rawQuery, "lastUpdatedBefore"), "endTime 必须经 lastUpdatedBefore 传给 Amazon");
        assertEquals("tok-2", queryParam(rawQuery, "paginationToken"), "下一页游标必须以官方 paginationToken 参数传递");
        assertEquals("50", queryParam(rawQuery, "maxResultsPerPage"));
        String included = queryParam(rawQuery, "includedData");
        assertNotNull(included);
        assertTrue(included.contains("CANCELLATION") && included.contains("PAYMENT"));
    }

    @Test
    void searchOrdersLegacyFourArgOverloadOmitsLastUpdatedBeforeAndRejectsBeforeWithoutAfter() throws Exception {
        stubResponseBody = "{\"orders\":[]}";
        stubStatusCode = 200;
        String clientId = "cid-orders-legacy-" + UUID.randomUUID();
        String refreshToken = "rt-orders-legacy-" + UUID.randomUUID();
        AmazonSpApiClient client = new AmazonSpApiClient(AmazonSpApiClient.ENDPOINT_NA, clientId, "secret", refreshToken);
        seedTokenCache(clientId, refreshToken, "Atza|orders-legacy-token");
        setField(client, "endpoint", serverBase);

        client.searchOrders("ATVPDKIKX0DER", "2024-12-25T00:00:00Z", null, 50);

        assertEquals(1, serverQueries.size());
        assertEquals("2024-12-25T00:00:00Z", queryParam(serverQueries.get(0), "lastUpdatedAfter"));
        assertNull(queryParam(serverQueries.get(0), "lastUpdatedBefore"), "未传 endTime 时兼容重载不得带 lastUpdatedBefore");

        assertThrows(IllegalArgumentException.class, () -> client.searchOrders(
                "ATVPDKIKX0DER", null, "2024-12-26T00:00:00Z", null, 50),
                "官方约束：提供 lastUpdatedBefore 时必须同时提供 lastUpdatedAfter");
        assertEquals(1, serverPaths.size(), "参数不合法时必须在本地拒绝，不得向平台发送无效请求");
    }

    private static String queryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isEmpty()) return null;
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            String v = eq >= 0 ? pair.substring(eq + 1) : "";
            if (java.net.URLDecoder.decode(k, StandardCharsets.UTF_8).equals(key)) {
                return java.net.URLDecoder.decode(v, StandardCharsets.UTF_8);
            }
        }
        return null;
    }
}
