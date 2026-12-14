package com.aierp.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DateHelperTest {

    @Test
    void keepsValidRange() {
        DateHelper.DateRange range = DateHelper.normalizeDateRange("2026-12-01", "2026-12-14");
        assertEquals("2026-12-01", range.startTime());
        assertEquals("2026-12-14", range.endTime());
    }

    @Test
    void blankEndFallsBackToStart() {
        DateHelper.DateRange range = DateHelper.normalizeDateRange("2026-12-01", "");
        assertEquals("2026-12-01", range.startTime());
        assertEquals("2026-12-01", range.endTime());
    }

    @Test
    void invalidEndDoesNotBecomeQueryCondition() {
        DateHelper.DateRange range = DateHelper.normalizeDateRange("2026-12-01", "2026-13-40");
        assertEquals("2026-12-01", range.startTime());
        assertEquals("2026-12-01", range.endTime());
    }

    @Test
    void invalidStartFallsBackToEndAsSingleDay() {
        DateHelper.DateRange range = DateHelper.normalizeDateRange("not-a-date", "2026-12-14");
        assertEquals("2026-12-14", range.startTime());
        assertEquals("2026-12-14", range.endTime());
    }

    @Test
    void blankRangeStaysNull() {
        DateHelper.DateRange range = DateHelper.normalizeDateRange(null, " ");
        assertNull(range.startTime());
        assertNull(range.endTime());
    }
}