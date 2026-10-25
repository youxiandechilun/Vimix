package com.vimix.workbench.service;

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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 仅模拟适配器边界，实际经过 runner.start 和有界重试，不调用真实供应商。 */
class GenerationRetryTest {
    @TempDir Path dataDir;

    @Test void retryablePreAdmissionRejectionStopsAfterThreeSubmissions() {
        var f = fixture();
        when(f.adapter.submit(f.input)).thenThrow(new MediaAdapter.RejectedException("PROVIDER_UNAVAILABLE", "账号暂不可用", true));
        f.runner.start(2L);
        verify(f.adapter, times(3)).submit(f.input);
        verify(f.adapter, never()).poll(any(), any());
        verify(f.completion).finish(2L, 3L, "FAILED", null, "PROVIDER_UNAVAILABLE", "账号暂不可用");
        verify(f.completion).complete(2L);
        verify(f.completion, never()).interrupted(anyLong());
    }

    @Test void permanentPolicyRejectionHasNoAutomaticRetry() {
        var f = fixture();
        when(f.adapter.submit(f.input)).thenThrow(new MediaAdapter.RejectedException("MEDIA_POLICY_REJECTED", "供应商内容审核拒绝"));
        f.runner.start(2L);
        verify(f.adapter).submit(f.input);
        verify(f.adapter, never()).poll(any(), any());
        verify(f.completion).finish(2L, 3L, "FAILED", null, "MEDIA_POLICY_REJECTED", "供应商内容审核拒绝");
        verify(f.completion).complete(2L);
    }

    @Test void twoRejectedAdmissionsCanRecoverOnThirdAttemptAndOnlyPollAcceptedTask() {
        var f = fixture();
        var rejected = new MediaAdapter.RejectedException("PROVIDER_UNAVAILABLE", "暂时没有账号", true);
        when(f.adapter.submit(f.input)).thenThrow(rejected).thenThrow(rejected)
                .thenReturn(new MediaAdapter.Submission("accepted-original", null));
        when(f.adapter.poll(f.input, "accepted-original")).thenReturn(new MediaAdapter.Poll("FAILED", null, "供应商确认生成失败"));
        f.runner.start(2L);
        verify(f.adapter, times(3)).submit(f.input);
        verify(f.adapter).poll(f.input, "accepted-original");
        verify(f.completion).submitted(2L, 3L, "accepted-original");
        verify(f.completion).finish(2L, 3L, "FAILED", "accepted-original", "PROVIDER_FAILED", "供应商确认生成失败");
        verify(f.completion).complete(2L);
    }

    @Test void unknownAdmissionIsNeverRetriedEvenWhenUpstreamIsUnstable() {
        var f = fixture();
        when(f.adapter.submit(f.input)).thenThrow(new MediaAdapter.UnknownResultException("连接已中断，是否受理不确定", "original-unknown"));
        f.runner.start(2L);
        verify(f.adapter).submit(f.input);
        verify(f.adapter, never()).poll(any(), any());
        verify(f.completion).finish(2L, 3L, "UNKNOWN", "original-unknown", "RESULT_UNKNOWN", "连接已中断，是否受理不确定");
        verify(f.completion).complete(2L);
    }

    @Test void unexpectedExceptionAfterStartingRequestRemainsUnknownWithoutRetry() {
        var f = fixture();
        when(f.adapter.submit(f.input)).thenThrow(new IllegalStateException("响应解析出错"));
        f.runner.start(2L);
        verify(f.adapter).submit(f.input);
        verify(f.completion).finish(eq(2L), eq(3L), eq("UNKNOWN"), isNull(), eq("RESULT_UNKNOWN"), anyString());
        verify(f.completion).complete(2L);
    }

    private record Fixture(GenerationRunner runner, MediaAdapter adapter, MediaTaskCompletionService completion,
            MediaAdapter.Input input) { }

    private Fixture fixture() {
        var tasks = mock(TaskMapper.class); var mapper = mock(GenerationInputMapper.class);
        var catalog = mock(ModelCatalogService.class); var inputs = mock(GenerationInputService.class);
        var billing = mock(BillingService.class); var properties = mock(VimixProperties.class);
        var completion = mock(MediaTaskCompletionService.class); var adapter = mock(MediaAdapter.class);
        var task = mock(TaskRow.class); var authorization = mock(AuthorizationRow.class); var model = mock(ModelRow.class);
        var step = new StepRow(3, 2, 1, "VIDEO", 4L, "QUEUED", "model:99", null, null, null, null, null);
        var frozen = new InputRow(3, "VIDEOS", 99, "用户已确认的输入", 3000, 1,
                null, null, null, "[]", Instant.now());
        Path workDir = dataDir.resolve("temporary").resolve("generation").resolve("2");
        var input = new MediaAdapter.Input(model, MediaAdapter.Kind.VIDEO, frozen.prompt(), frozen.durationMs(),
                null, null, "9:16", workDir);
        when(tasks.find(2)).thenReturn(Optional.of(task));
        when(task.id()).thenReturn(2L); when(task.userId()).thenReturn(7L); when(task.status()).thenReturn("QUEUED");
        when(tasks.claimQueued(eq(2L), any())).thenReturn(1); when(tasks.steps(2)).thenReturn(List.of(step));
        when(tasks.taskAuthorization(2, "VIDEO")).thenReturn(Optional.of(9L));
        when(mapper.find(3)).thenReturn(Optional.of(frozen)); when(billing.authorization(9)).thenReturn(authorization);
        when(authorization.modelConfigId()).thenReturn(99L); when(catalog.model(99)).thenReturn(model);
        when(adapter.supports(model)).thenReturn(true); when(properties.dataPath()).thenReturn(dataDir);
        when(inputs.input(7, frozen, model, MediaAdapter.Kind.VIDEO, workDir)).thenReturn(input);
        when(completion.begin(2, 3)).thenReturn(true); when(completion.submitted(eq(2L), eq(3L), any())).thenReturn(true);
        var runner = new GenerationRunner(tasks, mock(ProjectMapper.class), mock(PlanService.class), mapper, catalog,
                List.of(adapter), inputs, mock(StorageService.class), billing, properties, Runnable::run, Clock.systemUTC(), completion);
        return new Fixture(runner, adapter, completion, input);
    }
}
