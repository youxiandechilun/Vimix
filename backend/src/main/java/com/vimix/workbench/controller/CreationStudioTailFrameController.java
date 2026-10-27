package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.service.CreationStudioTailFrameService;
import com.vimix.workbench.service.CreationStudioTailFrameService.Request;
import com.vimix.workbench.service.CreationStudioTailFrameService.Result;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/projects/{id}/studio/tail-frame")
public class CreationStudioTailFrameController {
    private final CreationStudioTailFrameService frames;
    public CreationStudioTailFrameController(CreationStudioTailFrameService frames){this.frames=frames;}
    @PostMapping public ApiResponse<Result> extract(CurrentUser user,@PathVariable long id,@RequestBody Request request){return ApiResponse.ok(frames.extract(user.userId(),id,request));}
}
