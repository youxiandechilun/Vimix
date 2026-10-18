package com.vimix.creator.service;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.model.CreatorRows.CommentRow;
import com.vimix.creator.model.CreatorRows.FetchStateRow;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.creator.model.SourceDtos.CommentItem;
import com.vimix.creator.model.SourceDtos.CommentPage;
import com.vimix.creator.service.SourceClient.SourceFailure;
import com.vimix.creator.service.SourceClient.SourceSession;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 评论与回复：顶层与回复独立分页、按评论 ID 去重；博主本人仅以作者 sec_uid 与作品作者一致判定，
 * 缺失为“无法确认”。“高赞”只表示当前已获取范围内的排序。
 */
@Service
public class CommentService {

    /** 当前获取范围：已取数量、是否还有更多、平台报告总数（可能含回复，不能直接相减推断漏采）。 */
    public record Coverage(int fetchedCount, Boolean hasMore, Long reportedTotal, String sortBasis, Instant fetchedAt) {
    }

    public record CommentList(List<CommentRow> list, long total, Coverage coverage, List<CommentRow> creatorComments) {
    }

    private final ReferenceMapper mapper;
    private final ReferenceService references;
    private final SourceClient client;
    private final SourceConnectionService connections;
    private final Clock clock;

    public CommentService(ReferenceMapper mapper, ReferenceService references, SourceClient client,
            SourceConnectionService connections, Clock clock) {
        this.mapper = mapper;
        this.references = references;
        this.client = client;
        this.connections = connections;
        this.clock = clock;
    }

    public CommentList list(long userId, long videoId, String parentId, boolean creatorOnly, String sort, int page,
            int pageSize) {
        ReferenceRow video = references.get(userId, videoId);
        int size = Math.max(1, Math.min(pageSize, 50));
        List<CommentRow> rows = mapper.comments(video.id(), parentId, creatorOnly, sort, size, (Math.max(page, 1) - 1) * size);
        FetchStateRow state = mapper.fetchState(video.id(), parentId == null ? "" : parentId).orElse(null);
        Coverage coverage = state == null ? new Coverage(0, null, video.commentCount(), "未获取", null)
                : new Coverage(state.fetchedCount(), state.hasMore(), parentId == null ? video.commentCount() : null,
                        state.sortBasis(), state.fetchedAt());
        return new CommentList(rows, mapper.commentCount(video.id(), parentId), coverage,
                parentId == null ? mapper.creatorComments(video.id(), 5) : List.of());
    }

    /** 继续获取下一页顶层评论（parentId 为空）或某条评论的回复。 */
    public CommentList fetchMore(long userId, long videoId, String parentId) {
        ReferenceRow video = references.get(userId, videoId);
        String key = parentId == null ? "" : parentId;
        FetchStateRow state = mapper.fetchState(video.id(), key).orElse(null);
        if (state != null && Boolean.FALSE.equals(state.hasMore())) {
            return list(userId, videoId, parentId, false, "likes", 1, 20);
        }
        long cursor = state == null || state.nextCursor() == null ? 0 : Long.parseLong(state.nextCursor());
        SourceSession session = connections.session(userId).orElse(null);
        CommentPage page;
        try {
            page = parentId == null
                    ? client.comments(video.sourceVideoId(), cursor, 20, session)
                    : client.replies(video.sourceVideoId(), parentId, cursor, 20, session);
        } catch (SourceFailure ex) {
            throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE, "评论获取失败：" + ex.getMessage());
        }
        Instant now = clock.instant();
        int added = 0;
        for (CommentItem item : page.items()) {
            Boolean isCreator = item.authorSecUid() == null || video.sourceAuthorUid() == null ? null
                    : item.authorSecUid().equals(video.sourceAuthorUid());
            mapper.upsertComment(new CommentRow(0, video.id(), item.commentId(), parentId, item.authorSecUid(),
                    item.authorName(), item.text(), item.likeCount(), item.replyCount(),
                    item.createTime() == null ? null : Instant.ofEpochSecond(item.createTime()), now, isCreator,
                    isCreator == null ? "UNKNOWN" : "ID_MATCH"));
            added++;
        }
        boolean stalled = !page.cursorAdvanced();
        mapper.saveFetchState(new FetchStateRow(video.id(), key, page.cursor() == null ? null : String.valueOf(page.cursor()),
                page.hasMore() && !stalled, (state == null ? 0 : state.fetchedCount()) + added, "平台默认排序", now));
        return list(userId, videoId, parentId, false, "likes", 1, 20);
    }
}
