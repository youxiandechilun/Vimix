package com.vimix.workbench.service;

import com.vimix.common.web.BusinessException;
import com.vimix.workbench.mapper.AutomaticVideoMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 自动链后半程只调本机合成，重复调度复用同一个合成任务，不重复请求生成供应商。 */
@Service
public class AutomaticVideoService {
    private static final Logger log = LoggerFactory.getLogger(AutomaticVideoService.class);
    private final AutomaticVideoMapper automatic;
    private final TaskMapper tasks;
    private final ComposeService compose;
    private final ProjectMapper projects;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.vimix.asset.service.StorageService storage;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.vimix.workbench.mapper.GenerationQualityMapper quality;

    public AutomaticVideoService(AutomaticVideoMapper automatic, TaskMapper tasks, ComposeService compose,
            ProjectMapper projects, Clock clock) {
        this.automatic = automatic; this.tasks = tasks; this.compose = compose; this.projects = projects; this.clock = clock;
    }

    @Scheduled(fixedDelay = 3000, initialDelay = 3000)
    public void tick() {
        for (var run : automatic.pending()) {
            try { advance(run); }
            catch (BusinessException invalid) { fail(run, invalid.getMessage()); }
            catch (RuntimeException transientFailure) { log.warn("自动成片调度稍后重试 task={}", run.taskId(), transientFailure); }
        }
    }

    void advance(AutomaticVideoMapper.Run run) {
        var generation = tasks.find(run.taskId()).orElse(null);
        if (generation == null) { fail(run, "生成任务已不可用"); return; }
        if (!"SUCCEEDED".equals(generation.status())) {
            if (java.util.Set.of("FAILED", "PARTIAL", "CANCELLED").contains(generation.status())) {
                fail(run, "VIDEO_QUALITY_BLOCKED".equals(generation.errorCode()) ? generation.errorMessage()
                        : "部分片段未交付，自动成片已暂停；已生成的图片和视频仍可查看");
            }
            return;
        }
        if (quality!=null && quality.byTask(run.taskId()).stream().anyMatch(r->!java.util.Set.of("PASS","ACCEPTED").contains(r.state()))) return;
        var composed = compose.composeAutomatic(run.userId(), run.projectId(), run.planVersionId(), run.taskId());
        if (run.composeTaskId() == null) automatic.linkCompose(run.taskId(), composed.id(), clock.instant());
        if ("SUCCEEDED".equals(composed.status()) && automatic.finish(run.taskId(), "SUCCEEDED", null, clock.instant())==1)
            releaseFinishedReferences(run);
        else if (java.util.Set.of("FAILED", "CANCELLED").contains(composed.status())) fail(run, "片段已生成，合成未完成，可重新合成而无需重新生成片段");
    }

    private void fail(AutomaticVideoMapper.Run run, String message) {
        if (automatic.finish(run.taskId(), "FAILED", message, clock.instant()) != 1) return;
        projects.insertNoticeOnce(run.projectId(), "automatic-video-paused:" + run.taskId(), message, clock.instant());
        releaseFinishedReferences(run);
    }

    private void releaseFinishedReferences(AutomaticVideoMapper.Run run) {
        if (storage==null) return;
        // 活动生成转合成期间的保护已经解除；仍有候选、作品或其他任务引用的文件会继续保留。
        tasks.candidatesByTask(run.taskId()).stream().map(c->c.objectId()).filter(java.util.Objects::nonNull)
                .distinct().forEach(storage::deleteIfUnreferenced);
    }
}
