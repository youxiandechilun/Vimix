package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.CandidateImageEditService;
import com.vimix.workbench.service.CandidateImageEditService.EditContext;
import com.vimix.workbench.service.CandidateImageEditService.QuoteRequest;
import com.vimix.workbench.service.CandidateImageEditService.RedoRequest;
import com.vimix.workbench.service.GenerationPlanner.Quote;
import com.vimix.workbench.service.GenerationReviewService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 单张生成图片的检查、选择和编辑。 */
@RestController
@RequestMapping("/api/v1/candidates/{id}")
public class CandidateImageController {
    public record SelectRequest(boolean selected) {}
    private final CandidateImageEditService edits;
    private final GenerationReviewService review;

    public CandidateImageController(CandidateImageEditService edits, GenerationReviewService review) {
        this.edits = edits; this.review = review;
    }

    @GetMapping("/image-edit")
    public ApiResponse<EditContext> context(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(edits.context(user.userId(), id));
    }

    @PostMapping("/image-quote")
    public ApiResponse<Quote> quote(CurrentUser user, @PathVariable long id, @RequestBody QuoteRequest request) {
        return ApiResponse.ok(edits.quote(user.userId(), id, request));
    }

    @PostMapping("/image-redo")
    public ApiResponse<TaskRow> redo(CurrentUser user, @PathVariable long id, @RequestBody RedoRequest request) {
        return ApiResponse.ok(edits.redo(user.userId(), id, request));
    }

    @PostMapping("/select-image")
    public ApiResponse<Void> select(CurrentUser user, @PathVariable long id, @RequestBody SelectRequest request) {
        review.select(user.userId(), id, request.selected());
        return ApiResponse.ok(null);
    }
}
