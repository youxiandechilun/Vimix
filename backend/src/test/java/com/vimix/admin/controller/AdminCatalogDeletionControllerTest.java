package com.vimix.admin.controller;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.vimix.admin.service.AdminCatalogDeletionService;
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

class AdminCatalogDeletionControllerTest {
    private final AdminPrincipal admin = new AdminPrincipal(1, "管理员", Set.of("plans", "models"));
    private final AdminCatalogDeletionService service = mock(AdminCatalogDeletionService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AdminCatalogDeletionController(service))
            .setCustomArgumentResolvers(new PrincipalArgumentResolver())
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    void allDeleteRoutesAcceptJsonAndReturnNullData() throws Exception {
        for (String resource : new String[] { "plan-versions", "package-versions", "models" }) {
            mvc.perform(delete("/api/admin/" + resource + "/7").requestAttr(AuthInterceptor.ADMIN_ATTR, admin)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"清理误建记录\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("OK"))
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("\"data\":null")));
        }
        verify(service).deletePlanVersion(admin, 7, "清理误建记录");
        verify(service).deletePackageVersion(admin, 7, "清理误建记录");
        verify(service).deleteModel(admin, 7, null);
    }

    @Test
    void modelDeletionAcceptsAnEmptyObjectOrNoBody() throws Exception {
        mvc.perform(delete("/api/admin/models/7").requestAttr(AuthInterceptor.ADMIN_ATTR, admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("OK"));
        mvc.perform(delete("/api/admin/models/7").requestAttr(AuthInterceptor.ADMIN_ATTR, admin)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("OK"));
        verify(service, times(2)).deleteModel(admin, 7, null);
    }

    @Test
    void conflictAndForbiddenAreExposedAsStableBusinessResponses() throws Exception {
        doThrow(new BusinessException(ErrorCode.CONFLICT, "该模型仍有正在执行的任务，请待任务结束后删除"))
                .when(service).deleteModel(admin, 7, null);
        mvc.perform(delete("/api/admin/models/7").requestAttr(AuthInterceptor.ADMIN_ATTR, admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"清理\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.message").value("该模型仍有正在执行的任务，请待任务结束后删除"));
    }
}
