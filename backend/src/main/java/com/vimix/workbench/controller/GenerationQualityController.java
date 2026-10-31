package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.service.GenerationQualityService;
import com.vimix.workbench.service.WorkbenchViewService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tasks")
public class GenerationQualityController {
    private final GenerationQualityService quality;
    private final TaskMapper tasks;
    private final WorkbenchViewService views;
    public GenerationQualityController(GenerationQualityService quality,TaskMapper tasks,WorkbenchViewService views) {
        this.quality=quality; this.tasks=tasks; this.views=views;
    }
    /** 明确接受文件只修改验收决定，继续生成仍需单独确认剩余报价。 */
    @PostMapping("/{taskId}/quality/{stepId}/accept")
    public ApiResponse<WorkbenchViewService.TaskView> accept(CurrentUser user,@PathVariable long taskId,@PathVariable long stepId) {
        quality.accept(user.userId(),taskId,stepId);
        return ApiResponse.ok(views.task(tasks.find(taskId).filter(t->t.userId()==user.userId()).orElseThrow(BusinessException::notFound)));
    }
    /** Reinterpret only the owned persisted public response; the request cannot supply a replacement report. */
    @PostMapping("/{taskId}/quality/{stepId}/reparse")
    public ApiResponse<GenerationQualityService.ReparseResult> reparse(CurrentUser user,@PathVariable long taskId,@PathVariable long stepId){
        return ApiResponse.ok(quality.reparseStored(user.userId(),taskId,stepId));
    }
}
