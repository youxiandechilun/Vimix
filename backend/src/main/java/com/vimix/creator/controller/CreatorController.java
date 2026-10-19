package com.vimix.creator.controller;

import com.vimix.asset.service.StorageService;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.creator.model.CreatorRows.CreatorListRow;
import com.vimix.creator.model.CreatorRows.CreatorRow;
import com.vimix.creator.model.CreatorRows.SyncJobRow;
import com.vimix.creator.model.CreatorRows.TagRow;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.CreatorService.Preview;
import com.vimix.creator.service.CreatorSyncService;
import com.vimix.creator.service.SourceConnectionService;
import com.vimix.creator.service.SourceConnectionService.ConnectionStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class CreatorController {

    public record LinkRequest(@NotBlank @Size(max = 1000) String url) {
    }

    public record AddCreatorRequest(@NotBlank @Size(max = 1000) String url, List<String> tags, Integer initialPages) {
    }

    public record TagsRequest(List<String> tags, @Size(max = 64) String category) {
    }

    public record SyncRequest(Integer pages, Boolean resume) {
    }

    public record ConnectRequest(@NotBlank String cookie, @Size(max = 300) String userAgent) {
    }

    public record CreatorView(long id, String nickname, String signature, String homeUrl, String avatarUrl,
            Long followerCount, Long videoCount, String category, String syncStatus, Instant syncedAt, boolean isDev,
            int referenceCount, int analyzedCount, int ruleCount, List<String> tags) {
    }

    public record CreatorDetail(CreatorView creator, List<SyncJobRow> syncJobs, List<String> series) {
    }

    private final CreatorService creators;
    private final CreatorSyncService sync;
    private final SourceConnectionService connections;
    private final StorageService storage;

    public CreatorController(CreatorService creators, CreatorSyncService sync, SourceConnectionService connections,
            StorageService storage) {
        this.creators = creators;
        this.sync = sync;
        this.connections = connections;
        this.storage = storage;
    }

    @GetMapping("/creators")
    public ApiResponse<List<CreatorView>> list(CurrentUser user, @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long tagId) {
        return ApiResponse.ok(creators.list(user.userId(), keyword, tagId).stream().map(this::view).toList());
    }

    @GetMapping("/creators/tags")
    public ApiResponse<List<TagRow>> tags(CurrentUser user) {
        return ApiResponse.ok(creators.tags(user.userId()));
    }

    @PostMapping("/creators/preview")
    public ApiResponse<Preview> preview(CurrentUser user, @Valid @RequestBody LinkRequest request) {
        return ApiResponse.ok(creators.preview(user.userId(), request.url()));
    }

    @PostMapping("/creators")
    public ApiResponse<CreatorDetail> add(CurrentUser user, @Valid @RequestBody AddCreatorRequest request) {
        CreatorRow row = creators.add(user.userId(), request.url(), request.tags(),
                request.initialPages() == null ? CreatorSyncService.DEFAULT_PAGE_LIMIT : request.initialPages());
        return ApiResponse.ok(detail(user.userId(), row.id()));
    }

    @GetMapping("/creators/{id}")
    public ApiResponse<CreatorDetail> get(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(detail(user.userId(), id));
    }

    @PutMapping("/creators/{id}/tags")
    public ApiResponse<CreatorDetail> updateTags(CurrentUser user, @PathVariable long id, @RequestBody TagsRequest request) {
        creators.updateTags(user.userId(), id, request.tags(), request.category());
        return ApiResponse.ok(detail(user.userId(), id));
    }

    @PostMapping("/creators/{id}/sync")
    public ApiResponse<SyncJobRow> sync(CurrentUser user, @PathVariable long id, @RequestBody SyncRequest request) {
        int pages = request.pages() == null ? CreatorSyncService.DEFAULT_PAGE_LIMIT : request.pages();
        return ApiResponse.ok(sync.start(user.userId(), id, pages, !Boolean.FALSE.equals(request.resume())));
    }

    @DeleteMapping("/creators/{id}")
    public ApiResponse<Void> remove(CurrentUser user, @PathVariable long id) {
        creators.remove(user.userId(), id);
        return ApiResponse.ok(null);
    }

    @GetMapping("/source-connection")
    public ApiResponse<ConnectionStatus> connection(CurrentUser user) {
        return ApiResponse.ok(connections.status(user.userId()));
    }

    /** Electron 主进程交接本次用户授权登录窗口的会话；渲染层不持有 Cookie。 */
    @PostMapping("/source-connection")
    public ApiResponse<ConnectionStatus> connect(CurrentUser user, @Valid @RequestBody ConnectRequest request) {
        return ApiResponse.ok(connections.connect(user.userId(), request.cookie(), request.userAgent()));
    }

    @DeleteMapping("/source-connection")
    public ApiResponse<ConnectionStatus> revoke(CurrentUser user) {
        connections.revoke(user.userId());
        return ApiResponse.ok(connections.status(user.userId()));
    }

    private CreatorDetail detail(long userId, long id) {
        CreatorListRow row = creators.list(userId, null, null).stream().filter(c -> c.id() == id).findFirst()
                .orElseThrow(com.vimix.common.web.BusinessException::notFound);
        return new CreatorDetail(view(row), sync.jobs(id), creators.series(userId, id));
    }

    private CreatorView view(CreatorListRow c) {
        List<String> tags = c.tagNames() == null || c.tagNames().isBlank() ? List.of() : List.of(c.tagNames().split(","));
        return new CreatorView(c.id(), c.nickname(), c.signature(), c.homeUrl(), storage.signedUrl(c.avatarObjectId()),
                c.followerCount(), c.videoCount(), c.category(), c.syncStatus(), c.syncedAt(), c.isDev(),
                c.referenceCount(), c.analyzedCount(), c.ruleCount(), tags);
    }
}
