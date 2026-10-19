package com.vimix.admin.controller;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.admin.service.AdminBillingService;
import com.vimix.admin.service.AdminCommerceService;
import com.vimix.admin.service.AdminModelService;
import com.vimix.admin.service.AdminOpsService;
import com.vimix.admin.service.AdminUsageService;
import com.vimix.admin.service.AdminUserService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.common.web.PageResult;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AdminDateFiltersControllerTest {
    private final AdminPrincipal admin = new AdminPrincipal(1, "测试管理员", Set.of("credits"));
    private final AdminUsageService usage = mock(AdminUsageService.class);
    private final AdminOpsService operations = mock(AdminOpsService.class);

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new AdminUsageController(usage), new AdminController(mock(AdminAuthService.class),
                mock(AdminUserService.class), mock(AdminCommerceService.class), mock(AdminModelService.class), operations,
                mock(AdminBillingService.class)))
                .setCustomArgumentResolvers(new PrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void invalidCalendarDatesAreRejectedBeforeBothServices() throws Exception {
        MockMvc mvc = mvc();
        for (String path : List.of("/api/admin/orders", "/api/admin/usage-records")) {
            for (String invalid : List.of("2026-02-30", "not-a-date", "2026-10-19T00:00:00Z")) {
                mvc.perform(get(path).requestAttr(AuthInterceptor.ADMIN_ATTR, admin).param("startDate", invalid))
                        .andExpect(status().isBadRequest());
            }
        }
        verifyNoInteractions(usage, operations);
    }

    @Test
    void leapDatesBindAsLocalDatesAndBlankValuesRemainUnfiltered() throws Exception {
        LocalDate date = LocalDate.of(2024, 2, 29);
        when(usage.search(admin, null, null, null, 1, 20, date, date)).thenReturn(new PageResult<>(List.of(), 0, 1, 20));
        when(operations.orders(admin, null, null, 1, 20, null, null)).thenReturn(new PageResult<>(List.of(), 0, 1, 20));
        MockMvc mvc = mvc();
        mvc.perform(get("/api/admin/usage-records").requestAttr(AuthInterceptor.ADMIN_ATTR, admin)
                .param("startDate", "2024-02-29").param("endDate", "2024-02-29")).andExpect(status().isOk());
        mvc.perform(get("/api/admin/orders").requestAttr(AuthInterceptor.ADMIN_ATTR, admin)
                .param("startDate", "").param("endDate", "")).andExpect(status().isOk());
        verify(usage).search(admin, null, null, null, 1, 20, date, date);
        verify(operations).orders(admin, null, null, 1, 20, null, null);
    }
}
