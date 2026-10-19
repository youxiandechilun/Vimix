package com.vimix.admin.controller;

import com.vimix.admin.model.DashboardModels.Dashboard;
import com.vimix.admin.service.AdminDashboardService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 所有已登录管理员可进入首页；各数据分区由服务按原有权限单独授权。 */
@RestController
@RequestMapping("/api/admin/dashboard")
public class DashboardController {

    private final AdminDashboardService dashboard;

    public DashboardController(AdminDashboardService dashboard) {
        this.dashboard = dashboard;
    }

    @GetMapping
    public ApiResponse<Dashboard> overview(AdminPrincipal admin, @RequestParam(defaultValue = "14") int days,
            @RequestParam(defaultValue = "true") boolean includeDev) {
        return ApiResponse.ok(dashboard.overview(admin, days, includeDev));
    }
}
