package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.MessageRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.model.WorkbenchRows.RepeatConfigRow;
import com.vimix.workbench.service.GenerationService.ConfirmRequest;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CompletionRetryTest {
    @Test
    void successfulAutoGenerationRetryReturnsExistingTaskBeforeConfirmedPlanValidation() {
        var tasks = mock(TaskMapper.class); var plans = mock(PlanService.class); var task = mock(TaskRow.class);
        when(tasks.findByKey(1, "generate:2:auto-2")).thenReturn(Optional.of(task));
        var generation = new GenerationService(plans, null, null, tasks, null, null, null, null, Clock.systemUTC(), null,
                null, null, null, null);
        assertSame(task, generation.confirm(1, 2, new ConfirmRequest("auto-2", null, null, 1L, null, null)));
        verifyNoInteractions(plans);
        verify(tasks).findByKey(1, "generate:2:auto-2");
    }

    @Test
    void successfulAfterCompleteRetryDoesNotCreatePauseNotice() {
        var mapper = mock(ProjectMapper.class); var generation = mock(GenerationService.class);
        when(generation.submission(1, 2, "auto-2")).thenReturn(mock(TaskRow.class));
        repeat(mapper, generation).maybeAutoGenerate(1, 3, 2);
        verifyNoInteractions(mapper);
        verify(generation, never()).quote(anyLong(), anyLong(), any(), any());
    }

    @Test
    void alreadyPublishedPauseNoticeCompletesRetryWithoutNewSideEffects() {
        var mapper = mock(ProjectMapper.class); var generation = mock(GenerationService.class);
        when(mapper.messageByClientId(3, "auto-plan-paused:2")).thenReturn(Optional.of(mock(MessageRow.class)));
        repeat(mapper, generation).maybeAutoGenerate(1, 3, 2);
        verify(mapper, never()).repeatConfig(anyLong());
        verify(generation, never()).quote(anyLong(), anyLong(), any(), any());
    }

    @Test
    void historicalEnabledRepeatConfigurationOnlyPublishesReviewNotice() {
        var mapper = mock(ProjectMapper.class); var generation = mock(GenerationService.class);
        when(mapper.repeatConfig(3)).thenReturn(Optional.of(new RepeatConfigRow(3, true, 2L, null, null,
                1_000_000, true, true, null)));
        repeat(mapper, generation).maybeAutoGenerate(1, 3, 2);
        verify(mapper).insertNoticeOnce(eq(3L), eq("auto-plan-paused:2"), contains("确认模型和完整费用"), any());
        verify(generation, never()).confirm(anyLong(), anyLong(), any());
        verify(generation, never()).quote(anyLong(), anyLong(), any(), any());
    }

    private RepeatConfigService repeat(ProjectMapper mapper, GenerationService generation) {
        return new RepeatConfigService(mapper, mock(ProjectService.class), mock(PlanService.class), generation,
                Clock.systemUTC(), mock(ModelCatalogService.class));
    }
}
