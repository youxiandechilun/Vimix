package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
import com.vimix.workbench.service.media.VideoFramePreparation;
import com.vimix.asset.model.StorageRows.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GenerationRecoveryTest {
    @Test
    void deletedSquareDesignStillDeliversOriginalRequestUsingFrozenAspectRatio(@TempDir Path dataDir) throws Exception {
        var tasks=mock(TaskMapper.class); var mapper=mock(GenerationInputMapper.class);
        var inputs=mock(GenerationInputService.class); var billing=mock(BillingService.class);
        var plans=mock(PlanService.class); var catalog=mock(ModelCatalogService.class);
        var adapter=mock(MediaAdapter.class); var frames=mock(VideoFramePreparation.class);
        var storage=mock(StorageService.class); var completion=mock(MediaTaskCompletionService.class);
        var properties=mock(VimixProperties.class); var task=mock(TaskRow.class);
        var authorization=mock(AuthorizationRow.class); var model=mock(ModelRow.class);
        var step=new StepRow(3,2,1,"IMAGE",4L,"UNKNOWN","model:99","original-square",null,null,null,null);
        var frozen=new InputRow(3,"IMAGES",99,"方形设计",3000,1,null,null,null,"[]",Instant.now(),null,"DIRECT","1:1");
        Path file=Files.write(dataDir.resolve("square.png"),new byte[]{1});
        when(tasks.find(2)).thenReturn(Optional.of(task)); when(tasks.steps(2)).thenReturn(List.of(step));
        when(tasks.unknownMediaSteps(any(),anyInt())).thenReturn(List.of(step));
        when(task.id()).thenReturn(2L); when(task.userId()).thenReturn(7L); when(task.projectId()).thenReturn(11L);
        when(tasks.taskAuthorization(2,"IMAGE")).thenReturn(Optional.of(9L));
        when(billing.authorization(9)).thenReturn(authorization); when(authorization.status()).thenReturn("RECONCILING");
        when(authorization.modelConfigId()).thenReturn(99L); when(catalog.model(99)).thenReturn(model);
        when(adapter.supports(model)).thenReturn(true); when(mapper.find(3)).thenReturn(Optional.of(frozen));
        // 原方案和image_design已删除，只有任务中的冻结快照仍存在。
        when(mapper.designAspectRatio(3)).thenReturn(Optional.empty());
        when(properties.dataPath()).thenReturn(dataDir); when(properties.candidateTtlHours()).thenReturn(24);
        when(inputs.input(eq(7L),same(frozen),same(model),eq(Kind.IMAGE),any())).thenAnswer(call ->
                new Input(model,Kind.IMAGE,frozen.prompt(),3000,null,null,frozen.aspectRatio(),call.getArgument(4)));
        when(adapter.poll(any(),eq("original-square"))).thenReturn(new MediaAdapter.Poll("SUCCEEDED",file,null));
        when(frames.image(file,dataDir,"delivery-3",false,"1:1")).thenReturn(file);
        var staged=new StorageService.Staged(file,"square",1,new ProbeResult("image/png","png",MediaKind.IMAGE,1024,1024,null));
        when(storage.stage(any(),anyLong())).thenReturn(staged);
        when(storage.commit(7,Scope.TEMPORARY,staged)).thenReturn(new ObjectRow(901,7,"TEMPORARY","square",1,
                "image/png","temp/square.png",1024,1024,null,Instant.now()));
        when(completion.deliver(any())).thenReturn(true);
        var runner=new GenerationRunner(tasks,mock(ProjectMapper.class),plans,mapper,catalog,List.of(adapter),inputs,
                storage,billing,properties,Runnable::run,Clock.systemUTC(),completion,frames);

        runner.recoverUnknown();

        verify(adapter).poll(argThat(input -> "1:1".equals(input.aspectRatio())),eq("original-square"));
        verify(adapter,never()).submit(any());
        verify(frames).image(file,dataDir,"delivery-3",false,"1:1");
        verify(completion).deliver(argThat(candidate -> candidate.objectId()==901L && candidate.stepId()==3L));
        verify(completion).complete(2L); verifyNoInteractions(plans);
    }

    @Test
    void rejectedExecutorImmediatelyCompletesInterruptionWithoutRunningProviderWork() {
        var tasks = mock(TaskMapper.class); var completion = mock(MediaTaskCompletionService.class);
        var runner = rejectingRunner(tasks, completion);
        assertDoesNotThrow(() -> runner.start(74L));
        verify(completion).interrupted(74L);
        verifyNoInteractions(tasks);
    }

    @Test
    void failedInterruptionIsRetriedAndSuccessfulRetryIsRemovedFromPendingSet() {
        var tasks = mock(TaskMapper.class); var completion = mock(MediaTaskCompletionService.class);
        doThrow(new IllegalStateException("数据库暂不可写")).doNothing().when(completion).interrupted(74L);
        var runner = rejectingRunner(tasks, completion);
        assertDoesNotThrow(() -> runner.start(74L));
        verify(completion).interrupted(74L);
        assertDoesNotThrow(runner::retryInterrupted);
        verify(completion, times(2)).interrupted(74L);
        runner.retryInterrupted();
        verify(completion, times(2)).interrupted(74L);
        verifyNoInteractions(tasks);
    }

    @Test
    void frozenUnknownMediaStillPollsOriginalProviderAndSettlesAfterChatAndPlanDeletion(@TempDir Path dataDir) {
        var tasks = mock(TaskMapper.class); var projects = mock(ProjectMapper.class);
        var billing = mock(BillingService.class); var plans = mock(PlanService.class);
        var mapper = mock(GenerationInputMapper.class); var inputs = mock(GenerationInputService.class);
        var catalog = mock(ModelCatalogService.class); var adapter = mock(MediaAdapter.class);
        var storage = mock(StorageService.class); var properties = mock(VimixProperties.class);
        var task = mock(TaskRow.class); var authorization = mock(AuthorizationRow.class); var model = mock(ModelRow.class);
        var step = new StepRow(3, 2, 1, "VIDEO", 4L, "UNKNOWN", "model:99", "provider-task", null, null, null, null);
        var completion = mock(MediaTaskCompletionService.class);
        var frozen = new InputRow(3, "VIDEOS", 99, "用户确认时冻结的提示词", 6000, 8,
                null, null, null, "[]", Instant.parse("2026-10-25T00:00:00Z"));
        Path workDir = dataDir.resolve("temporary").resolve("recovery").resolve("3");
        var input = new Input(model, Kind.VIDEO, frozen.prompt(), frozen.durationMs(), null, null, "9:16", workDir);
        when(tasks.unknownMediaSteps(any(), anyInt())).thenReturn(List.of(step));
        when(tasks.steps(2)).thenReturn(List.of(step));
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
        var runner = new GenerationRunner(tasks, projects, plans, mapper, catalog, List.of(adapter), inputs,
                storage, billing, properties, Runnable::run, Clock.systemUTC(), completion);

        runner.recoverUnknown();

        verify(inputs).input(eq(7L), same(frozen), same(model), eq(Kind.VIDEO), eq(workDir));
        verify(adapter).poll(same(input), eq("provider-task"));
        verify(adapter, never()).submit(any());
        var order = inOrder(completion);
        order.verify(completion).finish(2L, 3L, "FAILED", "provider-task", "PROVIDER_FAILED", "供应商确认生成失败");
        order.verify(completion).complete(2L);
        verify(tasks, never()).updateStep(anyLong(), anyString(), any(), any(), any(), any());
        verify(billing, never()).recordMediaUnit(anyLong(), anyString(), any(), anyString());
        verifyNoInteractions(plans, storage);
    }

    @Test
    void settledOrWaivedMediaIsNotSentToProviderAgainAfterConfigurationDeletion() {
        var tasks = mock(TaskMapper.class); var billing = mock(BillingService.class);
        var catalog = mock(ModelCatalogService.class); var plans = mock(PlanService.class);
        var completion = mock(MediaTaskCompletionService.class);
        var task = mock(TaskRow.class); var authorization = mock(AuthorizationRow.class);
        var step = new StepRow(3, 2, 1, "VIDEO", 4L, "UNKNOWN", "model:99", "provider-task", null, null, null, null);
        when(tasks.unknownMediaSteps(any(), anyInt())).thenReturn(List.of(step));
        when(tasks.steps(2)).thenReturn(List.of(step));
        when(tasks.find(2)).thenReturn(Optional.of(task));
        when(task.id()).thenReturn(2L);
        when(tasks.taskAuthorization(2, "VIDEO")).thenReturn(Optional.of(9L));
        when(billing.authorization(9)).thenReturn(authorization);
        var runner = new GenerationRunner(tasks, mock(ProjectMapper.class), plans, mock(GenerationInputMapper.class),
                catalog, List.of(), mock(GenerationInputService.class), mock(StorageService.class), billing,
                mock(VimixProperties.class), Runnable::run, Clock.systemUTC(), completion);
        for (String terminal : List.of("SETTLED", "RELEASED")) {
            when(authorization.status()).thenReturn(terminal);
            runner.recoverUnknown();
        }
        verifyNoInteractions(catalog, plans);
        verify(completion, times(2)).closeReconciled(2L, 3L);
        verify(billing, never()).recordMediaUnit(anyLong(), anyString(), any(), anyString());
    }

    @Test
    void closedUnknownStepsAreForwardedToTransactionalCompletionWithoutProviderCalls() {
        var tasks = mock(TaskMapper.class); var billing = mock(BillingService.class);
        var mapper = mock(GenerationInputMapper.class); var inputs = mock(GenerationInputService.class);
        var completion = mock(MediaTaskCompletionService.class);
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
                mock(VimixProperties.class), Runnable::run, Clock.systemUTC(), completion);
        runner.recoverUnknown();
        verify(completion).closeReconciled(2L, 3L);
        verify(tasks, never()).updateStatus(anyLong(), anyString(), any(), any(), any());
        verify(inputs, never()).releaseCompletedInputs(any());
        verify(billing, never()).recordMediaUnit(anyLong(), anyString(), any(), anyString());
    }

    @Test
    void queuedRecoveryRechecksExpiryAndCurrentStepBeforeAnyProviderWork() {
        for (String state : List.of("EXPIRED", "FAILED", "CANCELLED")) {
            var tasks = mock(TaskMapper.class); var completion = mock(MediaTaskCompletionService.class);
            var billing = mock(BillingService.class); var catalog = mock(ModelCatalogService.class);
            var adapter = mock(MediaAdapter.class); var pending = new ArrayList<Runnable>();
            var original = new StepRow(3, 2, 1, "VIDEO", 4L, "UNKNOWN", "model:99", "provider-original", null, null, null, null);
            when(tasks.unknownMediaSteps(any(), anyInt())).thenReturn(List.of(original));
            var runner = new GenerationRunner(tasks, mock(ProjectMapper.class), mock(PlanService.class),
                    mock(GenerationInputMapper.class), catalog, List.of(adapter), mock(GenerationInputService.class),
                    mock(StorageService.class), billing, mock(VimixProperties.class), pending::add, Clock.systemUTC(), completion);
            runner.recoverUnknown();
            assertEquals(1, pending.size());
            verify(completion, never()).expire(anyLong(), anyLong());
            if ("EXPIRED".equals(state)) when(completion.expire(2L, 3L)).thenReturn(true);
            else when(tasks.steps(2L)).thenReturn(List.of(new StepRow(3, 2, 1, "VIDEO", 4L, state,
                    "model:99", "provider-original", "MEDIA_RECONCILIATION_EXPIRED", "排队期间已结束", null, null)));

            pending.getFirst().run();

            verify(completion).expire(2L, 3L);
            verify(tasks, never()).find(anyLong());
            verifyNoInteractions(adapter, catalog, billing);
            if ("EXPIRED".equals(state)) verify(tasks, never()).steps(anyLong());
            else verify(tasks).steps(2L);
        }
    }

    private GenerationRunner rejectingRunner(TaskMapper tasks, MediaTaskCompletionService completion) {
        Executor rejected = command -> { throw new RejectedExecutionException("测试队列已满"); };
        return new GenerationRunner(tasks, mock(ProjectMapper.class), mock(PlanService.class), mock(GenerationInputMapper.class),
                mock(ModelCatalogService.class), List.of(), mock(GenerationInputService.class), mock(StorageService.class),
                mock(BillingService.class), mock(VimixProperties.class), rejected, Clock.systemUTC(), completion);
    }
}
