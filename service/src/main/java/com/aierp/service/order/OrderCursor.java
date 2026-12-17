package com.aierp.service.order;

import com.aierp.model.entity.OOrder;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;

/** 订单游标：按 (create_time, id) 降序定位，token 只含业务时间与主键，可校验不可注入。 */
public record OrderCursor(LocalDateTime createTime, long id) {
    private static final ZoneOffset ZONE = ZoneOffset.ofHours(8);
    private static final int MAX_TOKEN_LENGTH = 160;

    public static String encode(LocalDateTime createTime, long id) {
        if (id <= 0) throw new IllegalArgumentException("游标主键无效");
        String millis = createTime == null ? "" : String.valueOf(createTime.toInstant(ZONE).toEpochMilli());
        String raw = "v1|" + millis + "|" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static String encode(OOrder order) {
        try {
            return encode(order.getCreateTime(), Long.parseLong(order.getId()));
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("订单主键无效");
        }
    }

    /** blank token 表示第一页，返回 null。 */
    public static OrderCursor decode(String token) {
        if (token == null || token.isBlank()) return null;
        if (token.length() > MAX_TOKEN_LENGTH) throw invalid();
        try {
            String raw = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            String[] parts = raw.split("\\|", -1);
            if (parts.length != 3 || !"v1".equals(parts[0])) throw invalid();
            long id = Long.parseLong(parts[2]);
            if (id <= 0) throw invalid();
            LocalDateTime createTime = parts[1].isEmpty() ? null
                    : Instant.ofEpochMilli(Long.parseLong(parts[1])).atOffset(ZONE).toLocalDateTime();
            return new OrderCursor(createTime, id);
        } catch (IllegalArgumentException ex) {
            if (ex.getMessage() != null && ex.getMessage().startsWith("游标")) throw ex;
            throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("游标格式无效，请从第一页重新查询");
    }
}