package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.service.CreationStudioLocalSnapshotService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/projects/{id}/studio/local-snapshot")
public class CreationStudioLocalSnapshotController {
    private final CreationStudioLocalSnapshotService snapshots;
    public CreationStudioLocalSnapshotController(CreationStudioLocalSnapshotService snapshots){this.snapshots=snapshots;}
    @PostMapping public ApiResponse<CreationStudioLocalSnapshotService.Snapshot> prepare(CurrentUser user,@PathVariable long id,
            @RequestBody(required=false) CreationStudioLocalSnapshotService.Request request){return ApiResponse.ok(snapshots.prepare(user.userId(),id,request));}
}
