package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.GenerationInputMapper;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.media.MediaAdapter;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** 真实单线程执行器验证取消行为；模型、存储和计费均为本机 mock。 */
class GenerationCancellationTest {
    @TempDir Path dataDir;

    @Test @Timeout(30)
    void cancellingCompletedStepCannotInterruptNextTaskOnTheSameWorker() throws Exception {
        var tasks = mock(TaskMapper.class); var snapshots = mock(GenerationInputMapper.class);
        var billing = mock(BillingService.class); var catalog = mock(ModelCatalogService.class);
        var inputs = mock(GenerationInputService.class); var properties = mock(VimixProperties.class);
        var completion = mock(MediaTaskCompletionService.class); var adapter = mock(MediaAdapter.class);
        var model = mock(ModelRow.class); var authorization = mock(AuthorizationRow.class);
        when(properties.dataPath()).thenReturn(dataDir); when(authorization.modelConfigId()).thenReturn(99L);
        when(billing.authorization(anyLong())).thenReturn(authorization); when(catalog.model(99)).thenReturn(model);
        when(adapter.supports(model)).thenReturn(true);
        when(completion.submitted(anyLong(), anyLong(), any())).thenReturn(true);
        for (long taskId : List.of(2L, 5L)) {
            long stepId = taskId + 1; String prompt = taskId == 2 ? "first" : "second";
            var task = mock(TaskRow.class); when(task.id()).thenReturn(taskId); when(task.userId()).thenReturn(7L);
            when(task.status()).thenReturn("QUEUED"); when(tasks.find(taskId)).thenReturn(Optional.of(task));
            when(tasks.claimQueued(eq(taskId), any())).thenReturn(1);
            when(tasks.taskAuthorization(taskId, "VIDEO")).thenReturn(Optional.of(9L));
            var queued = new StepRow(stepId, taskId, 1, "VIDEO", 4L, "QUEUED", "model:99", null, null, null, null, null);
            var running = new StepRow(stepId, taskId, 1, "VIDEO", 4L, "RUNNING", "model:99", null, null, null, Instant.now(), null);
            // The account-capacity gate reads the row again before claiming it.
            // Advance state on the committed begin, not on an incidental mapper read.
            var began = new AtomicBoolean();
            when(tasks.steps(taskId)).thenAnswer(call -> List.of(began.get() ? running : queued));
            when(completion.begin(taskId, stepId)).thenAnswer(call -> began.compareAndSet(false, true));
            when(snapshots.find(stepId)).thenReturn(Optional.of(new InputRow(stepId, "VIDEOS", 99, prompt, 3000, 1,
                    null, null, null, "[]", Instant.now())));
        }
        when(inputs.input(eq(7L), any(InputRow.class), same(model), eq(MediaAdapter.Kind.VIDEO), any(Path.class)))
                .thenAnswer(call -> new MediaAdapter.Input(model, MediaAdapter.Kind.VIDEO,
                        ((InputRow) call.getArgument(1)).prompt(), 3000, null, null, "9:16", call.getArgument(4)));
        var firstEntered = new CountDownLatch(1); var secondEntered = new CountDownLatch(1);
        var firstRelease = new CountDownLatch(1); var secondRelease = new CountDownLatch(1); var finished = new CountDownLatch(2);
        var firstInterrupted = new AtomicBoolean(); var secondInterrupted = new AtomicBoolean();
        var firstWorker = new AtomicReference<Thread>(); var secondWorker = new AtomicReference<Thread>();
        doAnswer(call -> { finished.countDown(); return null; }).when(completion).complete(anyLong());
        when(adapter.submit(any())).thenAnswer(call -> {
            MediaAdapter.Input input = call.getArgument(0);
            if ("first".equals(input.prompt())) {
                firstWorker.set(Thread.currentThread()); firstEntered.countDown();
                try { assertTrue(firstRelease.await(10, TimeUnit.SECONDS), "首任务没有收到取消"); }
                catch (InterruptedException ex) {
                    firstInterrupted.set(true); Thread.currentThread().interrupt();
                    throw new MediaAdapter.UnknownResultException("首任务已被中断", null);
                }
                throw new AssertionError("首任务应由取消操作结束");
            }
            secondWorker.set(Thread.currentThread()); secondInterrupted.set(Thread.currentThread().isInterrupted());
            secondEntered.countDown();
            try { assertTrue(secondRelease.await(10, TimeUnit.SECONDS), "第二任务未被释放"); }
            catch (InterruptedException ex) {
                secondInterrupted.set(true); Thread.currentThread().interrupt();
                throw new MediaAdapter.UnknownResultException("第二任务被旧取消误伤", null);
            }
            secondInterrupted.set(secondInterrupted.get() || Thread.currentThread().isInterrupted());
            return new MediaAdapter.Submission("second-original", null);
        });
        when(adapter.poll(any(), eq("second-original"))).thenReturn(new MediaAdapter.Poll("FAILED", null, "第二任务正常接收响应"));
        var pool = Executors.newSingleThreadExecutor();
        var runner = new GenerationRunner(tasks, mock(ProjectMapper.class), mock(PlanService.class), snapshots, catalog,
                List.of(adapter), inputs, mock(StorageService.class), billing, properties, pool, Clock.systemUTC(), completion);
        try {
            runner.start(2L); assertTrue(firstEntered.await(10, TimeUnit.SECONDS));
            runner.cancelExpiredStep(3L);
            runner.start(5L); assertTrue(secondEntered.await(10, TimeUnit.SECONDS));
            assertTrue(firstInterrupted.get(), "当前单位的取消必须中断正在等待的请求");
            assertSame(firstWorker.get(), secondWorker.get(), "验证必须复用同一池线程");
            runner.cancelExpiredStep(3L);
            secondRelease.countDown(); assertTrue(finished.await(10, TimeUnit.SECONDS));
            assertFalse(secondInterrupted.get(), "旧单位的取消不能影响后续任务");
            verify(adapter).poll(any(), eq("second-original"));
            verify(completion).finish(5L, 6L, "FAILED", "second-original", "PROVIDER_FAILED", "第二任务正常接收响应");
            verify(completion, never()).finish(eq(5L), eq(6L), eq("UNKNOWN"), any(), any(), any());
        } finally {
            firstRelease.countDown(); secondRelease.countDown(); pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "测试线程未退出");
        }
    }
}
