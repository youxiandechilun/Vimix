package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.model.CreationStudioAiModels.*;
import com.vimix.workbench.service.CreationStudioAiService;
import java.util.List;
import org.springframework.web.bind.annotation.*;

/** Quote is free; POST requires the exact quoted model/price and an explicit text budget. */
@RestController
@RequestMapping("/api/v1/projects/{id}/studio/ai")
public class CreationStudioAiController {
    private final CreationStudioAiService ai;
    public CreationStudioAiController(CreationStudioAiService ai) { this.ai=ai; }
    @PostMapping("/quote") public ApiResponse<Quote> quote(CurrentUser user,@PathVariable long id,@RequestBody QuoteRequest request) {
        return ApiResponse.ok(ai.quote(user.userId(),id,request));
    }
    @PostMapping public ApiResponse<Job> run(CurrentUser user,@PathVariable long id,@RequestBody RunRequest request) {
        return ApiResponse.ok(ai.run(user.userId(),id,request));
    }
    @GetMapping public ApiResponse<List<Job>> recent(CurrentUser user,@PathVariable long id) {
        return ApiResponse.ok(ai.recent(user.userId(),id));
    }
    @GetMapping("/{taskId}") public ApiResponse<Job> get(CurrentUser user,@PathVariable long id,@PathVariable long taskId) {
        return ApiResponse.ok(ai.get(user.userId(),id,taskId));
    }
}
