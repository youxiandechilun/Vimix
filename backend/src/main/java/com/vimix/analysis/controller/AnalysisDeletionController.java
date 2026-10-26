package com.vimix.analysis.controller;

import com.vimix.analysis.service.AnalysisDeletionService;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class AnalysisDeletionController {
    private final AnalysisDeletionService deletions;

    public AnalysisDeletionController(AnalysisDeletionService deletions) { this.deletions = deletions; }

    @DeleteMapping("/analyses/{id}")
    public ApiResponse<Void> deleteVersion(CurrentUser user, @PathVariable long id) {
        deletions.deleteVersion(user.userId(), id);
        return ApiResponse.ok(null);
    }

    @DeleteMapping("/references/{id}/analyses")
    public ApiResponse<Void> deleteAll(CurrentUser user, @PathVariable long id) {
        deletions.deleteAll(user.userId(), id);
        return ApiResponse.ok(null);
    }
}
