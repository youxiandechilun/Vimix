package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.vimix.asset.model.StorageRows.*;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.WorkbenchRows.*;
import com.vimix.workbench.service.media.MediaAdapter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 状态随 completion 更新；只测试执行/恢复边界，不调用真实供应商。 */
class GenerationDependencyRunnerTest {
    @TempDir Path dir;

    @Test void unknownImageWaitsThenOnlyPollsOriginalRequestAndResumesUnsubmittedVideo() throws Exception {
        var f=new Fixture(false);
        when(f.adapter.submit(any())).thenAnswer(call -> {
            MediaAdapter.Input input=call.getArgument(0);
            if (input.kind()==MediaAdapter.Kind.IMAGE) throw new MediaAdapter.UnknownResultException("待核","original-image");
            return new MediaAdapter.Submission("new-video",f.video);
        });
        when(f.adapter.poll(any(),eq("original-image"))).thenReturn(new MediaAdapter.Poll("SUCCEEDED",f.image,null));
        f.runner.start(2);
        assertEquals("UNKNOWN",f.steps.get(101L).status()); assertEquals("QUEUED",f.steps.get(102L).status());
        verify(f.completion,never()).begin(2,102);
        f.runner.resume(2);
        verify(f.adapter,times(1)).submit(any());
        f.runner.recoverUnknown();
        assertEquals("SUCCEEDED",f.steps.get(101L).status()); assertEquals("SUCCEEDED",f.steps.get(102L).status());
        verify(f.adapter,times(2)).submit(any()); // 原图只submit一次；恢复后只有视频是新请求。
        verify(f.adapter,times(1)).poll(any(),eq("original-image"));
        f.runner.resume(2); f.runner.recoverUnknown();
        verify(f.adapter,times(2)).submit(any());
    }

    @Test void provenUnsubmittedImageRetriesItsFrozenInputBeforeAdvancingDependentVideo() throws Exception {
        var f=new Fixture(false);
        when(f.completion.claimUnsubmittedRetry(2,101)).thenReturn(true);
        var firstInput=new AtomicReference<MediaAdapter.Input>();
        when(f.adapter.submit(any())).thenAnswer(call -> {
            MediaAdapter.Input input=call.getArgument(0);
            if (input.kind()==MediaAdapter.Kind.VIDEO) return new MediaAdapter.Submission("video",f.video);
            if (firstInput.compareAndSet(null,input)) throw new MediaAdapter.RejectedException("MEDIA_NOT_SUBMITTED","尚未提交",true);
            assertSame(firstInput.get(),input);
            return new MediaAdapter.Submission(null,f.image);
        });

        f.runner.start(2);

        assertEquals("SUCCEEDED",f.steps.get(101L).status());
        assertEquals("SUCCEEDED",f.steps.get(102L).status());
        verify(f.completion).begin(2,101);
        verify(f.completion).claimUnsubmittedRetry(2,101);
        verify(f.completion).submitted(2,101,null);
        verify(f.adapter,times(2)).submit(same(firstInput.get()));
        verify(f.completion,never()).finish(eq(2L),eq(101L),anyString(),any(),any(),any());
    }

    @Test void unknownAfterOneSafeRetryRemainsUnknownAndBlocksTheDependentVideo() throws Exception {
        var f=new Fixture(false);
        when(f.completion.claimUnsubmittedRetry(2,101)).thenReturn(true);
        when(f.adapter.submit(any()))
                .thenThrow(new MediaAdapter.RejectedException("MEDIA_NOT_SUBMITTED","尚未提交",true))
                .thenThrow(new MediaAdapter.UnknownResultException("完整请求已发送但响应未知",null));

        f.runner.start(2);
        f.runner.resume(2);
        f.runner.recoverUnknown();

        assertEquals("UNKNOWN",f.steps.get(101L).status());
        assertEquals("QUEUED",f.steps.get(102L).status());
        verify(f.adapter,times(2)).submit(any());
        verify(f.adapter,never()).poll(any(),any());
        verify(f.completion,never()).begin(2,102);
    }

    @Test void retryMarkerDeniedLeavesConfirmedFailureWithoutAnotherSubmission() throws Exception {
        var f=new Fixture(false);
        when(f.adapter.submit(any())).thenThrow(new MediaAdapter.RejectedException("MEDIA_NOT_SUBMITTED","尚未提交",true));

        f.runner.start(2);

        verify(f.completion).claimUnsubmittedRetry(2,101);
        verify(f.adapter).submit(any());
        verify(f.completion).finish(2,101,"FAILED",null,"MEDIA_NOT_SUBMITTED","尚未提交");
    }

    @Test void failedAutomaticSegmentStopsFutureDirectImagesAndVideosWithoutSubmittingThem() throws Exception {
        var f=new Fixture(true);
        when(f.adapter.submit(any())).thenAnswer(call -> {
            MediaAdapter.Input input=call.getArgument(0);
            if (input.kind()==MediaAdapter.Kind.VIDEO) throw new MediaAdapter.RejectedException("CONTENT_REJECTED","视频被拒绝");
            return new MediaAdapter.Submission("image-created",f.image);
        });
        f.runner.start(2);
        assertEquals("SUCCEEDED",f.steps.get(101L).status());
        for (long id:List.of(102L,103L,104L)) assertEquals("FAILED",f.steps.get(id).status());
        verify(f.adapter,times(2)).submit(any());
        verify(f.completion).finish(eq(2L),eq(103L),eq("FAILED"),isNull(),eq("DEPENDENCY_FAILED"),anyString());
        verify(f.completion).finish(eq(2L),eq(104L),eq("FAILED"),isNull(),eq("DEPENDENCY_FAILED"),anyString());
        verify(f.completion,never()).begin(2,103); verify(f.completion,never()).begin(2,104);
    }

    @Test void restartWithFailedSourceReleasesAllDownstreamUnitsWithoutCallingSupplier() throws Exception {
        var f=new Fixture(true); f.taskState.set("RUNNING"); f.status(101,"FAILED",null);
        f.runner.resume(2);
        assertTrue(f.steps.values().stream().allMatch(step -> "FAILED".equals(step.status())));
        verify(f.adapter,never()).submit(any());
        verify(f.completion).complete(2);
    }

    @Test void rejectedLateVideoDeliveryCannotAdvanceToNextDirectImage() throws Exception {
        var f=new Fixture(true);
        when(f.adapter.submit(any())).thenAnswer(call -> {
            MediaAdapter.Input input=call.getArgument(0);
            return new MediaAdapter.Submission("original",input.kind()==MediaAdapter.Kind.IMAGE ? f.image : f.video);
        });
        doAnswer(call -> {
            CandidateRow candidate=call.getArgument(0); boolean accepted=candidate.stepId()==101L;
            f.status(candidate.stepId(),accepted ? "SUCCEEDED" : "FAILED",null); return accepted;
        }).when(f.completion).deliver(any());
        f.runner.start(2);
        verify(f.adapter,times(2)).submit(any());
        assertEquals("QUEUED",f.steps.get(103L).status());
        f.runner.resume(2);
        assertEquals("FAILED",f.steps.get(103L).status()); assertEquals("FAILED",f.steps.get(104L).status());
        verify(f.adapter,times(2)).submit(any());
    }

    @Test void directVideoUnknownOnlyPollsOriginalRequestAndNeverResubmits() throws Exception {
        var f=new Fixture(false); f.directVideo();
        when(f.adapter.submit(any())).thenThrow(new MediaAdapter.UnknownResultException("待核","video-original"));
        when(f.adapter.poll(any(),eq("video-original"))).thenReturn(new MediaAdapter.Poll("SUCCEEDED",f.video,null));
        f.runner.start(2);
        assertEquals("UNKNOWN",f.steps.get(102L).status());
        f.runner.recoverUnknown();
        assertEquals("SUCCEEDED",f.steps.get(102L).status());
        verify(f.adapter,times(1)).submit(any()); verify(f.adapter,times(1)).poll(any(),eq("video-original"));
        verify(f.completion,atLeastOnce()).complete(2);
    }

    @Test void directVideoRestartsUnsubmittedOriginalStepOnlyOnce() throws Exception {
        var f=new Fixture(false); f.directVideo(); f.taskState.set("RUNNING");
        when(f.mapper.resumableDirectVideos(50)).thenReturn(List.of(2L));
        when(f.adapter.submit(any())).thenReturn(new MediaAdapter.Submission("original",f.video));
        f.runner.recoverUnknown();
        assertEquals("SUCCEEDED",f.steps.get(102L).status());
        f.runner.recoverUnknown();
        verify(f.adapter,times(1)).submit(any());
    }

    private final class Fixture {
        final Map<Long,StepRow> steps=new LinkedHashMap<>();
        final AtomicReference<String> taskState=new AtomicReference<>("QUEUED");
        final MediaAdapter adapter=mock(MediaAdapter.class);
        final MediaTaskCompletionService completion=mock(MediaTaskCompletionService.class);
        final GenerationRunner runner;
        final TaskMapper tasks;
        final GenerationInputMapper mapper;
        final TaskRow task;
        final Path image,video;

        Fixture(boolean twoShots) throws Exception {
            image=Files.write(dir.resolve("image.png"),new byte[]{'i'});
            video=Files.write(dir.resolve("video.mp4"),new byte[]{'v'});
            tasks=mock(TaskMapper.class); mapper=mock(GenerationInputMapper.class);
            var inputs=mock(GenerationInputService.class); var billing=mock(BillingService.class);
            var catalog=mock(ModelCatalogService.class); var storage=mock(StorageService.class);
            var properties=mock(VimixProperties.class); var model=mock(ModelRow.class); var auth=mock(AuthorizationRow.class);
            task=mock(TaskRow.class);
            when(task.id()).thenReturn(2L); when(task.userId()).thenReturn(7L); when(task.projectId()).thenReturn(9L);
            when(task.status()).thenAnswer(call -> taskState.get()); when(tasks.find(2)).thenReturn(Optional.of(task));
            when(tasks.claimQueued(eq(2L),any())).thenAnswer(call -> taskState.compareAndSet("QUEUED","RUNNING") ? 1 : 0);
            when(tasks.steps(2)).thenAnswer(call -> List.copyOf(steps.values()));
            when(tasks.unknownMediaSteps(any(),anyInt())).thenAnswer(call -> steps.values().stream()
                    .filter(step -> "UNKNOWN".equals(step.status()) && step.providerTaskId()!=null).toList());
            when(tasks.taskAuthorization(eq(2L),anyString())).thenReturn(Optional.of(11L));
            when(billing.authorization(11)).thenReturn(auth); when(auth.modelConfigId()).thenReturn(99L);
            when(auth.status()).thenReturn("RESERVED"); when(catalog.model(99)).thenReturn(model);
            when(adapter.supports(model)).thenReturn(true); when(properties.dataPath()).thenReturn(dir);
            when(properties.candidateTtlHours()).thenReturn(24); when(mapper.hasDependencies(2)).thenReturn(true);
            for (int index=1;index<=(twoShots ? 4 : 2);index++) {
                long id=100+index; String kind=index%2==1 ? "IMAGE" : "VIDEO";
                steps.put(id,new StepRow(id,2,index,kind,20L+index,"QUEUED","model:99",null,null,null,null,null));
                var row=new InputRow(id,kind.equals("IMAGE") ? "IMAGES" : "VIDEOS",99,"shot-"+index,3000,(index+1)/2,
                        null,null,null,"[]",Instant.now(),kind.equals("VIDEO") ? id-1 : null,
                        kind.equals("VIDEO") ? "GENERATED_IMAGE" : "DIRECT");
                when(mapper.find(id)).thenReturn(Optional.of(row));
            }
            when(inputs.dependencyState(eq(7L),any())).thenAnswer(call -> {
                InputRow row=call.getArgument(1); String state=steps.get(row.sourceStepId()).status();
                return "SUCCEEDED".equals(state) ? GenerationInputService.DependencyState.READY
                        : Set.of("FAILED","CANCELLED").contains(state) ? GenerationInputService.DependencyState.FAILED
                        : GenerationInputService.DependencyState.WAITING;
            });
            when(inputs.input(eq(7L),any(),eq(model),any(),any())).thenAnswer(call -> {
                InputRow row=call.getArgument(1);
                return new MediaAdapter.Input(model,call.getArgument(3),row.prompt(),3000,null,null,"9:16",call.getArgument(4));
            });
            when(completion.begin(eq(2L),anyLong())).thenAnswer(call -> {
                long id=call.getArgument(1); if (!"QUEUED".equals(steps.get(id).status())) return false;
                status(id,"RUNNING",null); return true;
            });
            when(completion.submitted(eq(2L),anyLong(),any())).thenAnswer(call -> {
                status(call.getArgument(1),"RUNNING",call.getArgument(2)); return true;
            });
            doAnswer(call -> { status(call.getArgument(1),call.getArgument(2),call.getArgument(3)); return null; })
                    .when(completion).finish(eq(2L),anyLong(),anyString(),any(),any(),any());
            when(completion.deliver(any())).thenAnswer(call -> {
                CandidateRow candidate=call.getArgument(0); status(candidate.stepId(),"SUCCEEDED",null); return true;
            });
            when(storage.stage(any(),anyLong())).thenAnswer(call -> {
                java.io.InputStream stream=call.getArgument(0); boolean isImage=stream.read()=='i';
                return new StorageService.Staged(isImage ? image : video,"hash",1,
                        new ProbeResult(isImage ? "image/png" : "video/mp4",isImage ? "png" : "mp4",
                                isImage ? MediaKind.IMAGE : MediaKind.VIDEO,720,1280,3000L));
            });
            when(storage.commit(eq(7L),eq(Scope.TEMPORARY),any())).thenAnswer(call -> {
                StorageService.Staged staged=call.getArgument(2);
                return new ObjectRow(55,7,"TEMPORARY","hash",1,staged.probe().mimeType(),"temp/file",720,1280,3000L,Instant.now());
            });
            runner=new GenerationRunner(tasks,mock(ProjectMapper.class),mock(PlanService.class),mapper,catalog,List.of(adapter),
                    inputs,storage,billing,properties,Runnable::run,Clock.systemUTC(),completion);
        }

        void directVideo() {
            steps.remove(101L);
            when(mapper.hasDependencies(2)).thenReturn(false);
            when(task.planVersionId()).thenReturn(100L);
            when(task.idempotencyKey()).thenReturn("generate:100:direct-video:original");
            var row=new InputRow(102,"VIDEOS",99,"shot-1",3000,1,55L,"IMAGE",null,"[]",Instant.now(),null,"DIRECT");
            when(mapper.find(102)).thenReturn(Optional.of(row));
        }

        void status(long id,String state,String providerId) {
            StepRow old=steps.get(id);
            steps.put(id,new StepRow(id,2,old.stepNo(),old.stepType(),old.shotId(),state,"model:99",
                    providerId==null ? old.providerTaskId() : providerId,null,null,Instant.now(),null));
        }
    }
}
