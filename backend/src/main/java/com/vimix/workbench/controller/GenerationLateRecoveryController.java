package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.service.GenerationLateRecoveryService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tasks")
public class GenerationLateRecoveryController {
    private final GenerationLateRecoveryService recovery;
    public GenerationLateRecoveryController(GenerationLateRecoveryService recovery) { this.recovery=recovery; }
    @PostMapping("/{id}/recover-results")
    public ApiResponse<GenerationLateRecoveryService.Result> recover(CurrentUser user,@PathVariable long id) {
        return ApiResponse.ok(recovery.recover(user.userId(),id));
    }
}
