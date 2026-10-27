package com.vimix.analysis.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.mapper.UserTaskMapper;
import com.vimix.workbench.model.UserTaskModels.UserTaskRow;
import com.vimix.workbench.model.UserTaskModels.TaskListQuery;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.UserTaskService;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnalysisTaskCompletionTest {
    @Test
    void aSavedResultRemainsAvailableWhenTheModelsFinalStepFails() {
        var references = mock(ReferenceMapper.class);
        var tasks = mock(TaskMapper.class);
        var service = new AnalysisTaskService(mock(ReferenceService.class), references, mock(CreatorService.class),
                mock(AnalysisService.class), mock(ModelCatalogService.class), mock(AnalysisSubmissionService.class),
                mock(AnalysisTaskRunner.class), tasks, Clock.systemUTC());
        var unit = mock(AgentUnitRow.class);
        when(unit.purpose()).thenReturn("ANALYSIS");
        when(unit.referenceVideoId()).thenReturn(2L);
        when(unit.savedAnalysisId()).thenReturn(20L);
        when(unit.savedRuleVersionId()).thenReturn(null);
        var task = mock(TaskRow.class);
        when(task.id()).thenReturn(3L);
        when(tasks.steps(3)).thenReturn(List.of());
        service.complete(unit, task, new UnitResult("test", "failed", null, "private provider detail", null, false));
        verify(references).updateAnalysisStatus(2, "DONE");
        verify(tasks).updateStatus(eq(3L), eq("FAILED"), eq("UNIT_FAILED"), eq("模型执行未完成，已保存结果可从来源查看"), any());
        var mapper = mock(UserTaskMapper.class);
        when(mapper.listFiltered(7, new TaskListQuery("FAILED", "ANALYSIS", null, null, null, null), 20, 0)).thenReturn(List.of(
                new UserTaskRow(3, "ANALYSIS", "FAILED", "视频", null, null, 2, 3, "UNIT_FAILED", null, null, 2L, null,
                        null, null, null, null, null, null, false, 20L, false)));
        var view = new UserTaskService(mapper).list(7, "FAILED", "ANALYSIS", 1, 20).list().getFirst();
        assertEquals("模型执行未完成，已保存结果可从来源查看", view.errorMessage());
        assertEquals(2L, view.referenceVideoId());
        assertEquals(20L, view.analysisId());
    }

    @Test
    void failedAndInterruptedModelExecutionsAreNotReportedAsMissingSaveOperations() {
        for (String status : List.of("failed", "interrupted", "completed")) {
            var references = mock(ReferenceMapper.class);
            var tasks = mock(TaskMapper.class);
            var service = new AnalysisTaskService(mock(ReferenceService.class), references, mock(CreatorService.class),
                    mock(AnalysisService.class), mock(ModelCatalogService.class), mock(AnalysisSubmissionService.class),
                    mock(AnalysisTaskRunner.class), tasks, Clock.systemUTC());
            var unit = mock(AgentUnitRow.class);
            when(unit.purpose()).thenReturn("ANALYSIS");
            when(unit.referenceVideoId()).thenReturn(2L);
            when(unit.savedAnalysisId()).thenReturn(null);
            when(unit.savedRuleVersionId()).thenReturn(null);
            var task = mock(TaskRow.class);
            when(task.id()).thenReturn(3L);
            when(tasks.steps(3)).thenReturn(List.of());
            String detail = "failed".equals(status) ? "Responses terminal text differs from streamed text"
                    : "https://private.example/?api_key=secret";
            service.complete(unit, task, new UnitResult("test", status, null, detail, null, false));
            String code = switch (status) {
                case "failed" -> "STREAM_RESULT_MISMATCH";
                case "interrupted" -> "ANALYSIS_INTERRUPTED";
                default -> "NOT_SAVED";
            };
            var message = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(tasks).updateStatus(eq(3L), eq("FAILED"), eq(code), message.capture(), any());
            assertFalse(message.getValue().contains("private"));
            assertFalse(message.getValue().contains("secret"));
            verify(references).updateAnalysisStatus(2, "FAILED");
        }
    }
}
