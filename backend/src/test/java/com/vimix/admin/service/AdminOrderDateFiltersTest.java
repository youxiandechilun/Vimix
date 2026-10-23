package com.vimix.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.account.mapper.VerificationMapper;
import com.vimix.account.service.MessageChannelService;
import com.vimix.account.service.MessageChannelCredentials;
import com.vimix.admin.mapper.AdminMapper;
import com.vimix.admin.mapper.AdminQueryMapper;
import com.vimix.agent.service.AgentHostClient;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.mapper.OrderMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AdminOrderDateFiltersTest {
    private final OrderMapper orders = mock(OrderMapper.class);
    private final AdminOpsService service = new AdminOpsService(mock(VerificationMapper.class), mock(AdminQueryMapper.class),
            mock(AdminMapper.class), orders, mock(AgentHostClient.class), mock(AdminAuthService.class),
            mock(VimixProperties.class), Clock.systemUTC(), mock(MessageChannelService.class), JsonMapper.builder().build(),
            mock(MessageChannelCredentials.class));
    private final AdminPrincipal admin = new AdminPrincipal(1, "测试管理员", Set.of("credits"));

    @Test
    void datesApplyToBothOrderPageAndCountAndOldCallsKeepNoDateFilter() {
        Instant start = Instant.parse("2026-10-18T16:00:00Z");
        Instant end = Instant.parse("2026-10-19T16:00:00Z");
        when(orders.searchByDate(7L, "CREDITED", start, end, 20, 20)).thenReturn(List.of());
        when(orders.countByDate(7L, "CREDITED", start, end)).thenReturn(0L);
        service.orders(admin, 7L, "CREDITED", 2, 20, LocalDate.of(2026, 10, 19), LocalDate.of(2026, 10, 19));
        verify(orders).searchByDate(7L, "CREDITED", start, end, 20, 20);
        verify(orders).countByDate(7L, "CREDITED", start, end);
        when(orders.searchByDate(null, null, null, null, 20, 0)).thenReturn(List.of());
        service.orders(admin, null, "", 1, 20);
        verify(orders).searchByDate(null, null, null, null, 20, 0);
        verify(orders).countByDate(null, null, null, null);
    }

    @Test
    void permissionsAndReversedDatesAreRejectedBeforeDatabaseAccess() {
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(BusinessException.class, () -> service.orders(
                new AdminPrincipal(2, "测试管理员", Set.of("users")), null, null, 1, 20)).code());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class, () -> service.orders(admin,
                null, null, 1, 20, LocalDate.of(2026, 10, 20), LocalDate.of(2026, 10, 19))).code());
        verifyNoInteractions(orders);
    }
}
