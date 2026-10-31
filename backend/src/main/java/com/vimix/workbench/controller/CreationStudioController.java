package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.model.CreationStudioModels.*;
import com.vimix.workbench.service.CreationStudioService;
import com.vimix.workbench.service.PlanService.PlanDetail;
import org.springframework.web.bind.annotation.*;

/** 保存创作状态和发布待确认方案均不调用模型、不授权扣费。 */
@RestController
@RequestMapping("/api/v1/projects/{id}/studio")
public class CreationStudioController {
    private final CreationStudioService studio;
    @org.springframework.beans.factory.annotation.Autowired
    private com.vimix.workbench.service.GenerationRunner generation;
    public CreationStudioController(CreationStudioService studio) { this.studio = studio; }

    @GetMapping
    public ApiResponse<Document> get(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(studio.get(user.userId(), id));
    }

    @PutMapping
    public ApiResponse<Document> save(CurrentUser user, @PathVariable long id, @RequestBody SaveDocument request) {
        return ApiResponse.ok(studio.save(user.userId(), id, request));
    }

    @PostMapping("/plan")
    public ApiResponse<PlanDetail> publish(CurrentUser user, @PathVariable long id, @RequestBody PublishPlan request) {
        return ApiResponse.ok(studio.publish(user.userId(), id, request));
    }

    @PostMapping("/media-plan")
    public ApiResponse<PlanDetail> media(CurrentUser user, @PathVariable long id, @RequestBody MediaPlan request) {
        return ApiResponse.ok(studio.mediaPlan(user.userId(), id, request));
    }

    @GetMapping("/asset-plans")
    public ApiResponse<java.util.List<PlanDetail>> assetHistory(CurrentUser user,@PathVariable long id) {
        return ApiResponse.ok(studio.assetPlanHistory(user.userId(),id));
    }

    @PostMapping("/asset-plans")
    public ApiResponse<PlanDetail> assets(CurrentUser user, @PathVariable long id, @RequestBody AssetPlans request) {
        return ApiResponse.ok(studio.assetPlans(user.userId(), id, request));
    }
    @PostMapping("/media-plans")
    public ApiResponse<PlanDetail> mediaBatch(CurrentUser user,@PathVariable long id,@RequestBody MediaBatchPlan request) {
        return ApiResponse.ok(studio.mediaPlans(user.userId(),id,request));
    }
    @PostMapping("/generations/{taskId}/stop-submissions")
    public ApiResponse<Void> stopSubmissions(CurrentUser user,@PathVariable long id,@PathVariable long taskId) {
        generation.stopStudioVideoSubmissions(user.userId(),id,taskId);
        return ApiResponse.ok(null);
    }
}
