package com.aierp.erp.config;

import com.aierp.model.entity.ErpPurchaseOrderShip;
import com.aierp.model.request.PurchaseOrderOptionRequest;
import com.aierp.model.request.PurchaseOrderStockInBo;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * H-04 / MH-03 关联门禁：全局 LocalDateTime 宽松反序列化在 3 个真实采购接口 DTO 上可用，
 * 且严格拒绝不存在的日历日期，空值安全转 null，时区统一按 GMT+8。
 */
class JacksonLocalDateTimeConfigTest {

    private JsonMapper newMapper() {
        JsonMapper.Builder builder = JsonMapper.builder().findAndAddModules();
        new JacksonLocalDateTimeConfig().lenientLocalDateTimeCustomizer().customize(builder);
        return builder.build();
    }

    @Test
    void confirmReceiptShipEntityParsesSpaceDateOnlyAndIsoStrings() throws Exception {
        assertNotNull(JacksonLocalDateTimeConfig.class.getAnnotation(Configuration.class), "Jackson 配置类必须带 @Configuration 才能被组件扫描装配");
        JsonMapper mapper = newMapper();

        ErpPurchaseOrderShip s1 = mapper.readValue(
                "{\"shipTime\":\"2026-12-31 10:20:30\",\"receiptTime\":\"2026-12-31\"}", ErpPurchaseOrderShip.class);
        assertEquals(LocalDateTime.of(2026, 12, 31, 10, 20, 30), s1.getShipTime());
        assertEquals(LocalDateTime.of(2026, 12, 31, 0, 0, 0), s1.getReceiptTime());

        ErpPurchaseOrderShip s2 = mapper.readValue(
                "{\"shipTime\":\"2026-12-31T10:20:30.123\",\"receiptTime\":\"2026-12-31 10:20:30.123\"}", ErpPurchaseOrderShip.class);
        assertEquals(LocalDateTime.of(2026, 12, 31, 10, 20, 30, 123_000_000), s2.getShipTime());
        assertEquals(LocalDateTime.of(2026, 12, 31, 10, 20, 30, 123_000_000), s2.getReceiptTime());
    }

    @Test
    void optionRequestAndStockInBoParseDateOnlyAndMinutePrecision() throws Exception {
        JsonMapper mapper = newMapper();

        PurchaseOrderOptionRequest opt1 = mapper.readValue("{\"supplierDeliveryTime\":\"2026-12-31\"}", PurchaseOrderOptionRequest.class);
        assertEquals(LocalDateTime.of(2026, 12, 31, 0, 0), opt1.getSupplierDeliveryTime());
        PurchaseOrderOptionRequest opt2 = mapper.readValue("{\"supplierDeliveryTime\":\"2026-12-31 08:30\"}", PurchaseOrderOptionRequest.class);
        assertEquals(LocalDateTime.of(2026, 12, 31, 8, 30), opt2.getSupplierDeliveryTime());

        PurchaseOrderStockInBo bo1 = mapper.readValue("{\"receiptTime\":\"2026-12-31\"}", PurchaseOrderStockInBo.class);
        assertEquals(LocalDateTime.of(2026, 12, 31, 0, 0), bo1.getReceiptTime());
        PurchaseOrderStockInBo bo2 = mapper.readValue("{\"receiptTime\":\"2026-12-31 00:00:00\"}", PurchaseOrderStockInBo.class);
        assertEquals(LocalDateTime.of(2026, 12, 31, 0, 0), bo2.getReceiptTime());
    }

    @Test
    void invalidCalendarDatesAndGarbageStringsAreRejected() {
        JsonMapper mapper = newMapper();
        for (String bad : new String[]{"2026-02-30", "2026-13-01", "2026-12-31abc", "not-a-date"}) {
            String json = "{\"receiptTime\":\"" + bad + "\"}";
            JacksonException ex = assertThrows(JacksonException.class,
                    () -> mapper.readValue(json, PurchaseOrderStockInBo.class),
                    "非法日期字符串必须报错而非静默写入：" + bad);
            assertNotNull(ex.getMessage());
        }
        assertThrows(JacksonException.class,
                () -> mapper.readValue("{\"receiptTime\":{}}", PurchaseOrderStockInBo.class),
                "对象类型传给 LocalDateTime 必须拒绝");
    }

    @Test
    void blankAndNullValuesBecomeNullWithoutBreakingOtherFields() throws Exception {
        JsonMapper mapper = newMapper();
        ErpPurchaseOrderShip s = mapper.readValue(
                "{\"shipTime\":\"2026-12-31 09:00:00\",\"receiptTime\":\"   \"}", ErpPurchaseOrderShip.class);
        assertEquals(LocalDateTime.of(2026, 12, 31, 9, 0), s.getShipTime());
        assertNull(s.getReceiptTime(), "空字符串收货时间应安全转为 null");

        ErpPurchaseOrderShip s2 = mapper.readValue("{\"receiptTime\":null}", ErpPurchaseOrderShip.class);
        assertNull(s2.getReceiptTime());
        ErpPurchaseOrderShip s3 = mapper.readValue("{\"receiptTime\":\"\"}", ErpPurchaseOrderShip.class);
        assertNull(s3.getReceiptTime());
    }

    @Test
    void explicitOffsetAndEpochMillisUseGmtPlusEight() throws Exception {
        JsonMapper mapper = newMapper();
        ErpPurchaseOrderShip s = mapper.readValue("{\"receiptTime\":\"2026-12-31T16:00:00Z\"}", ErpPurchaseOrderShip.class);
        assertEquals(LocalDateTime.of(2027, 1, 1, 0, 0), s.getReceiptTime(), "UTC 16:00 对应 GMT+8 次日 00:00");

        long epochMilli = Instant.parse("2026-12-31T16:00:00Z").toEpochMilli();
        ErpPurchaseOrderShip s2 = mapper.readValue("{\"receiptTime\":" + epochMilli + "}", ErpPurchaseOrderShip.class);
        assertEquals(LocalDateTime.of(2027, 1, 1, 0, 0), s2.getReceiptTime());
    }
}
