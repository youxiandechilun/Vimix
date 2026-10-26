package com.vimix.analysis.service;

import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.workbench.mapper.TaskMapper;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 删除报告目录条目，不触碰原视频、历史选用、任务及账单。与分析提交/保存共用参考视频行锁。 */
@Service
public class AnalysisDeletionService {
    private final AnalysisMapper analyses;
    private final ReferenceMapper references;
    private final TaskMapper tasks;
    private final Clock clock;

    public AnalysisDeletionService(AnalysisMapper analyses, ReferenceMapper references, TaskMapper tasks, Clock clock) {
        this.analyses = analyses;
        this.references = references;
        this.tasks = tasks;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteVersion(long userId, long analysisId) {
        var row = analyses.find(userId, analysisId).orElseThrow(BusinessException::notFound);
        lock(userId, row.referenceVideoId());
        if (analyses.findVisible(userId, analysisId).isEmpty()) return;
        requireFinished(userId, row.referenceVideoId());
        analyses.deleteVersion(userId, analysisId, clock.instant());
        updateStatus(userId, row.referenceVideoId());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteAll(long userId, long referenceId) {
        lock(userId, referenceId);
        requireFinished(userId, referenceId);
        analyses.deleteVersions(userId, referenceId, clock.instant());
        updateStatus(userId, referenceId);
    }

    private void lock(long userId, long referenceId) {
        analyses.lockReference(userId, referenceId).orElseThrow(BusinessException::notFound);
    }

    private void requireFinished(long userId, long referenceId) {
        tasks.activeAnalysis(userId, referenceId).ifPresent(task -> {
            throw new BusinessException(ErrorCode.CONFLICT, "UNKNOWN".equals(task.status())
                    ? "该视频的分析结果仍待核实，请待核实完成后再删除报告"
                    : "该视频仍有分析任务进行中，请等待任务结束后再删除报告");
        });
    }

    private void updateStatus(long userId, long referenceId) {
        references.updateAnalysisStatus(referenceId, analyses.versions(userId, referenceId).isEmpty() ? "NONE" : "DONE");
    }
}
