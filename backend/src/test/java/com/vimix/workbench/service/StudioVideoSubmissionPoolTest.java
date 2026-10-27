package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** 原 Gp 的提交边界：受理即释放，不等待生成/下载；无供应商调用。 */
class StudioVideoSubmissionPoolTest {
    @Test @Timeout(15) void atMostFiftySubmissionsAreInFlightAndEveryItemIsClaimedOnce() throws Exception {
        var firstFifty=new CountDownLatch(50);var release=new CountDownLatch(1);
        var active=new AtomicInteger();var maximum=new AtomicInteger();Set<Integer> seen=ConcurrentHashMap.newKeySet();
        var queue=Thread.startVirtualThread(()->StudioVideoSubmissionPool.run(123,100,()->false,(index,accepted)->{
            assertTrue(seen.add(index));int count=active.incrementAndGet();maximum.accumulateAndGet(count,Math::max);firstFifty.countDown();
            try { assertTrue(release.await(5,TimeUnit.SECONDS)); }
            catch(InterruptedException interrupted){throw new IllegalStateException(interrupted);}
            finally {active.decrementAndGet();}
            accepted.accept(true);
        }));
        try {assertTrue(firstFifty.await(5,TimeUnit.SECONDS));assertEquals(50,seen.size());assertEquals(50,maximum.get());}
        finally {release.countDown();}
        queue.join(5000);assertFalse(queue.isAlive());assertEquals(123,seen.size());assertTrue(maximum.get()<=50);assertEquals(0,active.get());
    }

    @Test @Timeout(15) void acceptedCallbackReleasesSlotWhileGenerationStillWaitsAndFinalReturnJoinsAllDeliveries() throws Exception {
        var allSubmitted=new CountDownLatch(4);var generationRelease=new CountDownLatch(1);var returned=new CountDownLatch(1);
        var generating=new AtomicInteger();var maximum=new AtomicInteger();
        var queue=Thread.startVirtualThread(()->{
            StudioVideoSubmissionPool.run(4,1,()->false,(index,accepted)->{
                accepted.accept(true);int count=generating.incrementAndGet();maximum.accumulateAndGet(count,Math::max);allSubmitted.countDown();
                try {assertTrue(generationRelease.await(5,TimeUnit.SECONDS));}
                catch(InterruptedException interrupted){throw new IllegalStateException(interrupted);}
                finally {generating.decrementAndGet();}
            });returned.countDown();
        });
        try {assertTrue(allSubmitted.await(5,TimeUnit.SECONDS));assertEquals(4,maximum.get());assertEquals(1,returned.getCount());}
        finally {generationRelease.countDown();}
        queue.join(5000);assertFalse(queue.isAlive());assertEquals(0,returned.getCount());assertEquals(0,generating.get());
    }

    @Test @Timeout(15) void firstSubmissionFailureStopsNewClaimsButAlreadyAcceptedTaskContinuesUntilDeliverySettles() throws Exception {
        var acceptedStillRunning=new CountDownLatch(1);var rejected=new CountDownLatch(1);var delivered=new CountDownLatch(1);
        var release=new CountDownLatch(1);Set<Integer> claimed=ConcurrentHashMap.newKeySet();var returned=new CountDownLatch(1);
        var queue=Thread.startVirtualThread(()->{
            StudioVideoSubmissionPool.run(10,1,()->false,(index,accepted)->{
                claimed.add(index);
                if(index==1){rejected.countDown();return;}
                accepted.accept(true);acceptedStillRunning.countDown();
                try {assertTrue(release.await(5,TimeUnit.SECONDS));}
                catch(InterruptedException interrupted){throw new IllegalStateException(interrupted);}
                delivered.countDown();
            });returned.countDown();
        });
        try {assertTrue(acceptedStillRunning.await(5,TimeUnit.SECONDS));assertTrue(rejected.await(5,TimeUnit.SECONDS));assertEquals(1,returned.getCount());}
        finally {release.countDown();}
        queue.join(5000);assertFalse(queue.isAlive());assertEquals(Set.of(0,1),claimed);assertEquals(0,delivered.getCount());assertEquals(0,returned.getCount());
    }

    @Test @Timeout(15) void exceptionAfterAcceptanceDoesNotSuppressNewSubmissionsAndIsReportedAfterOtherDeliveriesSettle() throws Exception {
        var allSubmitted=new CountDownLatch(8);var release=new CountDownLatch(1);var remaining=new AtomicInteger();var failure=new AtomicReference<Throwable>();
        var queue=Thread.startVirtualThread(()->{
            try {StudioVideoSubmissionPool.run(8,1,()->false,(index,accepted)->{
                accepted.accept(true);allSubmitted.countDown();
                if(index==0)throw new IllegalStateException("generation failed after accepted");
                remaining.incrementAndGet();
                try {assertTrue(release.await(5,TimeUnit.SECONDS));}
                catch(InterruptedException interrupted){throw new IllegalStateException(interrupted);}
                finally {remaining.decrementAndGet();}
            });}catch(Throwable error){failure.set(error);}
        });
        try {assertTrue(allSubmitted.await(5,TimeUnit.SECONDS));assertNull(failure.get());assertTrue(queue.isAlive());}
        finally {release.countDown();}
        queue.join(5000);assertFalse(queue.isAlive());assertNotNull(failure.get());assertEquals(0,remaining.get());
    }

    @Test void stoppedBeforeSubmissionDoesNotClaimAndStopAfterAcceptanceDoesNotCancelAcceptedWork() {
        var calls=new AtomicInteger();StudioVideoSubmissionPool.run(4,50,()->true,(index,accepted)->calls.incrementAndGet());assertEquals(0,calls.get());
        var stopped=new AtomicBoolean();var delivered=new AtomicBoolean();
        StudioVideoSubmissionPool.run(4,1,stopped::get,(index,accepted)->{calls.incrementAndGet();stopped.set(true);accepted.accept(true);delivered.set(true);});
        assertEquals(1,calls.get());assertTrue(delivered.get());
    }
}
