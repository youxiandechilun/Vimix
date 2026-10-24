package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.PageResult;
import com.vimix.workbench.model.UserTaskModels.UserTaskView;
import com.vimix.workbench.service.UserTaskService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tasks")
public class UserTaskController {
    private final UserTaskService service;

    public UserTaskController(UserTaskService service) { this.service = service; }

    @GetMapping
    public ApiResponse<PageResult<UserTaskView>> list(CurrentUser user,
            @RequestParam(required = false) String status, @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(service.list(user.userId(), status, type, page, pageSize));
    }
}
