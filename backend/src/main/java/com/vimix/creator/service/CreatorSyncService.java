package com.vimix.creator.service;

import com.vimix.asset.service.CapacityService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.mapper.CreatorMapper;
import com.vimix.creator.model.CreatorRows.CreatorRow;
import com.vimix.creator.model.CreatorRows.SyncJobRow;
import com.vimix.creator.model.SourceDtos.PostPage;
import com.vimix.creator.model.SourceDtos.VideoItem;
import com.vimix.creator.service.SourceClient.SourceFailure;
import com.vimix.creator.service.SourceClient.SourceSession;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

/**
 * 作品目录同步：按页调用 F2 现成分页，以作品 ID 去重；记录实际数量、时间范围、游标与停止原因。
 * 只同步目录与封面，不下载全部视频、不分析、不扣积分。没有可靠完成标识时不显示“全部同步完成”。
 */
@Service
public class CreatorSyncService {

    private static final Logger log = LoggerFactory.getLogger(CreatorSyncService.class);
    private static final int PAGE_SIZE = 18;

    private final CreatorMapper mapper;
    private final SourceClient client;
    private final SourceConnectionService connections;
    private final ReferenceService references;
    private final CapacityService capacity;
    private final Executor executor;
    private final Clock clock;

    public CreatorSyncService(CreatorMapper mapper, SourceClient client, SourceConnectionService connections,
            @Lazy ReferenceService references, CapacityService capacity, @Qualifier("jobExecutor") Executor executor,
            Clock clock) {
        this.mapper = mapper;
        this.client = client;
        this.connections = connections;
        this.references = references;
        this.capacity = capacity;
        this.executor = executor;
        this.clock = clock;
    }

    private long referenceCount(long userId, long creatorId) {
        return references.list(userId, creatorId, null, null, null, "time", 1, 1).total();
    }

    public List<SyncJobRow> jobs(long creatorId) {
        return mapper.jobs(creatorId, 10);
    }

    /** 博主超出当前容量时暂停全量同步，已有资料仍可读。 */
    public SyncJobRow start(long userId, long creatorId, int pages) {
        CreatorRow creator = mapper.find(userId, creatorId).orElseThrow(BusinessException::notFound);
        if (capacity.creatorsOverLimit(userId)) {
            throw new BusinessException(ErrorCode.CAPACITY_EXCEEDED, "博主数量超过当前会员上限，已暂停同步；可移出部分博主或续费");
        }
        if (mapper.runningJobs(creatorId) > 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "该博主正在同步，请稍后查看结果");
        }
        GeneratedId key = new GeneratedId();
        mapper.insertJob(key, creatorId, userId, pages, SourceClient.SOURCE_NAME, clock.instant());
        mapper.updateSync(creatorId, "SYNCING", null);
        long jobId = key.value();
        executor.execute(() -> run(userId, creator, jobId, pages));
        return mapper.job(jobId).orElseThrow();
    }

    private void run(long userId, CreatorRow creator, long jobId, int pages) {
        SourceSession session = connections.session(userId).orElse(null);
        long cursor = 0;
        int fetched = 0;
        int created = 0;
        Instant earliest = null;
        Instant latest = null;
        Boolean hasMore = null;
        String stop = "COMPLETED_RANGE";
        String error = null;
        try {
            for (int page = 0; page < pages; page++) {
                PostPage result;
                try {
                    result = client.posts(creator.sourceUid(), cursor, PAGE_SIZE, session);
                } catch (SourceFailure ex) {
                    stop = page > 0 && session == null ? "LOGIN_REQUIRED" : "FAILED";
                    error = ex.getMessage();
                    break;
                }
                for (VideoItem item : result.items()) {
                    if (item.awemeId() == null) {
                        continue;
                    }
                    var upserted = references.upsert(userId, creator.id(), item);
                    fetched++;
                    if (upserted.created()) {
                        created++;
                        references.ensureCover(userId, upserted.row(), item.coverUrl(), session);
                    }
                    Instant published = upserted.row().publishedAt();
                    if (published != null) {
                        earliest = earliest == null || published.isBefore(earliest) ? published : earliest;
                        latest = latest == null || published.isAfter(latest) ? published : latest;
                    }
                }
                hasMore = result.hasMore();
                if (!result.hasMore()) {
                    // 访客身份下上游常提前返回 has_more=false；与主页作品数不符时不视为已到末页
                    boolean short_ = creator.videoCount() != null && referenceCount(userId, creator.id()) < creator.videoCount();
                    stop = session == null && short_ ? "GUEST_LIMITED" : "NO_MORE";
                    break;
                }
                if (!result.cursorAdvanced() || result.cursor() == null) {
                    stop = "CURSOR_STALLED";
                    break;
                }
                if (result.items().isEmpty() && session == null) {
                    stop = "LOGIN_REQUIRED";
                    break;
                }
                cursor = result.cursor();
            }
        } catch (RuntimeException ex) {
            log.error("博主同步失败 creator={}", creator.id(), ex);
            stop = "FAILED";
            error = "同步过程中断";
        }
        Instant now = clock.instant();
        String status = switch (stop) {
            case "FAILED" -> fetched > 0 ? "PARTIAL" : "FAILED";
            case "LOGIN_REQUIRED", "CURSOR_STALLED", "GUEST_LIMITED" -> "PARTIAL";
            default -> "DONE";
        };
        mapper.updateJob(new SyncJobRow(jobId, creator.id(), userId, pages, status, fetched, created, earliest, latest,
                String.valueOf(cursor), hasMore, stop, error, SourceClient.SOURCE_NAME, null, now));
        mapper.updateSync(creator.id(), status, now);
    }
}
