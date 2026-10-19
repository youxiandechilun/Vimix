package com.vimix.admin.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.vimix.admin.service.AdminUserDeletionService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GlobalExceptionHandler;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AdminUserDeletionControllerTest {
    private final AdminUserDeletionService service = mock(AdminUserDeletionService.class);
    private final AdminPrincipal admin = new AdminPrincipal(1, "测试管理员", Set.of("users"));
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AdminUserDeletionController(service))
            .setCustomArgumentResolvers(new PrincipalArgumentResolver())
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    void deleteAcceptsReasonJsonAndReturnsNullDataInStandardEnvelope() throws Exception {
        mvc.perform(delete("/api/admin/users/7").requestAttr(AuthInterceptor.ADMIN_ATTR, admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"清理测试账号\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data").value(nullValue()));
        verify(service).delete(admin, 7, "清理测试账号");
    }

    @Test
    void missingAuthenticationAndMalformedBodyNeverReachService() throws Exception {
        mvc.perform(delete("/api/admin/users/7").contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"清理\"}")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/admin/users/7").requestAttr(AuthInterceptor.ADMIN_ATTR, admin)
                .contentType(MediaType.APPLICATION_JSON).content("{")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void referenceConflictUsesHttp409AndChineseExplanation() throws Exception {
        doThrow(new BusinessException(ErrorCode.CONFLICT, "该用户存在订单记录，无法删除，可停用用户"))
                .when(service).delete(admin, 7, "清理");
        mvc.perform(delete("/api/admin/users/7").requestAttr(AuthInterceptor.ADMIN_ATTR, admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"清理\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.message").value("该用户存在订单记录，无法删除，可停用用户"));
    }
}
