package com.vimix.workbench.controller;

import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.PageResult;
import com.vimix.workbench.model.ProjectConversationModels.ArchivedChat;
import com.vimix.workbench.model.ProjectConversationModels.ArchiveState;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.service.ProjectConversationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/projects")
public class ProjectConversationController {
    public record ArchiveRequest(@NotNull Boolean archived) { }
    public record ForkRequest(@NotBlank @Size(max = 36) String idempotencyKey) { }

    private final ProjectConversationService conversations;

    public ProjectConversationController(ProjectConversationService conversations) { this.conversations = conversations; }

    @GetMapping("/archived")
    public ApiResponse<PageResult<ArchivedChat>> archived(CurrentUser user, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(conversations.archived(user.userId(), page, pageSize));
    }

    @PutMapping("/{id}/archive")
    public ApiResponse<ArchiveState> archive(CurrentUser user, @PathVariable long id,
            @Valid @RequestBody ArchiveRequest request) {
        return ApiResponse.ok(conversations.archive(user.userId(), id, request.archived()));
    }

    @PostMapping("/{id}/fork")
    public ApiResponse<ProjectRow> fork(CurrentUser user, @PathVariable long id, @Valid @RequestBody ForkRequest request) {
        return ApiResponse.ok(conversations.fork(user.userId(), id, request.idempotencyKey()));
    }
}
