package com.vimix.admin.controller;

import com.vimix.admin.service.AdminUserDeletionService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.ApiResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/users")
public class AdminUserDeletionController {
    public record DeleteRequest(String reason) {
    }

    private final AdminUserDeletionService users;

    public AdminUserDeletionController(AdminUserDeletionService users) {
        this.users = users;
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(AdminPrincipal admin, @PathVariable long id, @RequestBody DeleteRequest request) {
        users.delete(admin, id, request == null ? null : request.reason());
        return ApiResponse.ok(null);
    }
}
