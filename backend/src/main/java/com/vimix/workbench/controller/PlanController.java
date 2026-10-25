package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.GenerationPlanner.Quote;
import com.vimix.workbench.service.GenerationService;
import com.vimix.workbench.service.GenerationService.ConfirmRequest;
import com.vimix.workbench.service.PlanService;
import com.vimix.workbench.service.PlanService.PlanDetail;
import com.vimix.workbench.service.PlanService.PlanDraft;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 文案与分镜（UI-06）：查看、直接编辑（形成新版本）、报价、确认生成与单镜重做。 */
@RestController
@RequestMapping("/api/v1")
public class PlanController {

    private final PlanService plans;
    private final GenerationService generation;

    public PlanController(PlanService plans, GenerationService generation) {
        this.plans = plans;
        this.generation = generation;
    }

    @GetMapping("/projects/{id}/plans")
    public ApiResponse<List<PlanRow>> versions(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(plans.versions(user.userId(), id));
    }

    @GetMapping("/plans/{id}")
    public ApiResponse<PlanDetail> get(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(plans.detail(user.userId(), id));
    }

    /** 直接编辑：基于该版本保存新草稿版本（不调用模型、不扣积分）。 */
    @PutMapping("/plans/{id}")
    public ApiResponse<PlanDetail> edit(CurrentUser user, @PathVariable long id, @RequestBody PlanDraft draft) {
        PlanRow base = plans.detail(user.userId(), id).plan();
        return ApiResponse.ok(plans.save(user.userId(), base.projectId(), draft, "USER", base.id(), base.isDev()));
    }

    @GetMapping("/plans/{id}/quote")
    public ApiResponse<Quote> quote(CurrentUser user, @PathVariable long id, @RequestParam(required = false) Long imageModelId,
            @RequestParam(required = false) Long videoModelId, @RequestParam(required = false) String stage) {
        return ApiResponse.ok(generation.quote(user.userId(), id, imageModelId, videoModelId, stage));
    }

    @PostMapping("/plans/{id}/confirm")
    public ApiResponse<TaskRow> confirm(CurrentUser user, @PathVariable long id, @RequestBody ConfirmRequest request) {
        return ApiResponse.ok(generation.confirm(user.userId(), id, request));
    }

    @GetMapping("/shots/{id}/quote")
    public ApiResponse<Quote> shotQuote(CurrentUser user, @PathVariable long id,
            @RequestParam(required = false) Long imageModelId, @RequestParam(required = false) Long videoModelId,
            @RequestParam(required = false) String stage) {
        return ApiResponse.ok(generation.quoteShot(user.userId(), id, imageModelId, videoModelId, stage));
    }

    @PostMapping("/shots/{id}/redo")
    public ApiResponse<TaskRow> redo(CurrentUser user, @PathVariable long id, @RequestBody ConfirmRequest request) {
        return ApiResponse.ok(generation.redoShot(user.userId(), id, request));
    }
}
