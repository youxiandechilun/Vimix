package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.model.CreativeStateModels.History;
import com.vimix.workbench.service.CreativeStateService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/projects/{id}")
public class CreativeStateController {
    private final CreativeStateService state;
    public CreativeStateController(CreativeStateService state) { this.state = state; }

    @GetMapping("/creative-history")
    public ApiResponse<History> history(CurrentUser user, @PathVariable long id, @RequestParam String kind,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "30") int pageSize,
            @RequestParam(defaultValue = "false") boolean studio, @RequestParam(defaultValue = "") String workshop) {
        return ApiResponse.ok(state.history(user.userId(), id, kind, page, pageSize, studio, "media".equals(workshop)));
    }
}
