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
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.WorkbenchRows.*;
import com.vimix.workbench.service.media.MediaAdapter;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** 验证 execute 的真实受理回调，而不是只测50常量；供应商仅mock。 */
class StudioVideoSubmissionRunnerTest {
    @TempDir Path dir;

    @Test @Timeout(15) void acceptedSubmissionReleasesWorkerButFiftyActiveVideosStillBlockTheFiftyFirst() throws Exception {
        var f=new Fixture(51);var submitted=new CountDownLatch(51);var firstFifty=new CountDownLatch(50);
        var releaseOne=new CountDownLatch(1);var releasePoll=new CountDownLatch(1);
        var firstProvider=new AtomicReference<String>();
        Set<Path> directories=ConcurrentHashMap.newKeySet();
        when(f.adapter.submit(any())).thenAnswer(call->{MediaAdapter.Input input=call.getArgument(0);assertTrue(directories.add(input.workDir()));
            firstProvider.compareAndSet(null,input.prompt());
            submitted.countDown();firstFifty.countDown();return new MediaAdapter.Submission("provider-"+input.prompt(),null);});
        when(f.adapter.poll(any(),anyString())).thenAnswer(call->{MediaAdapter.Input input=call.getArgument(0);
            assertTrue((Objects.equals(firstProvider.get(),input.prompt())?releaseOne:releasePoll).await(10,TimeUnit.SECONDS));
            return new MediaAdapter.Poll("FAILED",null,"accepted result failed");});
        var failure=new AtomicReference<Throwable>();var queue=Thread.startVirtualThread(()->{try{f.runner.start(2);}catch(Throwable error){failure.set(error);}});
        try {
            assertTrue(firstFifty.await(5,TimeUnit.SECONDS));assertEquals(1,submitted.getCount());assertEquals(50,directories.size());
            releaseOne.countDown();assertTrue(submitted.await(5,TimeUnit.SECONDS));assertEquals(51,directories.size());
            verify(f.completion,never()).complete(2);
        } finally {releaseOne.countDown();releasePoll.countDown();}
        queue.join(5000);assertFalse(queue.isAlive());assertNull(failure.get());verify(f.adapter,times(51)).submit(any());verify(f.completion).complete(2);
        assertTrue(f.steps.values().stream().allMatch(step->"FAILED".equals(step.status())));
        assertTrue(f.steps.values().stream().allMatch(step->step.providerTaskId()!=null));
    }

    @Test void providerRejectionWhilePollingRetainsKnownTaskIdAndStillSubmitsOtherIndependentVideos() {
        var f=new Fixture(6);
        when(f.adapter.submit(any())).thenAnswer(call->{MediaAdapter.Input input=call.getArgument(0);return new MediaAdapter.Submission("accepted-"+input.prompt(),null);});
        when(f.adapter.poll(any(),anyString())).thenThrow(new MediaAdapter.RejectedException("PROVIDER_FAILED","later poll failed"));
        f.runner.start(2);verify(f.adapter,times(6)).submit(any());
        verify(f.completion,never()).finish(eq(2L),anyLong(),eq("FAILED"),isNull(),eq("PROVIDER_FAILED"),anyString());
        assertTrue(f.steps.values().stream().allMatch(step->step.providerTaskId()!=null));
    }

    @Test void preexistingUnknownTaskDoesNotCreateNewProviderRequestsOnResume() {
        var f=new Fixture(3);f.status(101,"UNKNOWN","original-id");f.taskState.set("UNKNOWN");f.runner.resume(2);
        verify(f.adapter,never()).submit(any());assertEquals("QUEUED",f.steps.get(102L).status());
    }

    @Test void stopSubmissionsMustMatchActualTaskOwnerAndProjectBeforeDispatchingCancellation() {
        var f=new Fixture(2);when(f.task.projectId()).thenReturn(8L);
        assertThrows(com.vimix.common.web.BusinessException.class,()->f.runner.stopStudioVideoSubmissions(8,8,2));
        assertThrows(com.vimix.common.web.BusinessException.class,()->f.runner.stopStudioVideoSubmissions(7,9,2));
        verify(f.completion,never()).stopStudioVideoSubmissions(anyLong());
        f.runner.stopStudioVideoSubmissions(7,8,2);verify(f.completion).stopStudioVideoSubmissions(2);
    }

    @Test void stopSubmissionsRejectsOtherGenerationStagesAndMixedMediaSteps() {
        var f=new Fixture(2);when(f.task.projectId()).thenReturn(8L);when(f.task.idempotencyKey()).thenReturn("generate:20:video:other-stage");
        assertThrows(com.vimix.common.web.BusinessException.class,()->f.runner.stopStudioVideoSubmissions(7,8,2));
        when(f.task.idempotencyKey()).thenReturn("generate:20:direct-video:original-key");
        f.steps.put(101L,new StepRow(101,2,1,"IMAGE",21L,"QUEUED","model:66",null,null,null,null,null));
        assertThrows(com.vimix.common.web.BusinessException.class,()->f.runner.stopStudioVideoSubmissions(7,8,2));
        verify(f.completion,never()).stopStudioVideoSubmissions(anyLong());
    }

    private final class Fixture {
        final TaskMapper tasks=mock(TaskMapper.class);final TaskRow task=mock(TaskRow.class);
        final MediaTaskCompletionService completion=mock(MediaTaskCompletionService.class);final MediaAdapter adapter=mock(MediaAdapter.class);
        final ConcurrentHashMap<Long,StepRow> steps=new ConcurrentHashMap<>();final AtomicReference<String> taskState=new AtomicReference<>("QUEUED");final GenerationRunner runner;
        Fixture(int count) {
            var mapper=mock(GenerationInputMapper.class);var inputs=mock(GenerationInputService.class);var plans=mock(PlanService.class);
            var billing=mock(BillingService.class);var catalog=mock(ModelCatalogService.class);var properties=mock(VimixProperties.class);
            var model=mock(ModelRow.class);var auth=mock(AuthorizationRow.class);
            when(task.id()).thenReturn(2L);when(task.userId()).thenReturn(7L);when(task.planVersionId()).thenReturn(20L);
            when(task.idempotencyKey()).thenReturn("generate:20:direct-video:original-key");when(task.status()).thenAnswer(call->taskState.get());
            when(tasks.find(2)).thenReturn(Optional.of(task));when(tasks.claimQueued(eq(2L),any())).thenAnswer(call->taskState.compareAndSet("QUEUED","RUNNING")?1:0);
            when(tasks.steps(2)).thenAnswer(call->steps.values().stream().sorted(Comparator.comparingInt(StepRow::stepNo)).toList());
            when(tasks.countOwnedActiveVideoSteps(7)).thenAnswer(call->steps.values().stream()
                    .filter(step->Set.of("RUNNING","UNKNOWN").contains(step.status())).count());
            when(plans.isStudio(20)).thenReturn(true);when(properties.dataPath()).thenReturn(dir);when(tasks.taskAuthorization(2,"VIDEO")).thenReturn(Optional.of(99L));
            when(billing.authorization(99)).thenReturn(auth);when(auth.modelConfigId()).thenReturn(66L);when(catalog.model(66)).thenReturn(model);when(adapter.supports(model)).thenReturn(true);
            for(int index=1;index<=count;index++){
                long id=100+index;steps.put(id,new StepRow(id,2,index,"VIDEO",20L+index,"QUEUED","model:66",null,null,null,null,null));
                when(mapper.find(id)).thenReturn(Optional.of(new InputRow(id,"VIDEOS",66,String.valueOf(id),6000,index,null,null,null,"[]",Instant.now())));
            }
            when(inputs.input(eq(7L),any(),same(model),eq(MediaAdapter.Kind.VIDEO),any())).thenAnswer(call->{InputRow row=call.getArgument(1);return new MediaAdapter.Input(model,MediaAdapter.Kind.VIDEO,row.prompt(),6000,null,null,"9:16",call.getArgument(4));});
            when(completion.begin(eq(2L),anyLong())).thenAnswer(call->{long id=call.getArgument(1);if(!"QUEUED".equals(steps.get(id).status()))return false;status(id,"RUNNING",null);return true;});
            when(completion.submitted(eq(2L),anyLong(),any())).thenAnswer(call->{status(call.getArgument(1),"RUNNING",call.getArgument(2));return true;});
            doAnswer(call->{status(call.getArgument(1),call.getArgument(2),call.getArgument(3));return null;}).when(completion).finish(eq(2L),anyLong(),anyString(),any(),any(),any());
            runner=new GenerationRunner(tasks,mock(ProjectMapper.class),plans,mapper,catalog,List.of(adapter),inputs,mock(StorageService.class),billing,properties,Runnable::run,Clock.systemUTC(),completion);
        }
        void status(long id,String status,String provider){steps.compute(id,(key,old)->new StepRow(id,2,old.stepNo(),"VIDEO",old.shotId(),status,"model:66",provider,null,null,Instant.now(),null));}
    }
}
