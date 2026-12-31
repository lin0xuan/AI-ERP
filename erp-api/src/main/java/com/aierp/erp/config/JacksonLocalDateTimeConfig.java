package com.aierp.erp.config;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 全局宽松的 LocalDateTime 反序列化配置（Spring Boot 4 / Jackson 3）。
 * 采购确认收货、更新采购状态、采购生成入库单等接口的 LocalDateTime 字段可能收到：
 *   1. yyyy-MM-dd HH:mm:ss（可带毫秒）
 *   2. yyyy-MM-dd HH:mm
 *   3. yyyy-MM-dd（纯日期选择器，自动补齐当日 00:00:00）
 *   4. ISO yyyy-MM-ddTHH:mm:ss（及带时区偏移的 ISO 字符串）
 * 同时保持非法日历日期（如 2 月 30 日、13 月）拒绝报错，绝不静默滚动成其他日期。
 */
@Configuration
public class JacksonLocalDateTimeConfig {

    private static final ZoneOffset SERVER_OFFSET = ZoneOffset.ofHours(8);

    @Bean
    public JsonMapperBuilderCustomizer lenientLocalDateTimeCustomizer() {
        return builder -> builder
                .addModule(lenientLocalDateTimeModule())
                .defaultTimeZone(TimeZone.getTimeZone("GMT+8"));
    }

    public static JacksonModule lenientLocalDateTimeModule() {
        return new SimpleModule("aierp-lenient-local-datetime")
                .addDeserializer(LocalDateTime.class, new LenientLocalDateTimeDeserializer());
    }

    public static class LenientLocalDateTimeDeserializer extends StdDeserializer<LocalDateTime> {
        private static final long serialVersionUID = 1L;

        private static final DateTimeFormatter F_SPACE_SEC = new DateTimeFormatterBuilder()
                .appendPattern("uuuu-MM-dd HH:mm:ss")
                .optionalStart()
                .appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true)
                .optionalEnd()
                .toFormatter(Locale.ROOT)
                .withResolverStyle(ResolverStyle.STRICT);

        private static final DateTimeFormatter F_SPACE_MIN = new DateTimeFormatterBuilder()
                .appendPattern("uuuu-MM-dd HH:mm")
                .toFormatter(Locale.ROOT)
                .withResolverStyle(ResolverStyle.STRICT);

        private static final DateTimeFormatter F_DATE_ONLY = new DateTimeFormatterBuilder()
                .appendPattern("uuuu-MM-dd")
                .toFormatter(Locale.ROOT)
                .withResolverStyle(ResolverStyle.STRICT);

        protected LenientLocalDateTimeDeserializer() {
            super(LocalDateTime.class);
        }

        @Override
        public LocalDateTime deserialize(JsonParser p, DeserializationContext ctxt) throws JacksonException {
            JsonToken token = p.currentToken() != null ? p.currentToken() : p.nextToken();
            if (token == null || token == JsonToken.VALUE_NULL) {
                return null;
            }
            if (token == JsonToken.VALUE_NUMBER_INT) {
                long epochMilli = p.getLongValue();
                return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMilli), SERVER_OFFSET);
            }
            if (token == JsonToken.VALUE_STRING) {
                String text = p.getValueAsString("");
                if (text == null || text.trim().isEmpty()) {
                    return null;
                }
                String s = text.trim();
                LocalDateTime parsed = tryParse(s);
                if (parsed != null) {
                    return parsed;
                }
                return (LocalDateTime) ctxt.handleWeirdStringValue(LocalDateTime.class, text,
                        "无法解析日期时间，支持 yyyy-MM-dd HH:mm:ss、yyyy-MM-dd HH:mm、yyyy-MM-dd 或 ISO 格式");
            }
            return (LocalDateTime) ctxt.handleUnexpectedToken(LocalDateTime.class, p);
        }

        private LocalDateTime tryParse(String s) {
            try {
                return LocalDateTime.parse(s, F_SPACE_SEC);
            } catch (RuntimeException ignored) {
            }
            try {
                return LocalDateTime.parse(s, F_SPACE_MIN);
            } catch (RuntimeException ignored) {
            }
            try {
                LocalDate d = LocalDate.parse(s, F_DATE_ONLY);
                return d.atTime(LocalTime.MIDNIGHT);
            } catch (RuntimeException ignored) {
            }
            try {
                return LocalDateTime.parse(s, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            } catch (RuntimeException ignored) {
            }
            try {
                OffsetDateTime odt = OffsetDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
                return LocalDateTime.ofInstant(odt.toInstant(), SERVER_OFFSET);
            } catch (RuntimeException ignored) {
                return null;
            }
        }
    }
}
