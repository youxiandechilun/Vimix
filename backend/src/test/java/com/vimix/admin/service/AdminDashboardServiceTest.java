package com.vimix.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.mapper.AdminDashboardMapper;
import com.vimix.admin.mapper.AdminDashboardMapper.*;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AdminDashboardServiceTest {

    private final Instant now = Instant.parse("2026-10-18T16:00:00Z");
    private final Instant start = Instant.parse("2026-10-12T16:00:00Z");
    private final Instant end = Instant.parse("2026-10-19T16:00:00Z");
    private final AdminDashboardMapper mapper = mock(AdminDashboardMapper.class);
    private final AdminDashboardService service = new AdminDashboardService(mapper, Clock.fixed(now, ZoneOffset.UTC));

    private AdminPrincipal admin(String... permissions) {
        return new AdminPrincipal(1, "测试管理员", Set.of(permissions));
    }

    @Test
    void absentPermissionsDoNotQueryOrExposeAnySection() {
        var result = service.overview(admin("audit"), 7, false);
        assertNull(result.users());
        assertNull(result.commerce());
        assertNull(result.tasks());
        assertNull(result.models());
        verifyNoInteractions(mapper);
    }

    @Test
    void dayWindowUsesShanghaiDateAndReturnsContinuousZeroFilledDays() {
        when(mapper.users(start, end, false)).thenReturn(new UserTotals(10, 9, 2));
        when(mapper.userTrend(start, end, false))
                .thenReturn(List.of(new UserDaily(LocalDate.of(2026, 10, 19), 2)));
        var result = service.overview(admin("users"), 7, false);
        assertEquals(LocalDate.of(2026, 10, 13), result.meta().startDate());
        assertEquals(LocalDate.of(2026, 10, 19), result.meta().endDate());
        assertEquals("Asia/Shanghai", result.meta().timeZone());
        assertEquals(now, result.meta().generatedAt());
        assertFalse(result.meta().includeDev());
        assertEquals(7, result.users().trend().size());
        assertEquals(0, result.users().trend().getFirst().count());
        assertEquals(2, result.users().trend().getLast().count());
        verify(mapper).users(start, end, false);
        verify(mapper).userTrend(start, end, false);
        verifyNoMoreInteractions(mapper);
    }

    @Test
    void ordersPreserveMinorUnitsAndFillDaysWithNoActivity() {
        when(mapper.orders(start, end, true)).thenReturn(new OrderTotals(3, 2, 1299));
        when(mapper.orderTrend(start, end, true))
                .thenReturn(List.of(new OrderDaily(LocalDate.of(2026, 10, 14), 1, 0)));
        when(mapper.creditedTrend(start, end, true))
                .thenReturn(List.of(new OrderDaily(LocalDate.of(2026, 10, 14), 0, 1299)));
        when(mapper.orderStatuses(start, end, true)).thenReturn(List.of(new GroupCount("CREDITED", 2)));
        var commerce = service.overview(admin("credits"), 7, true).commerce();
        assertEquals("CNY", commerce.currency());
        assertEquals(1299, commerce.creditedAmountMinor());
        assertEquals(1299, commerce.orderTrend().get(1).creditedAmountMinor());
        assertEquals(0, commerce.orderTrend().getLast().creditedAmountMinor());
        assertEquals("CREDITED", commerce.statuses().getFirst().code());
        verifyNoMoreInteractionsExceptOrderQueries();
    }

    private void verifyNoMoreInteractionsExceptOrderQueries() {
        verify(mapper).orders(start, end, true);
        verify(mapper).orderTrend(start, end, true);
        verify(mapper).creditedTrend(start, end, true);
        verify(mapper).orderStatuses(start, end, true);
        verifyNoMoreInteractions(mapper);
    }

    @Test
    void taskSuccessRateUsesConfirmedFinalStatesAndRoundsToOneDecimal() {
        when(mapper.tasks(start, end, true)).thenReturn(new TaskTotals(7, 2, 1, 1, 6));
        when(mapper.taskTrend(start, end, true)).thenReturn(List.of());
        when(mapper.taskTypes(start, end, true)).thenReturn(List.of());
        when(mapper.taskStatuses(start, end, true)).thenReturn(List.of());
        var tasks = service.overview(admin("tasks"), 7, true).tasks();
        assertEquals(new BigDecimal("33.3"), tasks.successRate());
        assertEquals(7, tasks.trend().size());
        assertEquals(0, tasks.trend().getLast().total());
    }

    @Test
    void emptyConfirmedTaskSampleHasNoSuccessRate() {
        when(mapper.tasks(any(), any(), anyBoolean())).thenReturn(new TaskTotals(2, 0, 0, 1, 0));
        when(mapper.taskTrend(any(), any(), anyBoolean())).thenReturn(List.of());
        when(mapper.taskTypes(any(), any(), anyBoolean())).thenReturn(List.of());
        when(mapper.taskStatuses(any(), any(), anyBoolean())).thenReturn(List.of());
        assertNull(service.overview(admin("tasks"), 30, true).tasks().successRate());
    }

    @Test
    void modelPermissionsDoNotGrantAnyOtherSection() {
        when(mapper.models(false)).thenReturn(new ModelTotals(4, 2));
        when(mapper.modelKinds(false)).thenReturn(List.of(new GroupCount("TEXT", 4)));
        var result = service.overview(admin("models"), 14, false);
        assertEquals(4, result.models().total());
        assertNull(result.users());
        assertNull(result.commerce());
        assertNull(result.tasks());
        verify(mapper).models(false);
        verify(mapper).modelKinds(false);
        verifyNoMoreInteractions(mapper);
    }

    @Test
    void unsupportedDayCountsFailBeforeAnyQuery() {
        for (int days : List.of(-1, 0, 1, 8, 31, Integer.MAX_VALUE)) {
            var error = assertThrows(BusinessException.class, () -> service.overview(admin("users"), days, true));
            assertEquals(ErrorCode.BAD_REQUEST, error.code());
        }
        verifyNoInteractions(mapper);
    }
}
