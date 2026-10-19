package com.vimix.admin.controller;

import com.vimix.admin.model.AdminUsageModels.Detail;
import com.vimix.admin.model.AdminUsageModels.Summary;
import com.vimix.admin.service.AdminUsageService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.PageResult;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/usage-records")
public class AdminUsageController {
    private final AdminUsageService usage;
    public AdminUsageController(AdminUsageService usage) { this.usage = usage; }

    @GetMapping
    public ApiResponse<PageResult<Summary>> search(AdminPrincipal admin, @RequestParam(required = false) String type,
            @RequestParam(required = false) String keyword, @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return ApiResponse.ok(usage.search(admin, type, keyword, status, page, pageSize, startDate, endDate));
    }

    @GetMapping("/{id}")
    public ApiResponse<Detail> detail(AdminPrincipal admin, @PathVariable long id) {
        return ApiResponse.ok(usage.detail(admin, id));
    }
}
