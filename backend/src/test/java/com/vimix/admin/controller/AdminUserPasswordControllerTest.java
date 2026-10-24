package com.vimix.admin.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.vimix.admin.service.AdminUserPasswordService;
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

class AdminUserPasswordControllerTest {
    private final AdminUserPasswordService service = mock(AdminUserPasswordService.class);
    private final AdminPrincipal admin = new AdminPrincipal(1, "测试管理员", Set.of("users"));
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AdminUserPasswordController(service))
            .setCustomArgumentResolvers(new PrincipalArgumentResolver())
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    void resetAcceptsPasswordAndReasonAndReturnsNoCredentials() throws Exception {
        mvc.perform(post("/api/admin/users/7/password").requestAttr(AuthInterceptor.ADMIN_ATTR, admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newPassword\":\"Changed123\",\"reason\":\"协助找回账号\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data").value(nullValue()))
                .andExpect(jsonPath("$.newPassword").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
        verify(service).resetPassword(admin, 7, "Changed123", "协助找回账号");
    }

    @Test
    void missingAuthenticationMalformedBodyAndInvalidPathNeverReachService() throws Exception {
        mvc.perform(post("/api/admin/users/7/password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"newPassword\":\"Changed123\",\"reason\":\"协助找回账号\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/users/7/password").requestAttr(AuthInterceptor.ADMIN_ATTR, admin)
                .contentType(MediaType.APPLICATION_JSON).content("{")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/users/invalid/password").requestAttr(AuthInterceptor.ADMIN_ATTR, admin)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void businessFailuresPreserveTheirHttpStatusAndStableCode() throws Exception {
        for (ErrorCode code : new ErrorCode[] { ErrorCode.FORBIDDEN, ErrorCode.NOT_FOUND, ErrorCode.CONFLICT }) {
            doThrow(new BusinessException(code)).when(service).resetPassword(admin, 7, "Changed123", "协助找回账号");
            mvc.perform(post("/api/admin/users/7/password").requestAttr(AuthInterceptor.ADMIN_ATTR, admin)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"newPassword\":\"Changed123\",\"reason\":\"协助找回账号\"}"))
                    .andExpect(status().is(code.status().value())).andExpect(jsonPath("$.code").value(code.name()));
        }
    }
}
