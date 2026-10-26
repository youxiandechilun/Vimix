package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.service.GenerationPlanner.Quote;
import com.vimix.workbench.service.GenerationResumeService;
import com.vimix.workbench.service.WorkbenchViewService;
import com.vimix.workbench.service.WorkbenchViewService.TaskView;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tasks")
public class GenerationResumeController {
    private final GenerationResumeService resumes;
    private final WorkbenchViewService views;
    public GenerationResumeController(GenerationResumeService resumes,WorkbenchViewService views) {
        this.resumes=resumes; this.views=views;
    }
    @GetMapping("/{id}/generation-resume-quote")
    public ApiResponse<Quote> quote(CurrentUser user,@PathVariable long id) {
        return ApiResponse.ok(resumes.quote(user.userId(),id));
    }
    @PostMapping("/{id}/generation-resume")
    public ApiResponse<TaskView> resume(CurrentUser user,@PathVariable long id,@RequestBody GenerationResumeService.Request request) {
        return ApiResponse.ok(views.task(resumes.resume(user.userId(),id,request)));
    }
}
