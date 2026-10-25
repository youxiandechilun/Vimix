package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.model.ImageDesignModels.EditRequest;
import com.vimix.workbench.model.ImageDesignModels.View;
import com.vimix.workbench.service.ImageDesignService;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class ImageDesignController {
    private final ImageDesignService designs;
    public ImageDesignController(ImageDesignService designs) { this.designs = designs; }

    @GetMapping("/projects/{id}/image-designs")
    public ApiResponse<List<View>> list(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(designs.list(user.userId(), id));
    }

    @PutMapping("/image-designs/{id}")
    public ApiResponse<View> edit(CurrentUser user, @PathVariable long id, @RequestBody EditRequest request) {
        return ApiResponse.ok(designs.edit(user.userId(), id, request));
    }
}
