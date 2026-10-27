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
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** 真实 Runner 到 adapter.submit 的路径；mock 供应商、计费与存储，不连接任何上游。 */
class StudioImageRunnerTest {
    @TempDir Path dir;

    @Test @Timeout(15) void realStudioPathUsesThirtyWorkersContinuesAfterRejectedItemAndIsolatesFiles() throws Exception {
        var f=new Fixture(true,65); var started=new CountDownLatch(30); var release=new CountDownLatch(1);
        var active=new AtomicInteger(); var max=new AtomicInteger(); Set<Path> workDirs=ConcurrentHashMap.newKeySet();
        when(f.adapter.submit(any())).thenAnswer(call->{
            MediaAdapter.Input input=call.getArgument(0); assertTrue(workDirs.add(input.workDir()));
            int current=active.incrementAndGet(); max.accumulateAndGet(current,Math::max); started.countDown();
            try { assertTrue(release.await(5,TimeUnit.SECONDS)); }
            finally { active.decrementAndGet(); }
            throw new MediaAdapter.RejectedException("CONTENT_REJECTED","one failed");
        });
        var running=Thread.startVirtualThread(()->f.runner.start(2));
        try { assertTrue(started.await(5,TimeUnit.SECONDS)); assertEquals(30,max.get()); }
        finally { release.countDown(); }
        running.join(5000); assertFalse(running.isAlive()); assertEquals(65,workDirs.size());
        assertTrue(f.steps.values().stream().allMatch(step->"FAILED".equals(step.status())));
        verify(f.adapter,times(65)).submit(any()); verify(f.completion).complete(2);
    }

    @Test @Timeout(15) void lookWaitsOnlyItsSharedParentAndDoesNotWaitForUnrelatedSlowImage() throws Exception {
        var f=new Fixture(true,4); f.identity(102,101); f.identity(103,101);
        var parentStarted=new CountDownLatch(1); var parentRelease=new CountDownLatch(1);
        var unrelatedStarted=new CountDownLatch(1); var unrelatedRelease=new CountDownLatch(1); var looksStarted=new CountDownLatch(2);
        var parentCalls=new AtomicInteger();
        when(f.adapter.submit(any())).thenAnswer(call->{
            MediaAdapter.Input input=call.getArgument(0); long id=Long.parseLong(input.prompt());
            if(id==101) { parentCalls.incrementAndGet();parentStarted.countDown();assertTrue(parentRelease.await(5,TimeUnit.SECONDS));return new MediaAdapter.Submission("identity",f.image); }
            if(id==104) { unrelatedStarted.countDown();assertTrue(unrelatedRelease.await(5,TimeUnit.SECONDS)); }
            else { assertEquals("SUCCEEDED",f.steps.get(101L).status()); looksStarted.countDown(); }
            throw new MediaAdapter.RejectedException("PROVIDER_REJECTED","test done");
        });
        var running=Thread.startVirtualThread(()->f.runner.start(2));
        try {
            assertTrue(parentStarted.await(5,TimeUnit.SECONDS)); assertTrue(unrelatedStarted.await(5,TimeUnit.SECONDS));
            assertEquals(2,looksStarted.getCount()); parentRelease.countDown();
            assertTrue(looksStarted.await(5,TimeUnit.SECONDS)); assertEquals(1,unrelatedRelease.getCount()); assertEquals(1,parentCalls.get());
        } finally { parentRelease.countDown();unrelatedRelease.countDown(); }
        running.join(5000); assertFalse(running.isAlive()); verify(f.adapter,times(4)).submit(any());
    }

    @Test void unknownParentLeavesOnlyItsLookQueuedWhileIndependentItemFinishesAndResumeDoesNotResubmitParent() throws Exception {
        var f=new Fixture(true,3); f.identity(102,101);
        when(f.adapter.submit(any())).thenAnswer(call->{
            MediaAdapter.Input input=call.getArgument(0);
            if("101".equals(input.prompt()))throw new MediaAdapter.UnknownResultException("待核实","original-parent-task");
            throw new MediaAdapter.RejectedException("CONTENT_REJECTED","independent failure");
        });
        f.runner.start(2);
        assertEquals("UNKNOWN",f.steps.get(101L).status()); assertEquals("QUEUED",f.steps.get(102L).status()); assertEquals("FAILED",f.steps.get(103L).status());
        verify(f.adapter,times(2)).submit(any());
        f.status(101,"SUCCEEDED",null); when(f.task.status()).thenReturn("UNKNOWN"); f.runner.resume(2);
        assertEquals("FAILED",f.steps.get(102L).status()); verify(f.adapter,times(3)).submit(any());
        verify(f.adapter,times(1)).submit(argThat(input->"101".equals(input.prompt())));
    }

    @Test void failedParentSkipsOnlyItsDescendantsAndWorkbenchStillUsesSequentialPath() throws Exception {
        var f=new Fixture(true,3); f.identity(102,101);
        when(f.adapter.submit(any())).thenThrow(new MediaAdapter.RejectedException("CONTENT_REJECTED","test failure"));
        f.runner.start(2);
        assertEquals("FAILED",f.steps.get(102L).status()); verify(f.completion).finish(eq(2L),eq(102L),eq("FAILED"),isNull(),eq("DEPENDENCY_FAILED"),anyString());
        verify(f.adapter,times(2)).submit(any());
        var workbench=new Fixture(false,3); var threads=ConcurrentHashMap.<Thread>newKeySet();
        when(workbench.adapter.submit(any())).thenAnswer(call->{threads.add(Thread.currentThread());throw new MediaAdapter.RejectedException("PROVIDER_FAILED","test");});
        workbench.runner.start(2); assertEquals(Set.of(Thread.currentThread()),threads);
    }

    private final class Fixture {
        final ConcurrentHashMap<Long,StepRow> steps=new ConcurrentHashMap<>();
        final ConcurrentHashMap<Long,InputRow> snapshots=new ConcurrentHashMap<>();
        final TaskMapper tasks=mock(TaskMapper.class); final TaskRow task=mock(TaskRow.class);
        final GenerationInputMapper mapper=mock(GenerationInputMapper.class);
        final MediaTaskCompletionService completion=mock(MediaTaskCompletionService.class);
        final MediaAdapter adapter=mock(MediaAdapter.class); final GenerationRunner runner; final Path image;
        Fixture(boolean studio,int count) throws Exception {
            image=Files.write(dir.resolve(UUID.randomUUID()+".png"),new byte[]{'i'});
            var inputs=mock(GenerationInputService.class); var billing=mock(BillingService.class); var storage=mock(StorageService.class);
            var plans=mock(PlanService.class);var catalog=mock(ModelCatalogService.class);var properties=mock(VimixProperties.class);
            var model=mock(ModelRow.class);var auth=mock(AuthorizationRow.class);
            when(task.id()).thenReturn(2L);when(task.userId()).thenReturn(7L);when(task.planVersionId()).thenReturn(20L);when(task.status()).thenReturn("QUEUED");
            when(tasks.find(2)).thenReturn(Optional.of(task));when(tasks.claimQueued(eq(2L),any())).thenReturn(1);
            when(tasks.steps(2)).thenAnswer(call->steps.values().stream().sorted(Comparator.comparingInt(StepRow::stepNo)).toList());
            when(plans.isStudio(20)).thenReturn(studio);when(properties.dataPath()).thenReturn(dir);when(properties.candidateTtlHours()).thenReturn(24);
            when(tasks.taskAuthorization(2,"IMAGE")).thenReturn(Optional.of(99L));when(billing.authorization(99)).thenReturn(auth);
            when(auth.modelConfigId()).thenReturn(66L);when(catalog.model(66)).thenReturn(model);when(adapter.supports(model)).thenReturn(true);
            when(mapper.find(anyLong())).thenAnswer(call->Optional.ofNullable(snapshots.get((long)call.getArgument(0))));
            when(mapper.hasDependencies(2)).thenAnswer(call->snapshots.values().stream().anyMatch(row->row.sourceStepId()!=null));
            when(inputs.dependencyState(eq(7L),any())).thenAnswer(call->{
                InputRow row=call.getArgument(1);String state=steps.get(row.sourceStepId()).status();
                return "SUCCEEDED".equals(state)?GenerationInputService.DependencyState.READY:Set.of("FAILED","CANCELLED").contains(state)?GenerationInputService.DependencyState.FAILED:GenerationInputService.DependencyState.WAITING;
            });
            when(inputs.input(eq(7L),any(),same(model),eq(MediaAdapter.Kind.IMAGE),any())).thenAnswer(call->{
                InputRow row=call.getArgument(1);return new MediaAdapter.Input(model,MediaAdapter.Kind.IMAGE,row.prompt(),1000,null,null,"2:1",call.getArgument(4));
            });
            when(completion.begin(eq(2L),anyLong())).thenAnswer(call->{long id=call.getArgument(1);if(!"QUEUED".equals(steps.get(id).status()))return false;status(id,"RUNNING",null);return true;});
            when(completion.submitted(eq(2L),anyLong(),any())).thenAnswer(call->{status(call.getArgument(1),"RUNNING",call.getArgument(2));return true;});
            doAnswer(call->{status(call.getArgument(1),call.getArgument(2),call.getArgument(3));return null;}).when(completion).finish(eq(2L),anyLong(),anyString(),any(),any(),any());
            when(completion.deliver(any())).thenAnswer(call->{CandidateRow item=call.getArgument(0);status(item.stepId(),"SUCCEEDED",null);return true;});
            when(storage.stage(any(),anyLong())).thenReturn(new StorageService.Staged(image,"hash",1,new ProbeResult("image/png","png",MediaKind.IMAGE,200,100,null)));
            when(storage.commit(eq(7L),eq(Scope.TEMPORARY),any())).thenReturn(new ObjectRow(55,7,"TEMPORARY","hash",1,"image/png","temp/file",200,100,null,Instant.now()));
            for(int index=1;index<=count;index++) {
                long id=100+index;steps.put(id,new StepRow(id,2,index,"IMAGE",20L+index,"QUEUED","model:66",null,null,null,null,null));
                snapshots.put(id,new InputRow(id,"IMAGES",66,String.valueOf(id),1000,index,null,null,null,"[]",Instant.now()));
            }
            runner=new GenerationRunner(tasks,mock(ProjectMapper.class),plans,mapper,catalog,List.of(adapter),inputs,storage,billing,properties,Runnable::run,Clock.systemUTC(),completion);
        }
        void identity(long id,long parent) {
            var old=snapshots.get(id);snapshots.put(id,new InputRow(id,"IMAGES",66,old.prompt(),1000,old.shotNo(),null,null,null,"[]",Instant.now(),parent,"IDENTITY_IMAGE","2:1"));
        }
        void status(long id,String state,String provider) {
            steps.compute(id,(key,old)->new StepRow(id,2,old.stepNo(),old.stepType(),old.shotId(),state,old.providerCode(),provider,null,null,Instant.now(),null));
        }
    }
}
