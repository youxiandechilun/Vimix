package com.vimix.admin.model;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class AdminDateRangeTest {
    @Test
    void sameDayIncludesItsBeijingMidnightAndExcludesTheNextMidnight() {
        var range = AdminDateRange.of(LocalDate.of(2026, 10, 19), LocalDate.of(2026, 10, 19));
        assertEquals(Instant.parse("2026-10-18T16:00:00Z"), range.startInclusive());
        assertEquals(Instant.parse("2026-10-19T16:00:00Z"), range.endExclusive());
    }

    @Test
    void leapDayAndSingleSidedFiltersKeepCalendarMeaning() {
        var leap = AdminDateRange.of(LocalDate.of(2024, 2, 29), LocalDate.of(2024, 2, 29));
        assertEquals(Instant.parse("2024-02-28T16:00:00Z"), leap.startInclusive());
        assertEquals(Instant.parse("2024-02-29T16:00:00Z"), leap.endExclusive());
        assertNull(AdminDateRange.of(null, null).startInclusive());
        assertNull(AdminDateRange.of(null, null).endExclusive());
        assertNull(AdminDateRange.of(null, LocalDate.of(2026, 10, 19)).startInclusive());
        assertNull(AdminDateRange.of(LocalDate.of(2026, 10, 19), null).endExclusive());
    }

    @Test
    void reversedDatesAndOutOfProtocolYearsAreBadRequests() {
        for (LocalDate[] dates : new LocalDate[][] {
                { LocalDate.of(2026, 10, 20), LocalDate.of(2026, 10, 19) },
                { LocalDate.MIN, null }, { null, LocalDate.MAX }, { LocalDate.of(999, 12, 31), null },
                { null, LocalDate.of(10000, 1, 1) }, { null, LocalDate.of(9999, 12, 31) } }) {
            assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class,
                    () -> AdminDateRange.of(dates[0], dates[1])).code());
        }
    }
}
