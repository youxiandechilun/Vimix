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
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.media.MediaAdapter;
import com.vimix.workbench.service.media.MediaAdapter.Input;
import com.vimix.workbench.service.media.MediaAdapter.Kind;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GenerationRecoveryTest {
    @Test
    void frozenUnknownMediaStillPollsOriginalProviderAndSettlesAfterChatAndPlanDeletion(@TempDir Path dataDir) {
        var tasks = mock(TaskMapper.class); var projects = mock(ProjectMapper.class);
        var billing = mock(BillingService.class); var plans = mock(PlanService.class);
        var mapper = mock(GenerationInputMapper.class); var inputs = mock(GenerationInputService.class);
        var catalog = mock(ModelCatalogService.class); var adapter = mock(MediaAdapter.class);
        var storage = mock(StorageService.class); var properties = mock(VimixProperties.class);
        var task = mock(TaskRow.class); var authorization = mock(AuthorizationRow.class); var model = mock(ModelRow.class);
        var step = new StepRow(3, 2, 1, "VIDEO", 4L, "UNKNOWN", "model:99", "provider-task", null, null, null, null);
        var failed = new StepRow(3, 2, 1, "VIDEO", 4L, "FAILED", "model:99", "provider-task",
                "PROVIDER_FAILED", "供应商确认生成失败", null, null);
        var frozen = new InputRow(3, "VIDEOS", 99, "用户确认时冻结的提示词", 6000, 8,
                null, null, null, "[]", Instant.parse("2026-10-25T00:00:00Z"));
        Path workDir = dataDir.resolve("temporary").resolve("recovery").resolve("3");
        var input = new Input(model, Kind.VIDEO, frozen.prompt(), frozen.durationMs(), null, null, "9:16", workDir);
        when(tasks.unknownMediaSteps(any(), anyInt())).thenReturn(List.of(step));
        when(tasks.find(2)).thenReturn(Optional.of(task));
        when(task.id()).thenReturn(2L); when(task.userId()).thenReturn(7L);
        // 删除聊天保留任务中的原始关联编号；项目和方案本身已经不存在。
        when(task.projectId()).thenReturn(11L); when(task.planVersionId()).thenReturn(22L);
        when(projects.updateStatus(eq(11L), eq("PLAN_READY"), any())).thenReturn(0);
        when(tasks.taskAuthorization(2, "VIDEO")).thenReturn(Optional.of(9L));
        when(billing.authorization(9)).thenReturn(authorization);
        when(authorization.status()).thenReturn("UNKNOWN"); when(authorization.modelConfigId()).thenReturn(99L);
        when(catalog.model(99)).thenReturn(model); when(adapter.supports(model)).thenReturn(true);
        when(mapper.find(3)).thenReturn(Optional.of(frozen));
        when(properties.dataPath()).thenReturn(dataDir);
        when(inputs.input(7, frozen, model, Kind.VIDEO, workDir)).thenReturn(input);
        when(adapter.poll(input, "provider-task")).thenReturn(new MediaAdapter.Poll("FAILED", null, "供应商确认生成失败"));
        when(tasks.steps(2)).thenReturn(List.of(failed));
        var runner = new GenerationRunner(tasks, projects, plans, mapper, catalog, List.of(adapter), inputs,
                storage, billing, properties, Runnable::run, Clock.systemUTC());

        runner.recoverUnknown();

        verify(inputs).input(eq(7L), same(frozen), same(model), eq(Kind.VIDEO), eq(workDir));
        verify(adapter).poll(same(input), eq("provider-task"));
        verify(adapter, never()).submit(any());
        verify(tasks).updateStep(eq(3L), eq("FAILED"), isNull(), eq("PROVIDER_FAILED"), eq("供应商确认生成失败"), any());
        var completion = inOrder(billing, tasks, projects, inputs);
        completion.verify(billing).recordMediaUnit(9L, "task:2:step:1", 3L, "FAILED");
        completion.verify(billing).finalizeAuthorization(9L);
        completion.verify(tasks).updateStatus(eq(2L), eq("FAILED"), eq("GENERATION_FAILED"), anyString(), any());
        completion.verify(projects).updateStatus(eq(11L), eq("PLAN_READY"), any());
        completion.verify(inputs).releaseCompletedInputs(List.of(failed));
        verifyNoInteractions(plans, storage);
    }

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
