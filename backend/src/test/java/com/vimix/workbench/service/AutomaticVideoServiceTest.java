package com.vimix.workbench.service;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.AutomaticVideoMapper;
import com.vimix.workbench.mapper.AutomaticVideoMapper.Run;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 自动成片调度只推进已交付片段的本机合成，不把未知生成结果当成成功或重新提交。 */
class AutomaticVideoServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-26T03:00:00Z");
    private static final long SOURCE = 70, USER = 7, PROJECT = 8, PLAN = 9, COMPOSE = 80;
    private AutomaticVideoMapper automatic;
    private TaskMapper tasks;
    private ComposeService compose;
    private ProjectMapper projects;
    private AutomaticVideoService service;

    @BeforeEach
    void services() {
        automatic = mock(AutomaticVideoMapper.class);
        tasks = mock(TaskMapper.class);
        compose = mock(ComposeService.class);
        projects = mock(ProjectMapper.class);
        service = new AutomaticVideoService(automatic, tasks, compose, projects, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test void successfulAutomaticCompositionReleasesOnlyUnreferencedFrozenObjects() {
        var storage=mock(com.vimix.asset.service.StorageService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"storage",storage);
        when(tasks.find(SOURCE)).thenReturn(Optional.of(task(SOURCE,"GENERATE","SUCCEEDED")));
        when(compose.composeAutomatic(USER,PROJECT,PLAN,SOURCE)).thenReturn(task(COMPOSE,"COMPOSE","SUCCEEDED"));
        when(automatic.finish(eq(SOURCE),eq("SUCCEEDED"),isNull(),any())).thenReturn(1);
        var a=mock(com.vimix.workbench.model.WorkbenchRows.CandidateRow.class);
        var b=mock(com.vimix.workbench.model.WorkbenchRows.CandidateRow.class);
        when(a.objectId()).thenReturn(400L); when(b.objectId()).thenReturn(400L);
        when(tasks.candidatesByTask(SOURCE)).thenReturn(List.of(a,b));
        service.advance(run(null));
        var order=inOrder(automatic,storage);
        order.verify(automatic).finish(eq(SOURCE),eq("SUCCEEDED"),isNull(),any());
        order.verify(storage).deleteIfUnreferenced(400L);
        verifyNoMoreInteractions(storage);
    }

    @ParameterizedTest
    @ValueSource(strings = {"QUEUED", "RUNNING", "UNKNOWN", "CANCEL_REQUESTED"})
    void incompleteOrUnknownGenerationNeverStartsComposition(String status) {
        when(tasks.find(SOURCE)).thenReturn(Optional.of(task(SOURCE, "GENERATE", status)));
        service.advance(run(null));
        service.advance(run(null));
        verifyNoInteractions(compose, automatic, projects);
        verify(tasks, times(2)).find(SOURCE);
        verifyNoMoreInteractions(tasks);
    }

    @Test
    void successfulGenerationStartsTheExactPlanAndPersistsTheCompositionId() {
        when(tasks.find(SOURCE)).thenReturn(Optional.of(task(SOURCE, "GENERATE", "SUCCEEDED")));
        when(compose.composeAutomatic(USER, PROJECT, PLAN, SOURCE)).thenReturn(task(COMPOSE, "COMPOSE", "RUNNING"));
        service.advance(run(null));
        verify(compose).composeAutomatic(USER, PROJECT, PLAN, SOURCE);
        verify(automatic).linkCompose(SOURCE, COMPOSE, NOW);
        verify(automatic, never()).finish(anyLong(), anyString(), any(), any());
        verifyNoInteractions(projects);
    }

    @Test
    void persistedCompositionReusesTheSourceIdentityAcrossTicksAndRecordsItsTerminalState() {
        when(tasks.find(SOURCE)).thenReturn(Optional.of(task(SOURCE, "GENERATE", "SUCCEEDED")));
        when(compose.composeAutomatic(USER, PROJECT, PLAN, SOURCE))
                .thenReturn(task(COMPOSE, "COMPOSE", "RUNNING"), task(COMPOSE, "COMPOSE", "SUCCEEDED"));
        Run persisted = run(COMPOSE);
        service.advance(persisted);
        verify(automatic, never()).finish(anyLong(), anyString(), any(), any());
        service.advance(persisted);
        verify(compose, times(2)).composeAutomatic(USER, PROJECT, PLAN, SOURCE);
        verifyNoMoreInteractions(compose);
        verify(automatic, never()).linkCompose(anyLong(), anyLong(), any());
        verify(automatic).finish(SOURCE, "SUCCEEDED", null, NOW);
        verifyNoInteractions(projects);
    }

    @Test
    void synchronousCompositionCanFinishInTheFirstTick() {
        when(tasks.find(SOURCE)).thenReturn(Optional.of(task(SOURCE, "GENERATE", "SUCCEEDED")));
        when(compose.composeAutomatic(USER, PROJECT, PLAN, SOURCE)).thenReturn(task(COMPOSE, "COMPOSE", "SUCCEEDED"));
        service.advance(run(null));
        var order = inOrder(automatic);
        order.verify(automatic).linkCompose(SOURCE, COMPOSE, NOW);
        order.verify(automatic).finish(SOURCE, "SUCCEEDED", null, NOW);
        verifyNoInteractions(projects);
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "PARTIAL", "CANCELLED"})
    void undeliveredGenerationPausesWithOnlyOneNoticeEvenIfAStaleRunIsRetried(String status) {
        when(tasks.find(SOURCE)).thenReturn(Optional.of(task(SOURCE, "GENERATE", status)));
        when(automatic.finish(eq(SOURCE), eq("FAILED"), anyString(), eq(NOW))).thenReturn(1, 0);
        service.advance(run(null));
        service.advance(run(null));
        verifyNoInteractions(compose);
        verify(projects).insertNoticeOnce(eq(PROJECT), eq("automatic-video-paused:" + SOURCE),
                contains("已生成的图片和视频仍可查看"), eq(NOW));
        verifyNoMoreInteractions(projects);
    }

    @Test
    void missingGenerationProducesOnePersistentFailureNotice() {
        when(tasks.find(SOURCE)).thenReturn(Optional.empty());
        when(automatic.finish(SOURCE, "FAILED", "生成任务已不可用", NOW)).thenReturn(1, 0);
        service.advance(run(null));
        service.advance(run(null));
        verify(projects).insertNoticeOnce(PROJECT, "automatic-video-paused:" + SOURCE, "生成任务已不可用", NOW);
        verifyNoMoreInteractions(projects);
        verifyNoInteractions(compose);
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "CANCELLED"})
    void compositionFailureKeepsTheGeneratedClipsAndDoesNotRequestRegeneration(String status) {
        when(tasks.find(SOURCE)).thenReturn(Optional.of(task(SOURCE, "GENERATE", "SUCCEEDED")));
        when(compose.composeAutomatic(USER, PROJECT, PLAN, SOURCE)).thenReturn(task(COMPOSE, "COMPOSE", status));
        when(automatic.finish(eq(SOURCE), eq("FAILED"), anyString(), eq(NOW))).thenReturn(1);
        service.advance(run(COMPOSE));
        verify(projects).insertNoticeOnce(eq(PROJECT), eq("automatic-video-paused:" + SOURCE),
                contains("无需重新生成片段"), eq(NOW));
        verify(automatic, never()).linkCompose(anyLong(), anyLong(), any());
        verify(tasks).find(SOURCE);
        verifyNoMoreInteractions(tasks);
    }

    @Test
    void rejectedCompositionIsRecordedOnceAndDoesNotStopOtherPendingRuns() {
        Run rejected = run(null);
        Run next = new Run(71, USER, PROJECT, 10, "AUTO", null, "WAITING", null, NOW, NOW);
        when(automatic.pending()).thenReturn(List.of(rejected, next));
        when(tasks.find(SOURCE)).thenReturn(Optional.of(task(SOURCE, "GENERATE", "SUCCEEDED")));
        when(tasks.find(71)).thenReturn(Optional.of(task(71, "GENERATE", "SUCCEEDED")));
        when(compose.composeAutomatic(USER, PROJECT, PLAN, SOURCE))
                .thenThrow(new BusinessException(ErrorCode.BAD_REQUEST, "片段文件缺失"));
        when(compose.composeAutomatic(USER, PROJECT, 10, 71)).thenReturn(task(81, "COMPOSE", "RUNNING"));
        when(automatic.finish(SOURCE, "FAILED", "片段文件缺失", NOW)).thenReturn(1, 0);
        service.tick();
        service.tick();
        verify(projects).insertNoticeOnce(PROJECT, "automatic-video-paused:" + SOURCE, "片段文件缺失", NOW);
        verify(automatic, times(2)).linkCompose(71, 81, NOW);
        verifyNoMoreInteractions(projects);
    }

    @Test
    void transientSchedulingFailureRetriesTheSameSourceWithoutMarkingDeliveryFailed() {
        when(automatic.pending()).thenReturn(List.of(run(null)));
        when(tasks.find(SOURCE)).thenReturn(Optional.of(task(SOURCE, "GENERATE", "SUCCEEDED")));
        when(compose.composeAutomatic(USER, PROJECT, PLAN, SOURCE))
                .thenThrow(new IllegalStateException("本机队列暂不可用"))
                .thenReturn(task(COMPOSE, "COMPOSE", "RUNNING"));
        service.tick();
        verify(automatic, never()).linkCompose(anyLong(), anyLong(), any());
        service.tick();
        verify(compose, times(2)).composeAutomatic(USER, PROJECT, PLAN, SOURCE);
        verify(automatic).linkCompose(SOURCE, COMPOSE, NOW);
        verify(automatic, never()).finish(anyLong(), anyString(), any(), any());
        verifyNoInteractions(projects);
    }

    private static Run run(Long composeId) {
        return new Run(SOURCE, USER, PROJECT, PLAN, "CONTINUOUS", composeId,
                composeId == null ? "WAITING" : "COMPOSING", null, NOW, NOW);
    }

    private static TaskRow task(long id, String type, String status) {
        return new TaskRow(id, USER, PROJECT, null, type, status, "fixture-" + id, PLAN, null, null,
                null, null, 0, 2, null, null, null, null, false, NOW, NOW);
    }
}
