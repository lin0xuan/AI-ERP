package com.aierp.erp.service;

import com.aierp.service.order.OrderCursor;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

class OrderCursorTest {
    @Test void cursorRoundTripKeepsCreateTimeAndId() {
        LocalDateTime time = LocalDateTime.of(2026, 12, 18, 9, 30, 15, 123_000_000);
        String token = OrderCursor.encode(time, 9007199254740993L);
        var decoded = OrderCursor.decode(token);
        assertNotNull(decoded);
        assertEquals(time, decoded.createTime());
        assertEquals(9007199254740993L, decoded.id());
    }

    @Test void nullCreateTimeIsSupportedAndBlankMeansFirstPage() {
        assertNull(OrderCursor.decode(null));
        assertNull(OrderCursor.decode("  "));
        var decoded = OrderCursor.decode(OrderCursor.encode(null, 42));
        assertNotNull(decoded);
        assertNull(decoded.createTime());
        assertEquals(42, decoded.id());
    }

    @Test void forgedOrCorruptedCursorIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> OrderCursor.decode("not-base64!!"));
        assertThrows(IllegalArgumentException.class, () -> OrderCursor.decode("aGVsbG8"));
        String badId = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("v1|1700000000000|0".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> OrderCursor.decode(badId));
        assertThrows(IllegalArgumentException.class, () -> OrderCursor.encode(null, 0));
        String tooLong = "a".repeat(200);
        assertThrows(IllegalArgumentException.class, () -> OrderCursor.decode(tooLong));
    }
}