package com.vimix.workbench.service;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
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
        var runner = new GenerationRunner(tasks, mock(ProjectMapper.class), plans, mock(GenerationPlanner.class),
                catalog, List.of(), mock(AssetService.class), mock(StorageService.class), billing,
                mock(VimixProperties.class), Runnable::run, Clock.systemUTC());
        for (String terminal : List.of("SETTLED", "RELEASED")) {
            when(authorization.status()).thenReturn(terminal);
            runner.recoverUnknown();
        }
        verifyNoInteractions(catalog, plans);
        verify(billing, never()).recordMediaUnit(anyLong(), anyString(), any(), anyString());
    }
}
