package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.service.ChatService;
import com.vimix.workbench.service.ProjectOutlineService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/outlines")
public class ProjectOutlineController {
    public record PrepareVideoRequest(String clientMessageId,Long textModelId,String reasoningEffort,Long maxPoints) {}
    private final ProjectOutlineService outlines;
    private final ChatService chat;
    public ProjectOutlineController(ProjectOutlineService outlines,ChatService chat) { this.outlines=outlines;this.chat=chat; }
    @GetMapping("/{id}")
    public ApiResponse<ProjectOutlineService.View> get(CurrentUser user,@PathVariable long id) { return ApiResponse.ok(outlines.get(user.userId(),id)); }
    @PostMapping("/{id}/prepare-video")
    public ApiResponse<ProjectOutlineService.View> prepare(CurrentUser user,@PathVariable long id,@RequestBody PrepareVideoRequest r) {
        return ApiResponse.ok(chat.prepareOutlineVideo(user.userId(),id,r.clientMessageId(),r.textModelId(),r.reasoningEffort(),r.maxPoints()));
    }
}
