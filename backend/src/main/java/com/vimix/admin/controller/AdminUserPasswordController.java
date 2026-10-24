package com.vimix.admin.controller;

import com.vimix.admin.service.AdminUserPasswordService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.ApiResponse;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/users")
public class AdminUserPasswordController {
    public record ResetPasswordRequest(String newPassword, String reason) {
    }

    private final AdminUserPasswordService users;

    public AdminUserPasswordController(AdminUserPasswordService users) {
        this.users = users;
    }

    @PostMapping("/{id}/password")
    public ApiResponse<Void> resetPassword(AdminPrincipal admin, @PathVariable long id,
            @RequestBody ResetPasswordRequest request) {
        users.resetPassword(admin, id, request == null ? null : request.newPassword(),
                request == null ? null : request.reason());
        return ApiResponse.ok(null);
    }
}
