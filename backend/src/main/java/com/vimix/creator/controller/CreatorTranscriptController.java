package com.vimix.creator.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.creator.service.CreatorTranscriptService;
import com.vimix.creator.service.CreatorTranscriptService.TranscriptView;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/creators/{id}/transcripts")
public class CreatorTranscriptController {
    private final CreatorTranscriptService transcripts;

    public CreatorTranscriptController(CreatorTranscriptService transcripts) { this.transcripts = transcripts; }

    @GetMapping
    /** 从最近最多300份最新有效报告读取文案，最多返回30项；不触发新的转写。 */
    public ApiResponse<List<TranscriptView>> list(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(transcripts.list(user.userId(), id));
    }
}
