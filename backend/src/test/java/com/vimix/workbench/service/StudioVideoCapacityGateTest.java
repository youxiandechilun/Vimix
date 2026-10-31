package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.test.util.ReflectionTestUtils;

class StudioVideoCapacityGateTest {
    @Test @Timeout(15) void twoProjectsShareFiftyActiveSlotsAndAcceptanceDoesNotReleaseTheSlot() throws Exception {
        var f=new Fixture();f.task(2,7,10);f.task(3,7,11);
        for(int index=0;index<60;index++)f.step(100+index,index<30?2:3,"QUEUED");
        var stopped=new AtomicBoolean();var fifty=new CountDownLatch(50);var fiftyOne=new CountDownLatch(51);
        f.afterBegin=()->{fifty.countDown();fiftyOne.countDown();};
        try(var threads=Executors.newVirtualThreadPerTaskExecutor()) {
            var futures=f.steps.values().stream().map(step->threads.submit(()->f.gate.begin(7,step.taskId(),step.id(),stopped::get))).toList();
            try {
                assertTrue(fifty.await(5,TimeUnit.SECONDS));assertTrue(f.waiting.await(5,TimeUnit.SECONDS));
                assertEquals(50,f.active(7));assertEquals(50,f.beginnings.get());assertEquals(1,fiftyOne.getCount());
                // RUNNING includes both POST in flight and accepted/polling work.
                assertTrue(f.steps.values().stream().filter(step->"RUNNING".equals(step.status())).anyMatch(step->step.taskId()==2));
                assertTrue(f.steps.values().stream().filter(step->"RUNNING".equals(step.status())).anyMatch(step->step.taskId()==3));
                long delivered=f.steps.values().stream().filter(step->"RUNNING".equals(step.status())).findFirst().orElseThrow().id();
                f.status(delivered,"SUCCEEDED");
                assertTrue(fiftyOne.await(5,TimeUnit.SECONDS));assertEquals(50,f.active(7));
            } finally { stopped.set(true); }
            long admitted=0;for(var future:futures)if(future.get(2,TimeUnit.SECONDS))admitted++;
            assertEquals(51,admitted);assertEquals(50,f.maximum.get());
        }
        assertNoRetainedGates(f.gate);
    }

    @Test @Timeout(10) void countAndCommittedBeginAreOneAccountCriticalSectionButAnotherUserIsIndependent() throws Exception {
        var f=new Fixture();f.task(2,7,10);f.task(3,7,11);f.task(4,9,12);
        for(int index=0;index<49;index++)f.step(100+index,2,"UNKNOWN");
        f.step(500,2,"QUEUED");f.step(501,3,"QUEUED");f.step(900,4,"QUEUED");
        var entered=new CountDownLatch(1);var commit=new CountDownLatch(1);var stopSecond=new AtomicBoolean();
        doAnswer(call->{entered.countDown();assertTrue(commit.await(5,TimeUnit.SECONDS));return f.admit(2,500);}).when(f.completion).begin(2,500);
        try(var threads=Executors.newVirtualThreadPerTaskExecutor()) {
            var first=threads.submit(()->f.gate.begin(7,2,500,()->false));
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            var second=threads.submit(()->f.gate.begin(7,3,501,stopSecond::get));
            try {
                assertTrue(threads.submit(()->f.gate.begin(9,4,900,()->false)).get(1,TimeUnit.SECONDS));
                verify(f.completion,never()).begin(3,501);
                assertEquals(49,f.active(7)); // The first begin has not committed yet.
                commit.countDown();assertTrue(first.get(2,TimeUnit.SECONDS));
                assertTrue(f.waiting.await(2,TimeUnit.SECONDS));assertEquals(50,f.active(7));
                stopSecond.set(true);assertFalse(second.get(2,TimeUnit.SECONDS));
                verify(f.completion,never()).begin(3,501);
            } finally { commit.countDown();stopSecond.set(true); }
        }
        assertNoRetainedGates(f.gate);
    }

    @Test void restartReadsExistingUnknownRowsAndOnlyTerminalCompletionFreesCapacity() {
        var f=new Fixture();f.task(2,7,10);f.task(3,7,11);
        for(int index=0;index<50;index++)f.step(100+index,2,"UNKNOWN");
        f.step(500,3,"QUEUED");var waits=new AtomicInteger();
        f.pause.set(millis->{assertEquals(500,millis);assertEquals(50,f.active(7));assertEquals(0,f.beginnings.get());
            assertEquals(1,waits.incrementAndGet());f.status(100,"FAILED");});
        // A fresh gate has no in-memory reservation history, yet all fifty old
        // UNKNOWN operations still occupy their account capacity.
        var restarted=new StudioVideoCapacityGate(f.tasks,f.completion,millis->f.pause.get().await(millis));
        assertTrue(restarted.begin(7,3,500,()->false));assertEquals(1,waits.get());assertEquals(50,f.active(7));
        assertEquals(49,f.steps.values().stream().filter(step->"UNKNOWN".equals(step.status())).count());
    }

    @Test void waitingStopCancellationAndNoLongerQueuedDoNotBeginOrReserveCapacity() {
        for(String reason:new String[]{"STOP","CANCEL_REQUESTED","STEP_CLOSED"}) {
            var f=new Fixture();f.task(2,7,10);f.task(3,7,11);
            for(int index=0;index<50;index++)f.step(100+index,2,"RUNNING");f.step(500,3,"QUEUED");
            var stopped=new AtomicBoolean();f.pause.set(millis->{
                assertEquals(500,millis);
                if("STOP".equals(reason))stopped.set(true);
                else if("CANCEL_REQUESTED".equals(reason))f.taskStatus.put(3L,"CANCEL_REQUESTED");
                else f.status(500,"CANCELLED");
            });
            assertFalse(f.gate.begin(7,3,500,stopped::get));
            verify(f.completion,never()).begin(anyLong(),anyLong());assertEquals(50,f.active(7));
            assertEquals("STEP_CLOSED".equals(reason)?"CANCELLED":"QUEUED",f.steps.get(500L).status());
            assertNoRetainedGates(f.gate);
        }
    }

    @Test void interruptedWaitRetainsInterruptAndNeverBeginsTheQueuedVideo() {
        var f=new Fixture();f.task(2,7,10);f.task(3,7,11);
        for(int index=0;index<50;index++)f.step(100+index,2,"RUNNING");f.step(500,3,"QUEUED");
        f.pause.set(millis->{throw new InterruptedException("cancel waiting");});
        try { assertFalse(f.gate.begin(7,3,500,()->false));assertTrue(Thread.currentThread().isInterrupted()); }
        finally { Thread.interrupted(); }
        verify(f.completion,never()).begin(anyLong(),anyLong());
        assertNoRetainedGates(f.gate);
    }

    @Test void failedBeginDoesNotInventAnInMemoryReservationAndWrongOwnerCannotUseTheGate() {
        var f=new Fixture();f.task(2,7,10);
        for(int index=0;index<49;index++)f.step(100+index,2,"RUNNING");f.step(500,2,"QUEUED");f.step(501,2,"QUEUED");
        doReturn(false).when(f.completion).begin(2,500);
        assertFalse(f.gate.begin(7,2,500,()->false));assertEquals(49,f.active(7));
        assertTrue(f.gate.begin(7,2,501,()->false));assertEquals(50,f.active(7));
        assertFalse(f.gate.begin(99,2,500,()->false));verify(f.tasks,never()).countOwnedActiveVideoSteps(99);
        assertNoRetainedGates(f.gate);
    }

    @Test void completedUsersAndFailuresDoNotAccumulateGates() {
        var f=new Fixture();
        for(long user=1;user<=200;user++) {
            f.task(user,user,user);f.step(user,user,"QUEUED");
            assertTrue(f.gate.begin(user,user,user,()->false));
            assertNoRetainedGates(f.gate);
        }
        f.task(501,501,501);f.step(501,501,"QUEUED");
        doThrow(new IllegalStateException("begin failed")).when(f.completion).begin(501,501);
        assertThrows(IllegalStateException.class,()->f.gate.begin(501,501,501,()->false));
        assertNoRetainedGates(f.gate);
        assertThrows(IllegalArgumentException.class,()->f.gate.begin(502,502,502,()->{throw new IllegalArgumentException("stopped failed");}));
        assertNoRetainedGates(f.gate);
    }

    @Test @Timeout(10) void oneLeavingWaiterCannotReplaceTheMonitorOfOtherCallers() throws Exception {
        var f=new Fixture();f.task(2,7,10);
        for(int index=0;index<50;index++)f.step(100+index,2,"RUNNING");
        f.step(500,2,"QUEUED");f.step(501,2,"QUEUED");
        var release=new CountDownLatch(1);var firstWait=new CountDownLatch(1);
        f.pause.set(millis->{firstWait.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));});
        try(var threads=Executors.newVirtualThreadPerTaskExecutor()) {
            var waiting=threads.submit(()->f.gate.begin(7,2,500,()->false));
            assertTrue(firstWait.await(5,TimeUnit.SECONDS));
            var gates=(Map<?,?>)ReflectionTestUtils.getField(f.gate,"users");
            Object retained=gates.get(7L);
            try {
                assertFalse(f.gate.begin(7,2,501,()->true));
                assertSame(retained,gates.get(7L));
                f.status(100,"SUCCEEDED");
            } finally {release.countDown();}
            assertTrue(waiting.get(5,TimeUnit.SECONDS));
        }
        assertNoRetainedGates(f.gate);
    }

    private static void assertNoRetainedGates(StudioVideoCapacityGate gate) {
        assertTrue(((Map<?,?>)ReflectionTestUtils.getField(gate,"users")).isEmpty(),"结束的账号不能永久占用锁对象");
    }

    private static final class Fixture {
        final TaskMapper tasks=mock(TaskMapper.class);
        final MediaTaskCompletionService completion=mock(MediaTaskCompletionService.class);
        final Map<Long,TaskRow> owners=new ConcurrentHashMap<>();
        final Map<Long,String> taskStatus=new ConcurrentHashMap<>();
        final ConcurrentHashMap<Long,StepRow> steps=new ConcurrentHashMap<>();
        final AtomicInteger beginnings=new AtomicInteger(),maximum=new AtomicInteger();
        final CountDownLatch waiting=new CountDownLatch(1);
        final AtomicReference<StudioVideoCapacityGate.Pause> pause=new AtomicReference<>(millis->Thread.sleep(10));
        final StudioVideoCapacityGate gate;
        volatile Runnable afterBegin=()->{};
        Fixture() {
            when(tasks.find(anyLong())).thenAnswer(call->Optional.ofNullable(owners.get(call.<Long>getArgument(0))));
            when(tasks.steps(anyLong())).thenAnswer(call->steps.values().stream().filter(step->step.taskId()==call.<Long>getArgument(0))
                    .sorted(Comparator.comparingInt(StepRow::stepNo)).toList());
            when(tasks.countOwnedActiveVideoSteps(anyLong())).thenAnswer(call->active(call.getArgument(0)));
            when(completion.begin(anyLong(),anyLong())).thenAnswer(call->admit(call.getArgument(0),call.getArgument(1)));
            gate=new StudioVideoCapacityGate(tasks,completion,millis->{waiting.countDown();pause.get().await(millis);});
        }
        void task(long id,long user,long project) {
            var task=mock(TaskRow.class);taskStatus.put(id,"RUNNING");
            when(task.id()).thenReturn(id);when(task.userId()).thenReturn(user);when(task.projectId()).thenReturn(project);
            when(task.status()).thenAnswer(call->taskStatus.get(id));owners.put(id,task);
        }
        void step(long id,long task,String status) { steps.put(id,new StepRow(id,task,(int)id,"VIDEO",null,status,"model:66",
                "UNKNOWN".equals(status)?"existing-provider-"+id:null,null,null,"QUEUED".equals(status)?null:Instant.now(),null)); }
        void status(long id,String status) { steps.compute(id,(key,old)->new StepRow(old.id(),old.taskId(),old.stepNo(),old.stepType(),old.shotId(),
                status,old.providerCode(),old.providerTaskId(),old.errorCode(),old.errorMessage(),old.startedAt(),old.finishedAt())); }
        long active(long user) { return steps.values().stream().filter(step->owners.get(step.taskId()).userId()==user)
                .filter(step->"VIDEO".equals(step.stepType())&&("RUNNING".equals(step.status())||"UNKNOWN".equals(step.status()))).count(); }
        boolean admit(long task,long step) {
            var current=steps.get(step);if(current==null||current.taskId()!=task||!"QUEUED".equals(current.status()))return false;
            status(step,"RUNNING");beginnings.incrementAndGet();maximum.accumulateAndGet((int)active(owners.get(task).userId()),Math::max);
            afterBegin.run();return true;
        }
    }
}
