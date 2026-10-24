package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.PageResult;
import com.vimix.workbench.model.UserTaskModels.UserTaskView;
import com.vimix.workbench.model.UserTaskModels.TaskListQuery;
import com.vimix.workbench.model.UserTaskModels.UserTaskActivity;
import com.vimix.workbench.service.UserTaskService;
import java.time.Instant;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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
            @RequestParam(required = false) String keyword, @RequestParam(required = false) Long creatorId,
            @RequestParam(required = false) Instant createdFrom, @RequestParam(required = false) Instant createdTo,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(service.list(user.userId(),
                new TaskListQuery(status, type, keyword, creatorId, createdFrom, createdTo), page, pageSize));
    }

    @GetMapping("/{id}/activity")
    public ApiResponse<UserTaskActivity> activity(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(service.activity(user.userId(), id));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(CurrentUser user, @PathVariable long id) {
        service.delete(user.userId(), id);
        return ApiResponse.ok(null);
    }
}
