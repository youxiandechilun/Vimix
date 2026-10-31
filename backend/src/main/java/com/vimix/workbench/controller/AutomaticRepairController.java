package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.service.AutomaticRepairService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tasks/{id}/automatic-repair")
public class AutomaticRepairController {
    private final AutomaticRepairService service;
    public AutomaticRepairController(AutomaticRepairService service){this.service=service;}
    @GetMapping public ApiResponse<AutomaticRepairService.View> get(CurrentUser user,@PathVariable long id){return ApiResponse.ok(service.get(user.userId(),id));}
    @PostMapping public ApiResponse<AutomaticRepairService.View> start(CurrentUser user,@PathVariable long id,@RequestBody AutomaticRepairService.StartRequest request){return ApiResponse.ok(service.start(user.userId(),id,request));}
}
