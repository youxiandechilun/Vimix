package com.vimix.creator.service;

import com.vimix.asset.model.StorageRows.MediaKind;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.common.web.PageResult;
import com.vimix.creator.mapper.CreatorMapper;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
import com.vimix.creator.model.SourceDtos.ParsedLink;
import com.vimix.creator.model.SourceDtos.VideoItem;
import com.vimix.creator.service.SourceClient.SourceFailure;
import com.vimix.creator.service.SourceClient.SourceSession;
import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Service;

/** 参考视频：链接收录与同步入库不扣积分；单视频复刻不强制把作者加入博主库。 */
@Service
public class ReferenceService {

    public record Upserted(ReferenceRow row, boolean created) {
    }

    private final ReferenceMapper mapper;
    private final CreatorMapper creatorMapper;
    private final SourceClient client;
    private final SourceConnectionService connections;
    private final SourceMediaService media;
    private final Clock clock;

    public ReferenceService(ReferenceMapper mapper, CreatorMapper creatorMapper, SourceClient client,
            SourceConnectionService connections, SourceMediaService media, Clock clock) {
        this.mapper = mapper;
        this.creatorMapper = creatorMapper;
        this.client = client;
        this.connections = connections;
        this.media = media;
        this.clock = clock;
    }

    public ReferenceRow get(long userId, long id) {
        return mapper.find(userId, id).orElseThrow(BusinessException::notFound);
    }

    public PageResult<ReferenceRow> list(long userId, Long creatorId, String analysisStatus, String seriesName,
            String keyword, String sort, int page, int pageSize) {
        return list(userId, creatorId, analysisStatus, seriesName, keyword, null, sort, page, pageSize);
    }

    /** titleKeyword 仅检索作品标题，与参考视频页原有的标题／作者 keyword 条件取交集。 */
    public PageResult<ReferenceRow> list(long userId, Long creatorId, String analysisStatus, String seriesName,
            String keyword, String titleKeyword, String sort, int page, int pageSize) {
        int size = PageResult.clampSize(pageSize);
        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim();
        String title = titleKeyword == null || titleKeyword.isBlank() ? null : titleKeyword.trim();
        if (title != null && title.length() > 300) throw new BusinessException(ErrorCode.BAD_REQUEST, "标题搜索最多输入 300 个字符");
        if (title != null) title = title.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        int current = Math.max(page, 1);
        long offset = (long) (current - 1) * size;
        if (offset > Integer.MAX_VALUE) throw new BusinessException(ErrorCode.BAD_REQUEST, "页码超出允许范围");
        return new PageResult<>(mapper.listFiltered(userId, creatorId, analysisStatus, seriesName, kw, title, sort, size,
                (int) offset), mapper.countFiltered(userId, creatorId, analysisStatus, seriesName, kw, title), current, size);
    }

    /** 粘贴具体视频链接收录；作者已在博主库时自动归属，否则只保留来源作者快照。 */
    public ReferenceRow addByLink(long userId, String url) {
        ParsedLink parsed;
        try {
            parsed = client.parse(url);
        } catch (SourceFailure ex) {
            throw new BusinessException(ErrorCode.SOURCE_LINK_INVALID, ex.getMessage());
        }
        if (!"video".equals(parsed.kind()) || parsed.awemeId() == null) {
            throw new BusinessException(ErrorCode.SOURCE_LINK_INVALID, "该链接不是具体作品，请在博主库添加主页");
        }
        SourceSession session = connections.session(userId).orElse(null);
        VideoItem item;
        try {
            item = client.video(parsed.awemeId(), session);
        } catch (SourceFailure ex) {
            throw new BusinessException(ErrorCode.SOURCE_LINK_INVALID, ex.getMessage());
        }
        Long creatorId = item.authorSecUid() == null ? null
                : creatorMapper.findBySource(userId, SourceConnectionService.PLATFORM, item.authorSecUid())
                        .map(c -> c.id()).orElse(null);
        Upserted upserted = upsert(userId, creatorId, item);
        ensureCover(userId, upserted.row(), item.coverUrl(), session);
        return get(userId, upserted.row().id());
    }

    public Upserted upsert(long userId, Long creatorId, VideoItem item) {
        Instant now = clock.instant();
        String title = item.desc() == null || item.desc().isBlank() ? "（无标题作品）" : item.desc();
        if (title.length() > 300) {
            title = title.substring(0, 300);
        }
        Instant published = item.createTime() == null ? null : Instant.ofEpochSecond(item.createTime());
        ReferenceRow draft = new ReferenceRow(0, userId, creatorId, SourceConnectionService.PLATFORM, item.awemeId(),
                item.authorSecUid(), item.authorName(), title, item.desc(),
                "https://www.douyin.com/video/" + item.awemeId(), null, null, "NOT_FETCHED", item.durationMs(),
                published, item.likeCount(), item.commentCount(), item.shareCount(), item.collectCount(),
                item.likeCount() == null ? null : now, null, null, "NONE", false, now);
        var existing = mapper.findBySource(userId, SourceConnectionService.PLATFORM, item.awemeId());
        if (existing.isPresent()) {
            ReferenceRow e = existing.get();
            mapper.updateMetrics(new ReferenceRow(e.id(), userId, e.creatorId(), e.platform(), e.sourceVideoId(),
                    draft.sourceAuthorUid(), draft.sourceAuthorName(), title, item.desc(), e.shareUrl(), e.coverObjectId(),
                    e.mediaObjectId(), e.mediaStatus(), item.durationMs(), published, item.likeCount(),
                    item.commentCount(), item.shareCount(), item.collectCount(),
                    item.likeCount() == null ? e.metricsFetchedAt() : now, e.contentType(), e.seriesName(),
                    e.analysisStatus(), e.isDev(), e.createdAt()));
            return new Upserted(get(userId, e.id()), false);
        }
        GeneratedId key = new GeneratedId();
        mapper.insert(key, draft, now);
        return new Upserted(get(userId, key.value()), true);
    }

    public void ensureCover(long userId, ReferenceRow row, String coverUrl, SourceSession session) {
        if (row.coverObjectId() != null) {
            return;
        }
        media.fetch(userId, coverUrl, MediaKind.IMAGE, session).ifPresent(obj -> mapper.updateCover(row.id(), obj.id()));
    }

    /** 获取视频文件（分析前置）；失败记录 FAILED，不伪装可播放。 */
    public ReferenceRow fetchMedia(long userId, long id) {
        ReferenceRow row = get(userId, id);
        if (row.mediaObjectId() != null && "FETCHED".equals(row.mediaStatus())) {
            return row;
        }
        SourceSession session = connections.session(userId).orElse(null);
        VideoItem item;
        try {
            item = client.video(row.sourceVideoId(), session);
        } catch (SourceFailure ex) {
            mapper.updateMedia(id, null, "FAILED", null);
            throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE, "作品媒体获取失败：" + ex.getMessage());
        }
        ensureCover(userId, row, item.coverUrl(), session);
        ObjectRow object;
        try {
            object = media.fetchRequiredUrls(userId, item.playUrls(), MediaKind.VIDEO, session);
        } catch (SourceFailure | BusinessException ex) {
            mapper.updateMedia(id, null, item.playUrls().isEmpty() ? "UNAVAILABLE" : "FAILED", null);
            throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE, "作品媒体获取失败：" + ex.getMessage());
        }
        mapper.updateMedia(id, object.id(), "FETCHED", object.durationMs());
        return get(userId, id);
    }

    public ReferenceRow classify(long userId, long id, String contentType, String seriesName) {
        get(userId, id);
        mapper.updateClassification(userId, id, blankToNull(contentType, 32), blankToNull(seriesName, 64));
        return get(userId, id);
    }

    private static String blankToNull(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim();
        return v.length() > max ? v.substring(0, max) : v;
    }
}
