package com.vimix.creator.controller;

import com.vimix.asset.service.StorageService;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.web.ApiResponse;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.PageResult;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.creator.service.CommentService;
import com.vimix.creator.service.CommentService.CommentList;
import com.vimix.creator.service.ReferenceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/references")
public class ReferenceController {

    public record LinkRequest(@NotBlank @Size(max = 1000) String url) {
    }

    public record ClassifyRequest(@Size(max = 32) String contentType, @Size(max = 64) String seriesName) {
    }

    public record ReferenceView(long id, Long creatorId, String sourceVideoId, String sourceAuthorName, String title,
            String description, String shareUrl, String coverUrl, String mediaUrl, String mediaStatus, Long durationMs,
            Instant publishedAt, Long likeCount, Long commentCount, Long shareCount, Long collectCount,
            Instant metricsFetchedAt, String contentType, String seriesName, String analysisStatus, boolean isDev) {
    }

    private final ReferenceService references;
    private final CommentService comments;
    private final StorageService storage;

    public ReferenceController(ReferenceService references, CommentService comments, StorageService storage) {
        this.references = references;
        this.comments = comments;
        this.storage = storage;
    }

    @GetMapping
    public ApiResponse<PageResult<ReferenceView>> list(CurrentUser user, @RequestParam(required = false) Long creatorId,
            @RequestParam(required = false) String analysisStatus, @RequestParam(required = false) String seriesName,
            @RequestParam(required = false) String keyword, @RequestParam(required = false) String titleKeyword,
            @RequestParam(defaultValue = "time") String sort,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize) {
        PageResult<ReferenceRow> result = references.list(user.userId(), creatorId, analysisStatus, seriesName, keyword,
                titleKeyword, sort, page, pageSize);
        return ApiResponse.ok(new PageResult<>(result.list().stream().map(this::view).toList(), result.total(),
                result.page(), result.pageSize()));
    }

    /** 粘贴具体视频链接收录（不扣积分，不强制添加博主）。 */
    @PostMapping
    public ApiResponse<ReferenceView> add(CurrentUser user, @Valid @RequestBody LinkRequest request) {
        return ApiResponse.ok(view(references.addByLink(user.userId(), request.url())));
    }

    @GetMapping("/{id}")
    public ApiResponse<ReferenceView> get(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(view(references.get(user.userId(), id)));
    }

    public record FrameView(long atMs, String url) {
    }

    /** 片段／证据缩略图：每批最多 40 个，调用方可分批获取；媒体未获取时为空。 */
    @GetMapping("/{id}/frames")
    public ApiResponse<List<FrameView>> frames(CurrentUser user, @PathVariable long id, @RequestParam List<Double> at) {
        if (at == null || at.isEmpty() || at.size() > 40) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "每批请请求 1 至 40 个预览时刻");
        }
        if (at.stream().anyMatch(sec -> sec == null || !Double.isFinite(sec) || sec < 0
                || sec >= Long.MAX_VALUE / 1000.0)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "预览时刻必须是有效的非负秒数");
        }
        ReferenceRow row = references.get(user.userId(), id);
        if (row.mediaObjectId() == null) {
            return ApiResponse.ok(List.of());
        }
        return ApiResponse.ok(at.stream().map(sec -> Math.round(sec * 1000)).distinct()
                .map(ms -> new FrameView(ms, storage.signedFrameUrl(row.mediaObjectId(), ms))).toList());
    }

    @PostMapping("/{id}/media")
    public ApiResponse<ReferenceView> fetchMedia(CurrentUser user, @PathVariable long id) {
        return ApiResponse.ok(view(references.fetchMedia(user.userId(), id)));
    }

    @PutMapping("/{id}/classification")
    public ApiResponse<ReferenceView> classify(CurrentUser user, @PathVariable long id,
            @Valid @RequestBody ClassifyRequest request) {
        return ApiResponse.ok(view(references.classify(user.userId(), id, request.contentType(), request.seriesName())));
    }

    @GetMapping("/{id}/comments")
    public ApiResponse<CommentList> comments(CurrentUser user, @PathVariable long id,
            @RequestParam(required = false) String parentId, @RequestParam(defaultValue = "false") boolean creatorOnly,
            @RequestParam(defaultValue = "likes") String sort, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(comments.list(user.userId(), id, parentId, creatorOnly, sort, page, pageSize));
    }

    @PostMapping("/{id}/comments/fetch")
    public ApiResponse<CommentList> fetchComments(CurrentUser user, @PathVariable long id,
            @RequestParam(required = false) String parentId, @RequestParam(defaultValue = "false") boolean refresh) {
        return ApiResponse.ok(comments.fetchMore(user.userId(), id, parentId, refresh));
    }

    private ReferenceView view(ReferenceRow r) {
        return new ReferenceView(r.id(), r.creatorId(), r.sourceVideoId(), r.sourceAuthorName(), r.title(),
                r.description(), r.shareUrl(), storage.signedUrl(r.coverObjectId()), storage.signedUrl(r.mediaObjectId()),
                r.mediaStatus(), r.durationMs(), r.publishedAt(), r.likeCount(), r.commentCount(), r.shareCount(),
                r.collectCount(), r.metricsFetchedAt(), r.contentType(), r.seriesName(), r.analysisStatus(), r.isDev());
    }
}
