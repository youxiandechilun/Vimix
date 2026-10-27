package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** 只验证 worker 领取/失败/中断规则，不连接供应商。原 zC.ot: readable main 34617。 */
class StudioImageQueueTest {
    @Test void thirtyWorkersClaimEachItemExactlyOnceAndFailureDoesNotStopRest() throws Exception {
        var firstThirty=new CountDownLatch(30);
        var release=new CountDownLatch(1);
        var active=new AtomicInteger(); var maximum=new AtomicInteger();
        Set<Integer> seen=ConcurrentHashMap.newKeySet();
        var failure=new AtomicReference<Throwable>();
        var thread=Thread.startVirtualThread(() -> {
            try { StudioImageQueue.run(IntStream.range(0,65).boxed().toList(),item -> {
                assertTrue(seen.add(item)); int current=active.incrementAndGet(); maximum.accumulateAndGet(current,Math::max);
                firstThirty.countDown();
                try { assertTrue(release.await(5,TimeUnit.SECONDS)); }
                catch (InterruptedException interrupted) { throw new IllegalStateException(interrupted); }
                finally { active.decrementAndGet(); }
                if (item==3) throw new IllegalStateException("one failed");
            }); } catch (Throwable thrown) { failure.set(thrown); }
        });
        try {
            assertTrue(firstThirty.await(5,TimeUnit.SECONDS)); assertEquals(30,seen.size()); assertEquals(30,maximum.get());
        } finally { release.countDown(); }
        thread.join(5000); assertFalse(thread.isAlive()); assertEquals(65,seen.size());
        assertEquals("one failed",failure.get().getMessage()); assertEquals(0,active.get());
    }

    @Test void smallBatchHasOnlyItsNumberOfWorkersAndCompletionWaitsForEveryInFlightItem() throws Exception {
        var entered=new CountDownLatch(2); var release=new CountDownLatch(1); var returned=new CountDownLatch(1);
        var queue=Thread.startVirtualThread(() -> {
            StudioImageQueue.run(List.of(1,2),item -> {
                entered.countDown();
                try { assertTrue(release.await(5,TimeUnit.SECONDS)); }
                catch (InterruptedException interrupted) { throw new IllegalStateException(interrupted); }
            }); returned.countDown();
        });
        assertTrue(entered.await(5,TimeUnit.SECONDS)); assertEquals(1,returned.getCount());
        release.countDown(); queue.join(5000); assertEquals(0,returned.getCount());
    }

    @Test void interruptStopsFutureClaimsAndJoinsAllStartedWorkers() throws Exception {
        var entered=new CountDownLatch(30); var active=new AtomicInteger();
        var submitted=new AtomicInteger(); var result=new AtomicReference<Throwable>();
        var queue=Thread.startVirtualThread(() -> {
            try { StudioImageQueue.run(IntStream.range(0,100).boxed().toList(),item -> {
                submitted.incrementAndGet(); active.incrementAndGet(); entered.countDown();
                try { Thread.sleep(30_000); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                finally { active.decrementAndGet(); }
            }); } catch (Throwable failure) { result.set(failure); }
        });
        assertTrue(entered.await(5,TimeUnit.SECONDS)); queue.interrupt(); queue.join(5000);
        assertFalse(queue.isAlive()); assertEquals(30,submitted.get()); assertEquals(0,active.get());
        assertNotNull(result.get());
    }
}
