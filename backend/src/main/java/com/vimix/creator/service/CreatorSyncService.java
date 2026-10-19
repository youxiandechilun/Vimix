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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ApplicationArguments;
import com.vimix.asset.model.StorageRows.MediaKind;

/**
 * 作品目录同步：按页调用 F2 现成分页，以作品 ID 去重；记录实际数量、时间范围、游标与停止原因。
 * 只同步目录与封面，不下载全部视频、不分析、不扣积分。没有可靠完成标识时不显示“全部同步完成”。
 */
@Service
public class CreatorSyncService implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(CreatorSyncService.class);
    private static final int PAGE_SIZE = 18;
    public static final int DEFAULT_PAGE_LIMIT = 200;

    private final CreatorMapper mapper;
    private final SourceClient client;
    private final SourceConnectionService connections;
    private final ReferenceService references;
    private final CapacityService capacity;
    private final Executor executor;
    private final Clock clock;
    private final SourceMediaService media;

    public CreatorSyncService(CreatorMapper mapper, SourceClient client, SourceConnectionService connections,
            @Lazy ReferenceService references, CapacityService capacity, @Qualifier("jobExecutor") Executor executor,
            Clock clock, SourceMediaService media) {
        this.mapper = mapper;
        this.client = client;
        this.connections = connections;
        this.references = references;
        this.capacity = capacity;
        this.executor = executor;
        this.clock = clock;
        this.media = media;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        mapper.interruptOldJobs();
        mapper.interruptOldSyncs();
    }

    private long referenceCount(long userId, long creatorId) {
        return references.list(userId, creatorId, null, null, null, "time", 1, 1).total();
    }

    public List<SyncJobRow> jobs(long creatorId) {
        return mapper.jobs(creatorId, 10);
    }

    /** 博主超出当前容量时暂停全量同步，已有资料仍可读。 */
    public SyncJobRow start(long userId, long creatorId, int pages) {
        return start(userId, creatorId, pages, true);
    }

    public SyncJobRow start(long userId, long creatorId, int pages, boolean resume) {
        CreatorRow creator = mapper.find(userId, creatorId).orElseThrow(BusinessException::notFound);
        if (capacity.creatorsOverLimit(userId)) {
            throw new BusinessException(ErrorCode.CAPACITY_EXCEEDED, "博主数量超过当前会员上限，已暂停同步；可移出部分博主或续费");
        }
        if (mapper.runningJobs(creatorId) > 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "该博主正在同步，请稍后查看结果");
        }
        int pageLimit = Math.max(1, Math.min(pages, DEFAULT_PAGE_LIMIT));
        var previous = mapper.jobs(creatorId, 1).stream().findFirst().orElse(null);
        long candidateCursor = resume ? resumableCursor(previous) : 0;
        if (candidateCursor > 0) {
            var pool = connections.accounts(userId);
            var priorAccount = pool.accounts().stream().filter(a -> a.id() == previous.sourceAccountId()).findFirst();
            // 用户移除、停用或明确切换固定账号后，新任务从首页开始，不跨账号复用游标。
            if (priorAccount.isEmpty() || !priorAccount.get().enabled()
                    || ("FIXED".equals(pool.policy().strategy()) && !java.util.Objects.equals(pool.policy().preferredAccountId(), previous.sourceAccountId()))) {
                candidateCursor = 0;
            } else if (pool.policy().pausedUntil() != null && pool.policy().pausedUntil().isAfter(clock.instant())) {
                throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE, "抖音请求频繁，采集已暂缓；稍后可继续获取");
            }
        }
        long startCursor = candidateCursor;
        // 未记录账号的旧任务不可安全复用游标；登录后从首页重新遍历，自动走完后续分页。
        SourceSession selectedSession;
        if (startCursor > 0) {
            selectedSession = connections.accountSession(userId, previous.sourceAccountId());
            try { connections.requireUsable(selectedSession); }
            catch (SourceFailure ex) { throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE, ex.getMessage()); }
        } else selectedSession = connections.session(userId).orElse(null);
        Long accountId = selectedSession == null ? null : selectedSession.accountId();
        GeneratedId key = new GeneratedId();
        mapper.insertJob(key, creatorId, userId, pageLimit, SourceClient.SOURCE_NAME, clock.instant(), accountId);
        mapper.updateSync(creatorId, "SYNCING", null);
        long jobId = key.value();
        try {
            executor.execute(() -> run(userId, creator, jobId, pageLimit, selectedSession, startCursor));
        } catch (RejectedExecutionException ex) {
            Instant now = clock.instant();
            mapper.updateJob(new SyncJobRow(jobId, creatorId, userId, pageLimit, "FAILED", 0, 0, null, null,
                    String.valueOf(startCursor), startCursor > 0 ? true : null, "FAILED", "后台任务繁忙，请稍后继续获取",
                    SourceClient.SOURCE_NAME, null, now, accountId));
            mapper.updateSync(creatorId, "PARTIAL", now);
            throw new BusinessException(ErrorCode.SOURCE_UNAVAILABLE, "后台任务繁忙，请稍后继续获取");
        }
        return mapper.job(jobId).orElseThrow();
    }

    private static long resumableCursor(SyncJobRow job) {
        if (job == null || job.sourceAccountId() == null || !Boolean.TRUE.equals(job.hasMore())
                || "CURSOR_STALLED".equals(job.stopReason())) return 0;
        try { return Math.max(0, Long.parseLong(job.nextCursor())); }
        catch (NumberFormatException ex) { return 0; }
    }

    /** 封面按页排队，避免大量单张下载挤满业务任务队列；媒体失败不终止目录分页。 */
    private void submitMedia(Runnable task) {
        try {
            executor.execute(() -> {
                try { task.run(); }
                catch (RuntimeException ex) { log.info("目录媒体暂未更新，保留已有封面"); }
            });
        } catch (RejectedExecutionException ex) { log.info("目录媒体队列繁忙，优先继续获取作品目录"); }
    }

    private static boolean accountBlocked(SourceFailure ex) {
        return List.of("LOGIN_REQUIRED", "VERIFICATION_REQUIRED", "RATE_LIMITED", "ACCOUNT_PAUSED").contains(ex.code());
    }

    private void run(long userId, CreatorRow creator, long jobId, int pages, SourceSession session, long startCursor) {
        long cursor = startCursor;
        int fetched = 0;
        int created = 0;
        Instant earliest = null;
        Instant latest = null;
        Boolean hasMore = startCursor > 0 ? true : null;
        String stop = "COMPLETED_RANGE";
        String error = null;
        Long reportedCount = creator.videoCount();
        Long accountId = session == null ? null : session.accountId();
        var seenCursors = new HashSet<Long>();
        seenCursors.add(cursor);
        var seenVideos = new HashSet<String>();
        try {
            try {
                var profile = client.profile(creator.sourceUid(), session);
                if (profile.videoCount() != null) reportedCount = profile.videoCount();
                mapper.updateProfile(creator.id(), profile.nickname(), profile.signature(), null, profile.followerCount(), profile.videoCount());
                submitMedia(() -> media.fetch(userId, profile.avatarUrl(), MediaKind.IMAGE, session)
                        .ifPresent(obj -> mapper.updateProfile(creator.id(), profile.nickname(), profile.signature(), obj.id(), profile.followerCount(), profile.videoCount())));
            } catch (SourceFailure ex) {
                if (accountBlocked(ex)) throw ex;
                log.info("博主基本资料暂未更新 creator={}", creator.id());
            } catch (RuntimeException ex) {
                log.info("博主基本资料暂未更新 creator={}", creator.id());
            }
            for (int page = 0; page < pages; page++) {
                PostPage result = client.posts(creator.sourceUid(), cursor, PAGE_SIZE, session);
                var covers = new ArrayList<Runnable>();
                for (VideoItem item : result.items()) {
                    if (item.awemeId() == null || item.awemeId().isBlank() || !seenVideos.add(item.awemeId())) {
                        continue;
                    }
                    var upserted = references.upsert(userId, creator.id(), item);
                    fetched++;
                    if (upserted.created()) {
                        created++;
                    }
                    if (upserted.row().coverObjectId() == null) covers.add(() -> references.ensureCover(userId, upserted.row(), item.coverUrl(), session));
                    Instant published = upserted.row().publishedAt();
                    if (published != null) {
                        earliest = earliest == null || published.isBefore(earliest) ? published : earliest;
                        latest = latest == null || published.isAfter(latest) ? published : latest;
                    }
                }
                hasMore = result.hasMore();
                boolean advanced = result.cursorAdvanced() && result.cursor() != null && result.cursor() > 0
                        && seenCursors.add(result.cursor());
                if (advanced) cursor = result.cursor();
                mapper.updateJob(new SyncJobRow(jobId, creator.id(), userId, pages, "RUNNING", fetched, created,
                        earliest, latest, String.valueOf(cursor), hasMore, null, null,
                        SourceClient.SOURCE_NAME, null, null, accountId));
                if (!covers.isEmpty()) submitMedia(() -> covers.forEach(Runnable::run));
                if (!result.hasMore()) {
                    // 登录也不保证上游提供全部作品；数量未覆盖主页显示值时保留“部分作品”。
                    boolean missingReportedWorks = reportedCount != null && referenceCount(userId, creator.id()) < reportedCount;
                    stop = missingReportedWorks ? (result.guest() ? "GUEST_LIMITED" : "UPSTREAM_LIMITED") : "NO_MORE";
                    break;
                }
                if (!advanced) {
                    stop = "CURSOR_STALLED";
                    break;
                }
                if (result.items().isEmpty() && session == null) {
                    stop = "LOGIN_REQUIRED";
                    break;
                }
            }
        } catch (SourceFailure ex) {
            stop = accountBlocked(ex) ? ex.code() : "FAILED";
            error = ex.getMessage();
        } catch (RuntimeException ex) {
            log.error("博主同步失败 creator={}", creator.id(), ex);
            stop = "FAILED";
            error = "获取过程中断，已保留进度，可继续获取";
        }
        Instant now = clock.instant();
        String status = "PARTIAL";
        if ("NO_MORE".equals(stop)) status = "DONE";
        else if ("FAILED".equals(stop) && fetched == 0 && hasMore == null) status = "FAILED";
        mapper.updateJob(new SyncJobRow(jobId, creator.id(), userId, pages, status, fetched, created, earliest, latest,
                String.valueOf(cursor), hasMore, stop, error, SourceClient.SOURCE_NAME, null, now, accountId));
        mapper.updateSync(creator.id(), status, now);
    }
}
