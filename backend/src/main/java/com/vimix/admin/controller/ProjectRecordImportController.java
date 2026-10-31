package com.vimix.admin.controller;

import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.service.ProjectRecordImportService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/project-imports")
public class ProjectRecordImportController {
    private final ProjectRecordImportService imports;
    public ProjectRecordImportController(ProjectRecordImportService imports){this.imports=imports;}
    @PostMapping public ApiResponse<ProjectRecordImportService.Result> receive(AdminPrincipal admin,@RequestBody ProjectRecordImportService.Request request){return ApiResponse.ok(imports.receive(admin,request));}
}
