package com.aierp.common;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

import org.springframework.util.StringUtils;

public class DateHelper {
    public record DateRange(String startTime, String endTime) {}

    /** 统一处理页面日期范围；只有一端有效时按单日查询，两端都无效则不参与查询。 */
    public static DateRange normalizeDateRange(String startTime, String endTime) {
        boolean hasStart = StringUtils.hasText(startTime) && isValidDate(startTime);
        boolean hasEnd = StringUtils.hasText(endTime) && isValidDate(endTime);
        String start = hasStart ? startTime : (hasEnd ? endTime : null);
        String end = hasEnd ? endTime : start;
        return new DateRange(start, end);
    }
    public static boolean isValidDate(String dateStr) {
        try {
            LocalDate.parse(dateStr, DateTimeFormatter.ISO_LOCAL_DATE);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }
}
