package com.vimix.audio.controller;

import com.vimix.audio.model.AudioModels.*;
import com.vimix.audio.service.AudioAnalysisService;
import com.vimix.audio.service.AudioTimelineService;
import com.vimix.audio.service.SpeechService;
import com.vimix.audio.service.SpeechService.*;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/projects/{id}")
public class AudioController {
    private final AudioTimelineService timeline;
    private final AudioAnalysisService analysis;
    private final SpeechService speech;
    public AudioController(AudioTimelineService timeline,AudioAnalysisService analysis,SpeechService speech) {
        this.timeline=timeline; this.analysis=analysis; this.speech=speech;
    }
    @GetMapping("/audio")
    public ApiResponse<Timeline> get(CurrentUser user,@PathVariable long id) { return ApiResponse.ok(timeline.get(user.userId(),id)); }
    @PutMapping("/audio")
    public ApiResponse<Timeline> save(CurrentUser user,@PathVariable long id,@RequestBody SaveTimeline request) {
        return ApiResponse.ok(timeline.save(user.userId(),id,request));
    }
    @PostMapping("/audio/analyze")
    public ApiResponse<Analysis> analyze(CurrentUser user,@PathVariable long id,@RequestBody Source request) {
        return ApiResponse.ok(analysis.analyze(user.userId(),id,request));
    }
    @GetMapping("/speech/options")
    public ApiResponse<Options> options(CurrentUser user,@PathVariable long id) { return ApiResponse.ok(speech.options(user.userId(),id)); }
    @PostMapping("/speech/quote")
    public ApiResponse<Quote> quote(CurrentUser user,@PathVariable long id,@RequestBody Request request) {
        return ApiResponse.ok(speech.quote(user.userId(),id,request));
    }
    @PostMapping("/speech")
    public ApiResponse<TaskRow> submit(CurrentUser user,@PathVariable long id,@RequestBody Submit request) {
        return ApiResponse.ok(speech.submit(user.userId(),id,request));
    }
}
