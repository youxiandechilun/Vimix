package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.common.config.MediaRecoveryProperties;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.GenerationInputService;
import com.vimix.workbench.service.GenerationRunner;
import com.vimix.workbench.service.MediaTaskCompletionService;
import com.vimix.workbench.service.MediaTaskWatchdog;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.transaction.support.TransactionTemplate;

/** 私有 MySQL：失败即释放、有限核实、重启与迟到结果竞争；不请求外部模型。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MediaTaskLifecycleMysqlTest extends SdkBillingMysqlFixture {
    private static final long PRICE = 1_000;
    private static final MediaRecoveryProperties POLICY = new MediaRecoveryProperties(10, 30);

    @Test void confirmedFailureImmediatelyReleasesOnlyItsShareWhileOtherUnitsRemainQueued() {
        for (String kind : List.of("IMAGE", "VIDEO")) {
            var f = media(kind, 3);
            assertTrue(f.completion.begin(f.task, f.steps.getFirst()));
            f.completion.finish(f.task, f.steps.getFirst(), "FAILED", null, "PROVIDER_REJECTED", "上游明确未受理");
            assertEquals(2 * PRICE, credits.account(f.owner).orElseThrow().reservedMicro());
            assertEquals(1_000_000, credits.account(f.owner).orElseThrow().balanceMicro());
            assertEquals(PRICE, released(f));
            assertEquals("FAILED", step(f, 0).status());
            assertEquals("QUEUED", step(f, 1).status());
            long ledger = credits.ledgerCount(f.owner, null);
            f.completion.finish(f.task, f.steps.getFirst(), "FAILED", null, "PROVIDER_REJECTED", "重复通知");
            assertEquals(ledger, credits.ledgerCount(f.owner, null));
            assertEquals(2 * PRICE, credits.account(f.owner).orElseThrow().reservedMicro());
        }
    }

    @Test void firstUnknownWithoutTaskIdExpiresAtTenMinutesEvenAfterRepeatedEvidence() {
        for (String kind : List.of("IMAGE", "VIDEO")) {
            var f = media(kind, 1); unknown(f, 0, null);
            Instant first = step(f, 0).finishedAt();
            f.time.advance(Duration.ofMinutes(9));
            f.completion.finish(f.task, f.steps.getFirst(), "UNKNOWN", null, "RESULT_UNKNOWN", "再次核实仍无任务号");
            assertEquals(first, step(f, 0).finishedAt());
            assertFalse(f.completion.expire(f.task, f.steps.getFirst()));
            assertFalse(expiredIds(f).contains(f.steps.getFirst()));
            f.time.advance(Duration.ofMinutes(1));
            assertTrue(expiredIds(f).contains(f.steps.getFirst()));
            assertTrue(f.completion.expire(f.task, f.steps.getFirst()));
            assertWaived(f, 0);
            assertEquals("FAILED", tasks.find(f.task).orElseThrow().status());
            assertEquals(0, credits.account(f.owner).orElseThrow().reservedMicro());
            assertEquals(PRICE, released(f));
            verify(f.audit).audit(isNull(), eq("MEDIA_RECONCILIATION_EXPIRED"), eq("task_step"),
                    eq(String.valueOf(f.steps.getFirst())), contains("上游结果仍未确认"), contains("no resubmission"));
        }
    }

    @Test void providerIdDeadlineUsesFirstStartInsteadOfLatestUnknownOrPollingTime() {
        var f = media("VIDEO", 1);
        assertTrue(f.completion.begin(f.task, f.steps.getFirst()));
        Instant start = step(f, 0).startedAt();
        f.time.advance(Duration.ofMinutes(20));
        assertTrue(f.completion.submitted(f.task, f.steps.getFirst(), "provider-original"));
        f.completion.finish(f.task, f.steps.getFirst(), "UNKNOWN", "provider-original", "RESULT_UNKNOWN", "查询暂不可用");
        f.completion.complete(f.task);
        f.time.advance(Duration.ofMinutes(9));
        f.completion.finish(f.task, f.steps.getFirst(), "UNKNOWN", "provider-original", "RESULT_UNKNOWN", "仍在核实");
        assertEquals(start, step(f, 0).startedAt());
        assertFalse(f.completion.expire(f.task, f.steps.getFirst()));
        f.time.advance(Duration.ofMinutes(1));
        assertTrue(expiredIds(f).contains(f.steps.getFirst()));
        assertTrue(f.completion.expire(f.task, f.steps.getFirst()));
        assertWaived(f, 0);
        assertEquals("provider-original", step(f, 0).providerTaskId());
    }

    @Test void deliveredUnitsKeepTheirChargeAndLateCallbacksCannotReviveWaivedUnit() {
        for (String kind : List.of("IMAGE", "VIDEO")) {
            var f = media(kind, 3);
            assertTrue(f.completion.begin(f.task, f.steps.getFirst()));
            assertTrue(f.completion.deliver(candidate(f, 0)));
            assertTrue(f.completion.begin(f.task, f.steps.get(1)));
            f.completion.finish(f.task, f.steps.get(1), "FAILED", null, "PROVIDER_REJECTED", "未受理");
            unknown(f, 2, "provider-late");
            assertEquals(PRICE, credits.account(f.owner).orElseThrow().reservedMicro());
            assertEquals(PRICE, billing.authorization(f.authorization).settledMicro());
            f.time.advance(Duration.ofMinutes(30));
            assertTrue(f.completion.expire(f.task, f.steps.get(2)));
            assertEquals("PARTIAL", tasks.find(f.task).orElseThrow().status());
            assertEquals("SETTLED", billing.authorization(f.authorization).status());
            assertEquals(1_000_000 - PRICE, credits.account(f.owner).orElseThrow().balanceMicro());
            assertEquals(0, credits.account(f.owner).orElseThrow().reservedMicro());
            assertEquals(2 * PRICE, released(f));
            assertWaived(f, 2);
            long ledger = credits.ledgerCount(f.owner, null);
            assertFalse(f.completion.deliver(candidate(f, 2)));
            assertFalse(f.completion.begin(f.task, f.steps.get(2)));
            assertFalse(f.completion.submitted(f.task, f.steps.get(2), "late-new-id"));
            f.completion.finish(f.task, f.steps.get(2), "UNKNOWN", "late-new-id", "RESULT_UNKNOWN", "迟到通知");
            f.completion.finish(f.task, f.steps.get(2), "FAILED", null, "PROVIDER_FAILED", "迟到失败");
            assertFalse(f.completion.expire(f.task, f.steps.get(2)));
            f.completion.complete(f.task);
            assertEquals(ledger, credits.ledgerCount(f.owner, null));
            assertEquals(1, tasks.candidatesByTask(f.task).size());
            assertEquals("provider-late", step(f, 2).providerTaskId());
            assertEquals("PARTIAL", tasks.find(f.task).orElseThrow().status());
            assertWaived(f, 2);
        }
    }

    @Test void restartMarksRunningUnknownAndQueuedFailedWithoutResubmittingAnything() {
        var f = media("VIDEO", 3);
        assertTrue(f.completion.begin(f.task, f.steps.get(0)));
        assertTrue(f.completion.submitted(f.task, f.steps.get(0), "before-restart"));
        assertTrue(f.completion.begin(f.task, f.steps.get(1)));
        var runner = mock(GenerationRunner.class);
        doAnswer(invocation -> {
            f.completion.interrupted(invocation.getArgument(0));
            return null;
        }).when(runner).interrupt(anyLong());
        f.time.advance(Duration.ofSeconds(1));
        var watchdog = new MediaTaskWatchdog(tasks, mediaRecovery, f.completion, runner, POLICY, f.time);
        watchdog.recoverInterrupted();
        assertEquals("UNKNOWN", step(f, 0).status()); assertEquals("before-restart", step(f, 0).providerTaskId());
        assertEquals("UNKNOWN", step(f, 1).status()); assertNull(step(f, 1).providerTaskId());
        assertEquals("FAILED", step(f, 2).status()); assertEquals("MEDIA_NOT_SUBMITTED", step(f, 2).errorCode());
        assertEquals("RECONCILING", billing.authorization(f.authorization).status());
        assertEquals(2 * PRICE, credits.account(f.owner).orElseThrow().reservedMicro());
        long ledger = credits.ledgerCount(f.owner, null);
        watchdog.recoverInterrupted();
        assertEquals(ledger, credits.ledgerCount(f.owner, null));
        verify(runner, atLeastOnce()).interrupt(f.task);
        verify(runner, never()).start(anyLong());
        verify(runner, never()).recoverUnknown();
    }

    @Test void closingOneReconciledPhaseDoesNotFinalizeOtherQueuedPhaseOrReleaseItsInputs() {
        var f = media("IMAGE", 1);
        long model = f.owner * 10 + 1;
        sql("INSERT INTO model_config(id,code,display_name,kind,protocol,provider,model_id,created_at,updated_at) VALUES ("
                + model + ",'lifecycle-" + model + "','私库视频模型','VIDEO','local-test','test','video',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        var video = billing.authorize(new BillingService.AuthorizationRequest(f.owner, "other-phase-" + model,
                "GENERATE", null, null, null, model, model, PRICE, 1, PRICE, false));
        tasks.insertTaskAuthorization(f.task, "VIDEO", video.id());
        var pending = new GeneratedId(); tasks.insertStep(pending, f.task, 2, "VIDEO", null, "private-test");
        unknown(f, 0, null);
        assertEquals("RELEASED", billing.waivePending(f.authorization).status());
        f.completion.closeReconciled(f.task, f.steps.getFirst());
        assertEquals("CANCELLED", step(f, 0).status());
        assertEquals("QUEUED", tasks.steps(f.task).get(1).status());
        assertEquals("RUNNING", tasks.find(f.task).orElseThrow().status());
        assertEquals("RESERVED", billing.authorization(video.id()).status());
        assertEquals(PRICE, credits.account(f.owner).orElseThrow().reservedMicro());
        verify(f.inputs, never()).releaseCompletedInputs(any());
    }

    @Test void expiryAndDeliveryRaceCommitsExactlyOneFinancialOutcome() throws Exception {
        var f = media("VIDEO", 1); unknown(f, 0, "provider-race");
        f.time.advance(Duration.ofMinutes(30));
        var ready = new CountDownLatch(2); var go = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var expiration = executor.submit(() -> {
                ready.countDown(); assertTrue(go.await(10, TimeUnit.SECONDS));
                return f.completion.expire(f.task, f.steps.getFirst());
            });
            var delivery = executor.submit(() -> {
                ready.countDown(); assertTrue(go.await(10, TimeUnit.SECONDS));
                return f.completion.deliver(candidate(f, 0));
            });
            assertTrue(ready.await(10, TimeUnit.SECONDS)); go.countDown();
            boolean expired = expiration.get(20, TimeUnit.SECONDS), delivered = delivery.get(20, TimeUnit.SECONDS);
            assertNotEquals(expired, delivered);
            f.completion.complete(f.task);
            assertEquals(0, credits.account(f.owner).orElseThrow().reservedMicro());
            assertEquals(delivered ? PRICE : 0, billing.authorization(f.authorization).settledMicro());
            assertEquals(delivered ? 1 : 0, tasks.candidatesByTask(f.task).size());
            assertEquals(delivered ? "DELIVERED" : "WAIVED", billing.mediaUnits(f.authorization).getFirst().status());
            assertEquals(delivered ? "SUCCEEDED" : "FAILED", tasks.find(f.task).orElseThrow().status());
            assertEquals(1_000_000 - (delivered ? PRICE : 0), credits.account(f.owner).orElseThrow().balanceMicro());
        }
    }

    @Test void terminalTaskWithUnfinalizedPhaseIsScannedAndReleasesItsRemainingReservation() {
        for (String authorizationStatus : List.of("RESERVED", "RUNNING")) {
            var f = media("VIDEO", 1);
            // 模拟步骤和主任务聚合已提交，但进程在阶段授权终结之前退出。
            tasks.updateStep(f.steps.getFirst(), "FAILED", null, "PROVIDER_REJECTED", "上游未受理", f.time.instant());
            billing.recordMediaUnit(f.authorization, "task:" + f.task + ":step:1", f.steps.getFirst(), "FAILED");
            authorizations.updateStatus(f.authorization, authorizationStatus, f.time.instant());
            tasks.updateStatus(f.task, "PARTIAL", null, null, f.time.instant());
            assertEquals(PRICE, credits.account(f.owner).orElseThrow().reservedMicro());
            assertTrue(mediaRecovery.unfinalized(100).contains(f.task));

            f.completion.complete(f.task);

            assertEquals("RELEASED", billing.authorization(f.authorization).status());
            assertEquals("FAILED", tasks.find(f.task).orElseThrow().status());
            assertEquals(0, credits.account(f.owner).orElseThrow().reservedMicro());
            assertEquals(1_000_000, credits.account(f.owner).orElseThrow().balanceMicro());
            assertEquals(PRICE, released(f));
            assertFalse(mediaRecovery.unfinalized(100).contains(f.task));
            long ledger = credits.ledgerCount(f.owner, null);
            f.completion.complete(f.task);
            assertEquals(ledger, credits.ledgerCount(f.owner, null));
        }
    }

    @Test void auditFailureRollsBackWaiverRefundAndTaskStateTogether() {
        var f = media("IMAGE", 1); unknown(f, 0, null);
        var before = credits.account(f.owner).orElseThrow();
        long ledger = credits.ledgerCount(f.owner, null);
        doThrow(new IllegalStateException("审计暂不可写")).when(f.audit)
                .audit(isNull(), anyString(), anyString(), anyString(), anyString(), anyString());
        f.time.advance(Duration.ofMinutes(10));
        assertThrows(IllegalStateException.class, () -> f.completion.expire(f.task, f.steps.getFirst()));
        assertEquals(before, credits.account(f.owner).orElseThrow());
        assertEquals(ledger, credits.ledgerCount(f.owner, null));
        assertEquals("UNKNOWN", step(f, 0).status());
        assertEquals("UNKNOWN", tasks.find(f.task).orElseThrow().status());
        assertEquals("UNKNOWN", billing.mediaUnits(f.authorization).getFirst().status());
        assertEquals("RECONCILING", billing.authorization(f.authorization).status());
        verify(f.inputs, never()).releaseCompletedInputs(any());
        reset(f.audit);
        assertTrue(f.completion.expire(f.task, f.steps.getFirst()));
        assertWaived(f, 0);
    }

    private record Fixture(long owner, long task, long authorization, List<Long> steps, String kind,
            MutableClock time, AdminAuthService audit, GenerationInputService inputs,
            MediaTaskCompletionService completion) { }

    private Fixture media(String kind, int count) {
        var owner = unit(0); billing.finalizeAuthorization(owner.taskId());
        long model = owner.userId() * 10;
        sql("INSERT INTO model_config(id,code,display_name,kind,protocol,provider,model_id,created_at,updated_at) VALUES ("
                + model + ",'lifecycle-" + model + "','私库媒体模型','" + kind
                + "','local-test','test','test-model',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        var auth = billing.authorize(new BillingService.AuthorizationRequest(owner.userId(), "lifecycle-" + model,
                "GENERATE", null, null, null, model, model, count * PRICE, count, PRICE, false));
        var time = new MutableClock(); var key = new GeneratedId();
        tasks.insert(key, new TaskRow(0, owner.userId(), null, null, "GENERATE", "RUNNING", "lifecycle-task-" + model,
                null, null, null, null, null, 0, count, null, null, null, null, false, time.instant(), time.instant()), time.instant());
        tasks.insertTaskAuthorization(key.value(), kind, auth.id());
        var steps = new ArrayList<Long>();
        for (int number = 1; number <= count; number++) {
            var step = new GeneratedId(); tasks.insertStep(step, key.value(), number, kind, null, "private-test"); steps.add(step.value());
        }
        var audit = mock(AdminAuthService.class); var inputs = mock(GenerationInputService.class);
        var completion = new MediaTaskCompletionService(tasks, projects, billing, inputs, audit,
                new TransactionTemplate(manager), time, POLICY);
        return new Fixture(owner.userId(), key.value(), auth.id(), List.copyOf(steps), kind, time, audit, inputs, completion);
    }

    private void unknown(Fixture f, int number, String providerId) {
        assertTrue(f.completion.begin(f.task, f.steps.get(number)));
        if (providerId != null) assertTrue(f.completion.submitted(f.task, f.steps.get(number), providerId));
        f.completion.finish(f.task, f.steps.get(number), "UNKNOWN", providerId, "RESULT_UNKNOWN", "上游暂时无法确认");
        f.completion.complete(f.task);
    }

    private CandidateRow candidate(Fixture f, int number) {
        return new CandidateRow(0, f.owner, 1, f.task, f.steps.get(number), number + 1, f.kind, "私库候选", null,
                null, "AVAILABLE", false, false, f.time.instant(), f.time.instant().plus(Duration.ofHours(24)));
    }

    private StepRow step(Fixture f, int number) { return tasks.steps(f.task).get(number); }
    private long released(Fixture f) {
        return scalar("SELECT COALESCE(SUM(amount_micro),0) FROM credit_ledger WHERE authorization_id=" + f.authorization
                + " AND entry_type='RELEASE'");
    }
    private List<Long> expiredIds(Fixture f) {
        return mediaRecovery.expired(f.time.instant().minus(Duration.ofMinutes(10)),
                f.time.instant().minus(Duration.ofMinutes(30)), 100).stream().map(StepRow::id).toList();
    }
    private void assertWaived(Fixture f, int number) {
        assertEquals("FAILED", step(f, number).status());
        assertEquals("MEDIA_RECONCILIATION_EXPIRED", step(f, number).errorCode());
        String key = "task:" + f.task + ":step:" + (number + 1);
        assertEquals("WAIVED", billing.mediaUnits(f.authorization).stream().filter(u -> key.equals(u.unitKey())).findFirst().orElseThrow().status());
    }

    private static final class MutableClock extends Clock {
        private volatile Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        void advance(Duration amount) { now = now.plus(amount); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) {
            if (!ZoneOffset.UTC.equals(zone)) throw new IllegalArgumentException("测试仅使用 UTC");
            return this;
        }
        @Override public Instant instant() { return now; }
    }
}
