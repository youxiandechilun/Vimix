package com.vimix.workbench.service;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.mapper.GenerationInputMapper;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class GenerationRecoveryTest {
    @Test
    void settledOrWaivedMediaIsNotSentToProviderAgainAfterConfigurationDeletion() {
        var tasks = mock(TaskMapper.class); var billing = mock(BillingService.class);
        var catalog = mock(ModelCatalogService.class); var plans = mock(PlanService.class);
        var task = mock(TaskRow.class); var authorization = mock(AuthorizationRow.class);
        var step = new StepRow(3, 2, 1, "VIDEO", 4L, "UNKNOWN", "model:99", "provider-task", null, null, null, null);
        when(tasks.unknownMediaSteps(any(), anyInt())).thenReturn(List.of(step));
        when(tasks.find(2)).thenReturn(Optional.of(task));
        when(task.id()).thenReturn(2L);
        when(tasks.taskAuthorization(2, "VIDEO")).thenReturn(Optional.of(9L));
        when(billing.authorization(9)).thenReturn(authorization);
        var runner = new GenerationRunner(tasks, mock(ProjectMapper.class), plans, mock(GenerationInputMapper.class),
                catalog, List.of(), mock(GenerationInputService.class), mock(StorageService.class), billing,
                mock(VimixProperties.class), Runnable::run, Clock.systemUTC());
        for (String terminal : List.of("SETTLED", "RELEASED")) {
            when(authorization.status()).thenReturn(terminal);
            runner.recoverUnknown();
        }
        verifyNoInteractions(catalog, plans);
        verify(billing, never()).recordMediaUnit(anyLong(), anyString(), any(), anyString());
    }

    @Test
    void closedAuthorizationDoesNotFinalizeTaskWhileAnotherStepIsQueued() {
        var tasks = mock(TaskMapper.class); var billing = mock(BillingService.class);
        var mapper = mock(GenerationInputMapper.class); var inputs = mock(GenerationInputService.class);
        var task = mock(TaskRow.class); var authorization = mock(AuthorizationRow.class);
        var closed = new StepRow(3, 2, 1, "IMAGE", 4L, "UNKNOWN", "model:99", null, null, null, null, null);
        var cancelled = new StepRow(3, 2, 1, "IMAGE", 4L, "CANCELLED", "model:99", null,
                "RECONCILIATION_CLOSED", "管理员已结束结果核实", null, null);
        var queued = new StepRow(4, 2, 2, "VIDEO", 4L, "QUEUED", "model:100", null, null, null, null, null);
        when(mapper.closedUnknownSteps(50)).thenReturn(List.of(closed));
        when(mapper.closeUnknownStep(eq(3L), any())).thenReturn(1);
        when(tasks.find(2)).thenReturn(Optional.of(task)); when(task.id()).thenReturn(2L);
        when(tasks.taskAuthorization(2, "IMAGE")).thenReturn(Optional.of(9L));
        when(billing.authorization(9)).thenReturn(authorization); when(authorization.status()).thenReturn("RELEASED");
        when(tasks.steps(2)).thenReturn(List.of(cancelled, queued));
        var runner = new GenerationRunner(tasks, mock(ProjectMapper.class), mock(PlanService.class), mapper,
                mock(ModelCatalogService.class), List.of(), inputs, mock(StorageService.class), billing,
                mock(VimixProperties.class), Runnable::run, Clock.systemUTC());
        runner.recoverUnknown();
        verify(tasks, never()).updateStatus(anyLong(), anyString(), any(), any(), any());
        verify(inputs, never()).releaseCompletedInputs(any());
        verify(billing, never()).recordMediaUnit(anyLong(), anyString(), any(), anyString());
    }
}
