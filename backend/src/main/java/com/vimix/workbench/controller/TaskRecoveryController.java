package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.service.TaskRecoveryService;
import com.vimix.workbench.service.TaskRecoveryService.Recovery;
import com.vimix.workbench.service.TaskWaitingStopService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tasks")
public class TaskRecoveryController {
    private final TaskRecoveryService recovery;
    private final TaskWaitingStopService waiting;
    public TaskRecoveryController(TaskRecoveryService recovery, TaskWaitingStopService waiting) { this.recovery = recovery; this.waiting=waiting; }
    @GetMapping("/{id}/recovery")
    public ApiResponse<Recovery> get(CurrentUser user, @PathVariable long id) { return ApiResponse.ok(recovery.get(user.userId(), id)); }
    @PostMapping("/{id}/recover")
    public ApiResponse<Recovery> recover(CurrentUser user, @PathVariable long id) { return ApiResponse.ok(recovery.recover(user.userId(), id)); }
    @PostMapping("/{id}/stop-waiting")
    public ApiResponse<Recovery> stopWaiting(CurrentUser user, @PathVariable long id) { return ApiResponse.ok(waiting.stop(user.userId(),id)); }
}
