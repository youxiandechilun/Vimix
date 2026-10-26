package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.AdditionalAnswers.delegatesTo;

import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;
import com.vimix.analysis.service.AnalysisDeletionService;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.UserTaskMapper;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 在随机私有 MySQL 库验证删除隔离、目录与历史依据，以及保存/删除的真实行锁。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AnalysisDeletionMysqlTest extends ProjectConversationMysqlFixture {
    private AnalysisMapper reports;
    private ReferenceMapper references;
    private AnalysisService analyses;
    private AnalysisDeletionService deletions;
    private final VideoAnalysisReport body = new VideoAnalysisReport("覆盖", List.of(), List.of(), null, null,
            List.of(), List.of(), List.of(), null);

    @BeforeAll void services() {
        reports = mapper(AnalysisMapper.class);
        references = mapper(ReferenceMapper.class);
        analyses = analysisService(reports);
        deletions = deletionService(reports);
    }

    @Test void deletingVersionsRemovesDirectoriesButKeepsOriginalVideoRulesAndProjectEvidence() {
        long owner = user(), other = user(); var rule = rule(owner, "ADOPTED");
        long video = reference(owner, rule.creatorId());
        var first = save(owner, video);
        var second = save(owner, video);
        var project = projectService.create(owner, new ProjectService.Setup(rule.creatorId(), ProjectService.Mode.REFERENCE,
                ProjectService.ReplaceMode.NONE, "已有画布", video, null));
        projectService.select(owner, project.id(), "ANALYSIS", second.id(), true);
        jdbc.update("INSERT INTO project_element_binding(project_id,element_id,analysis_id,element_type,action,updated_at)"
                + " VALUES(?,'P1',?,'CHARACTER','KEEP',UTC_TIMESTAMP(3))", project.id(), second.id());
        reports.insertSample(rule.versionId(), second.id());
        var denied = assertThrows(BusinessException.class, () -> deletions.deleteVersion(other, second.id()));
        assertEquals(ErrorCode.NOT_FOUND, denied.code());
        assertThrows(BusinessException.class, () -> deletions.deleteAll(other, video));
        assertEquals(2, reports.versions(owner, video).size());

        deletions.deleteVersion(owner, second.id());
        assertEquals(List.of(first.id()), reports.versions(owner, video).stream().map(r -> r.id()).toList());
        assertEquals(first.id(), reports.latestByCreator(owner, rule.creatorId()).getFirst().id());
        assertEquals(first.id(), reports.latestTranscriptCandidates(owner, rule.creatorId(), null, 30).getFirst().analysisId());
        assertEquals("DONE", references.find(owner, video).orElseThrow().analysisStatus());
        assertThrows(BusinessException.class, () -> analyses.getVisible(owner, second.id()));
        assertThrows(BusinessException.class, () -> analyses.edit(owner, second.id(), null, "迟到修改", body));
        assertEquals(second.id(), analyses.get(owner, second.id()).row().id());
        assertEquals(second.id(), analyses.latestForProject(owner, video, project.id()).row().id());
        assertEquals(second.id(), analyses.selectedTranscripts(owner, List.of(second.id())).getFirst().analysisId());
        assertEquals(List.of(second.id()), reports.samples(rule.versionId()));
        long originalRuleId = reports.ruleVersion(rule.versionId()).orElseThrow().ruleId();
        assertTrue(reports.availableRuleSample(owner, rule.creatorId(), originalRuleId, second.id(), false));
        assertFalse(reports.availableRuleSample(owner, rule.creatorId(), Long.MAX_VALUE, second.id(), false));
        assertTrue(reports.availableRuleSample(owner, rule.creatorId(), Long.MAX_VALUE, second.id(), true));
        assertFalse(reports.availableRuleSample(other, rule.creatorId(), originalRuleId, second.id(), true));
        assertThrows(BusinessException.class, () -> projectService.select(owner, project.id(), "ANALYSIS", second.id(), true));
        assertEquals(2, projectService.selections(owner, project.id()).size());
        deletions.deleteVersion(owner, second.id()); // 重试不触碰其他版本。
        assertEquals(1, reports.versions(owner, video).size());

        deletions.deleteAll(owner, video);
        assertTrue(reports.versions(owner, video).isEmpty());
        assertTrue(reports.latestByCreator(owner, rule.creatorId()).isEmpty());
        assertTrue(reports.latestTranscriptCandidates(owner, rule.creatorId(), null, 30).isEmpty());
        assertEquals("NONE", references.find(owner, video).orElseThrow().analysisStatus());
        assertEquals(second.id(), analyses.latestForProject(owner, video, project.id()).row().id());
        assertNull(analyses.latestForProject(owner, video, project(owner).id()));
        assertEquals(2, reports.maxVersion(video));
        assertEquals(3, save(owner, video).versionNo());
    }

    @Test void activeAndUncertainTasksBlockDeletionWithoutChangingReportsOrTaskHistory() {
        long owner = user(), video = reference(owner, null); var saved = save(owner, video);
        long task = analysisTask(owner, video, "QUEUED");
        for (String status : List.of("QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN")) {
            jdbc.update("UPDATE business_task SET status=? WHERE id=?", status, task);
            assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                    () -> deletions.deleteVersion(owner, saved.id())).code());
            assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                    () -> deletions.deleteAll(owner, video)).code());
            assertEquals(1, reports.versions(owner, video).size());
        }
        jdbc.update("UPDATE business_task SET status='SUCCEEDED' WHERE id=?", task);
        deletions.deleteAll(owner, video);
        assertEquals("SUCCEEDED", tasks.find(task).orElseThrow().status());
        assertTrue(reports.find(owner, saved.id()).isPresent());
    }

    @Test void deletingTheSavedTaskVersionDoesNotRelinkToAnotherVersionFromThatTask() {
        long owner = user(), video = reference(owner, null), task = analysisTask(owner, video, "SUCCEEDED");
        var first = save(owner, video);
        var second = save(owner, video);
        jdbc.update("UPDATE video_analysis SET task_id=? WHERE id IN (?,?)", task, first.id(), second.id());
        jdbc.update("INSERT INTO agent_unit(unit_id,user_id,task_id,purpose,token_hash,status,reference_video_id,saved_analysis_id,created_at)"
                + " VALUES(?,?,?,'ANALYSIS',REPEAT('a',64),'SUCCEEDED',?,?,UTC_TIMESTAMP(3))", key(), owner, task, video, second.id());
        String expression = UserTaskMapper.COLUMNS.substring(UserTaskMapper.COLUMNS.lastIndexOf(", CASE WHEN saved.id") + 2);
        String query = "SELECT " + expression + " FROM business_task t JOIN reference_video r ON r.id=t.reference_video_id"
                + " LEFT JOIN agent_unit u ON u.task_id=t.id" + UserTaskMapper.ANALYSIS + " WHERE t.id=?";
        assertEquals(second.id(), jdbc.queryForObject(query, Long.class, task));
        deletions.deleteVersion(owner, second.id());
        assertNull(jdbc.queryForObject(query, Long.class, task));
        assertTrue(reports.findVisible(owner, first.id()).isPresent());
    }

    @Test void concurrentSaveWaitsForDeleteAndAllocatesANewVersionWithConsistentStatus() throws Exception {
        long owner = user(), video = reference(owner, null); save(owner, video);
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        var delayed = mock(AnalysisMapper.class, delegatesTo(reports));
        doAnswer(call -> { var row = reports.lockReference(owner, video); locked.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS)); return row; }).when(delayed).lockReference(owner, video);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var deletion = executor.submit(() -> deletionService(delayed).deleteAll(owner, video));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var saving = executor.submit(() -> save(owner, video));
            try { assertThrows(TimeoutException.class, () -> saving.get(200, TimeUnit.MILLISECONDS)); }
            finally { release.countDown(); }
            deletion.get(10, TimeUnit.SECONDS);
            assertEquals(2, saving.get(10, TimeUnit.SECONDS).versionNo());
            assertEquals(1, reports.versions(owner, video).size());
            assertEquals("DONE", references.find(owner, video).orElseThrow().analysisStatus());
        } finally { release.countDown(); }
    }

    private AnalysisService analysisService(AnalysisMapper mapper) {
        return proxy(new AnalysisService(mapper, references, mock(ReferenceService.class), json, clock), AnalysisService.class);
    }
    private AnalysisDeletionService deletionService(AnalysisMapper mapper) {
        return proxy(new AnalysisDeletionService(mapper, references, tasks, clock), AnalysisDeletionService.class);
    }
    private com.vimix.analysis.model.AnalysisModels.AnalysisRow save(long owner, long video) {
        return analyses.save(owner, video, null, "报告", body, null, null, false, false);
    }
    private long analysisTask(long owner, long video, String status) {
        long task = task(owner, project(owner).id(), "ANALYSIS", status);
        jdbc.update("UPDATE business_task SET reference_video_id=? WHERE id=?", video, task);
        return task;
    }
}
