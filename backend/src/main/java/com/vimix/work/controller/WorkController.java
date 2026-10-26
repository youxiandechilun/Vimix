package com.vimix.work.controller;

import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.service.StorageService;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.PageResult;
import com.vimix.notification.mapper.NotificationMapper.NotificationRow;
import com.vimix.notification.service.NotificationService;
import com.vimix.work.model.WorkRows.GroupRow;
import com.vimix.work.model.WorkRows.WorkEventRow;
import com.vimix.work.model.WorkRows.WorkExtraRow;
import com.vimix.work.model.WorkRows.WorkRow;
import com.vimix.work.service.WorkService;
import com.vimix.work.service.WorkCandidateService;
import com.vimix.work.service.WorkCandidateService.PendingView;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class WorkController {

    public record WorkView(long id, String workType, String title, String previewUrl, String textContent,
            String sourceGroupKey, String sourceGroupName, Long sourceCreatorId, Long projectId, Instant savedAt,
            Instant expiresAt, boolean permanent, int graceDays, Instant purgeAt, String status, Long movedAssetId,
            boolean isDev, String projectTitle, Long durationMs) {
    }

    public record WorkDetail(WorkView work, List<WorkEventRow> events) {
    }

    public record DownloadView(String url) {
    }

    public record NotificationView(List<NotificationRow> list, int unread) {
    }

    private final WorkService works;
    private final StorageService storage;
    private final NotificationService notifications;
    private final WorkCandidateService candidates;

    public WorkController(WorkService works, StorageService storage, NotificationService notifications,
            WorkCandidateService candidates) {
        this.works = works;
        this.storage = storage;
        this.notifications = notifications;
        this.candidates = candidates;
    }

    @GetMapping("/works/groups")
    public ApiResponse<List<GroupRow>> groups(CurrentUser user) {
        return ApiResponse.ok(works.groups(user.userId()));
    }

    @GetMapping("/works")
    public ApiResponse<PageResult<WorkView>> list(CurrentUser user, @RequestParam(required = false) String group,
            @RequestParam(required = false) String type, @RequestParam(defaultValue = "false") boolean recovery,
            @RequestParam(required = false) String keyword, @RequestParam(defaultValue = "ALL") String retention,
            @RequestParam(defaultValue = "SAVED") String sort, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "30") int pageSize) {
        PageResult<WorkRow> result = works.list(user.userId(), recovery, group, type, keyword, retention, sort, page,
                pageSize);
        Map<Long, WorkExtraRow> extras = works.extras(user.userId(), result.list());
        return ApiResponse.ok(new PageResult<>(result.list().stream().map(w -> view(w, extras.get(w.id()))).toList(),
                result.total(), result.page(), result.pageSize()));
    }

    @GetMapping("/works/{id}")
    public ApiResponse<WorkDetail> get(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(new WorkDetail(detailView(user.userId(), works.get(user.userId(), id)), works.events(user.userId(), id)));
    }

    @GetMapping("/works/candidates")
    public ApiResponse<PageResult<PendingView>> candidates(CurrentUser user,
            @RequestParam(required = false) String group, @RequestParam(required = false) String type,
            @RequestParam(required = false) String keyword, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "6") int pageSize) {
        return ApiResponse.ok(candidates.list(user.userId(), group, type, keyword, page, pageSize));
    }

    @PostMapping("/works/{id}/download")
    public ApiResponse<DownloadView> download(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(new DownloadView(works.downloadUrl(user.userId(), id)));
    }

    /** 有效作品为“延长”，恢复区作品为“恢复”，均按当前权益核验。 */
    @PostMapping("/works/{id}/extend")
    public ApiResponse<WorkView> extend(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(detailView(user.userId(), works.extendOrRecover(user.userId(), id)));
    }

    @PostMapping("/works/{id}/move-to-assets")
    public ApiResponse<AssetRow> move(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(works.moveToAssets(user.userId(), id));
    }

    @DeleteMapping("/works/{id}")
    public ApiResponse<Void> delete(CurrentUser user, @PathVariable long id) {
        works.delete(user.userId(), id);
        return ApiResponse.ok(null);
    }

    @GetMapping("/notifications")
    public ApiResponse<NotificationView> notifications(CurrentUser user) {
        return ApiResponse.ok(new NotificationView(notifications.recent(user.userId()), notifications.unread(user.userId())));
    }

    @PostMapping("/notifications/read")
    public ApiResponse<Void> markRead(CurrentUser user) {
        notifications.markAllRead(user.userId());
        return ApiResponse.ok(null);
    }

    private WorkView detailView(long userId, WorkRow w) {
        return view(w, works.extras(userId, List.of(w)).get(w.id()));
    }

    private WorkView view(WorkRow w, WorkExtraRow extra) {
        boolean previewable = List.of("ACTIVE", "PERMANENT", "RECOVERABLE").contains(w.status());
        return new WorkView(w.id(), w.workType(), w.title(), previewable ? storage.signedUrl(w.objectId()) : null,
                previewable ? w.textContent() : null, w.sourceGroupKey(), w.sourceGroupName(), w.sourceCreatorId(),
                w.projectId(), w.savedAt(), w.expiresAt(), w.permanent(), w.graceDays(), w.purgeAt(), w.status(),
                w.movedAssetId(), w.isDev(), extra == null ? null : extra.projectTitle(),
                extra == null ? null : extra.durationMs());
    }
}
