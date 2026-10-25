package com.vimix.admin.controller;

import com.vimix.admin.service.AdminCatalogDeletionService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.ApiResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin")
public class AdminCatalogDeletionController {
    public record DeleteRequest(String reason) { }
    private final AdminCatalogDeletionService service;

    public AdminCatalogDeletionController(AdminCatalogDeletionService service) { this.service = service; }

    @DeleteMapping("/plan-versions/{id}")
    public ApiResponse<Void> deletePlanVersion(AdminPrincipal admin, @PathVariable long id, @RequestBody DeleteRequest body) {
        service.deletePlanVersion(admin, id, body.reason());
        return ApiResponse.ok(null);
    }

    @DeleteMapping("/package-versions/{id}")
    public ApiResponse<Void> deletePackageVersion(AdminPrincipal admin, @PathVariable long id, @RequestBody DeleteRequest body) {
        service.deletePackageVersion(admin, id, body.reason());
        return ApiResponse.ok(null);
    }

    @DeleteMapping("/models/{id}")
    public ApiResponse<Void> deleteModel(AdminPrincipal admin, @PathVariable long id,
            @RequestBody(required = false) DeleteRequest body) {
        service.deleteModel(admin, id, null);
        return ApiResponse.ok(null);
    }
}
