package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.workbench.service.ChatStreamService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 客户端用 fetch 携带现有 Bearer 会话订阅，凭据不放入 URL。 */
@RestController
public class ProjectMessageStreamController {
    private final ChatStreamService streams;

    public ProjectMessageStreamController(ChatStreamService streams) { this.streams = streams; }

    @GetMapping("/api/v1/projects/{id}/messages/stream")
    public ResponseEntity<SseEmitter> stream(CurrentUser user, @PathVariable long id) {
        var emitter = streams.subscribe(user.userId(), id);
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).header("Cache-Control", "no-store")
                .header("X-Accel-Buffering", "no").body(emitter);
    }
}
