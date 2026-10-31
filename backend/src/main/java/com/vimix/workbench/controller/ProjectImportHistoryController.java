package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.service.ProjectRecordImportService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/projects/{id}/import-history")
public class ProjectImportHistoryController {
    private final ProjectRecordImportService imports;
    public ProjectImportHistoryController(ProjectRecordImportService imports){this.imports=imports;}
    @GetMapping public ApiResponse<ProjectRecordImportService.History> history(CurrentUser user,@PathVariable long id){return ApiResponse.ok(imports.history(user.userId(),id));}
}
