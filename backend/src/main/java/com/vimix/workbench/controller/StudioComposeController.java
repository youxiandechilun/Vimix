package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.StudioComposeService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/projects/{id}/studio/compose")
public class StudioComposeController {
    private final StudioComposeService service;
    public StudioComposeController(StudioComposeService service){this.service=service;}
    @PostMapping public ApiResponse<TaskRow> compose(CurrentUser user,@PathVariable long id,@RequestBody StudioComposeService.Request request){
        return ApiResponse.ok(service.compose(user.userId(),id,request));
    }
}
