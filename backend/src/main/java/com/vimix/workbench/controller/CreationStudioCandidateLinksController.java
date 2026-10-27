package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.service.CreationStudioCandidateLinksService;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/projects/{id}/studio/candidate-links")
public class CreationStudioCandidateLinksController {
    private final CreationStudioCandidateLinksService links;
    public CreationStudioCandidateLinksController(CreationStudioCandidateLinksService links){this.links=links;}
    @PostMapping("/resolve")
    public ApiResponse<List<CreationStudioCandidateLinksService.Resolved>> resolve(CurrentUser user,@PathVariable long id,@RequestBody CreationStudioCandidateLinksService.Request request){
        return ApiResponse.ok(links.resolve(user.userId(),id,request));
    }
}
