package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentUnitService.CompletionHandler;
import com.vimix.common.web.BusinessException;
import com.vimix.credit.model.SdkBillingModels.Charge;
import com.vimix.credit.model.SdkBillingModels.Outcome;
import com.vimix.credit.model.SdkBillingModels.RecordRequest;
import com.vimix.credit.model.SdkBillingModels.Tokens;
import com.vimix.credit.service.UsageNormalizer.RawUsage;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SdkBillingMysqlTest extends SdkBillingMysqlFixture {
    private final Tokens tokens = new Tokens(10L, 1L, 5L, 2L); // 35 microPoint

    @Test
    void accountModelAndCrossUnitReuseAreRejected() {
        var a = unit(500); var b = unit(500); var c = charge(a, "a");
        var wrongAccount = new Charge(c.id(), "user:" + b.userId(), c.purpose(), c.projectId(), c.sessionId(), c.runId(),
                c.routeId(), c.kind(), c.model(), c.adapter(), c.reservedMicros());
        assertThrows(BusinessException.class, () -> service.authorize(a, wrongAccount));
        var wrongModel = new Charge(c.id(), c.account(), c.purpose(), c.projectId(), c.sessionId(), c.runId(),
                c.routeId(), c.kind(), "other-model", c.adapter(), c.reservedMicros());
        assertThrows(BusinessException.class, () -> service.authorize(a, wrongModel));
        assertTrue(service.authorize(a, c).allowed());
        var reused = new Charge(c.id(), "user:" + b.userId(), c.purpose(), c.projectId(), c.sessionId(), c.runId(),
                c.routeId(), c.kind(), c.model(), c.adapter(), c.reservedMicros());
        assertThrows(BusinessException.class, () -> service.authorize(b, reused));
    }

    @Test
    void duplicateAuthorizationAllocatesOnlyOnceAndUsdIsNotTreatedAsPoints() {
        var u = unit(500); var c = charge(u, "a");
        assertTrue(service.authorize(u, c).allowed());
        assertTrue(service.authorize(u, c).allowed());
        assertEquals(340L, calls.reserved(u.taskId()).longValueExact());
        assertEquals(500L, credits.account(u.userId()).orElseThrow().reservedMicro());
        assertEquals(1, authorizations.usages(u.taskId()).size());
        var refused=service.authorize(u, charge(u, "b"));
        assertFalse(refused.allowed());assertEquals("TEXT_BUDGET_EXHAUSTED",refused.code());
        assertEquals(1,authorizations.usages(u.taskId()).size());
        assertEquals(340L,calls.reserved(u.taskId()).longValueExact());
    }

    @Test
    void unknownThenSettledRevisesExistingUsageAndFinalizesLate() {
        var u = unit(500); var c = charge(u, "a");
        assertTrue(service.authorize(u, c).allowed());
        record(u, c, "unknown", 1, null);
        assertEquals("RECONCILING", billing.finalizeAuthorization(u.taskId()).status());
        assertEquals(500L, credits.account(u.userId()).orElseThrow().reservedMicro());
        record(u, c, "settled", 2, tokens);
        record(u, c, "unknown", 1, null);
        record(u, c, "settled", 2, tokens);
        assertEquals("SETTLED", billing.authorization(u.taskId()).status());
        assertEquals(35L, billing.authorization(u.taskId()).settledTextMicro());
        assertEquals(0L, credits.account(u.userId()).orElseThrow().reservedMicro());
        assertEquals(999965L, credits.account(u.userId()).orElseThrow().balanceMicro());
        assertEquals(1, authorizations.usages(u.taskId()).size());
        assertEquals(10L, authorizations.usages(u.taskId()).getFirst().uncachedInputTokens());
        assertEquals("COMPLETE", authorizations.usages(u.taskId()).getFirst().integrity());
        assertEquals(2L, calls.find(c.id()).orElseThrow().revision());
    }

    @Test
    void refusedRecoveryBudgetPreservesUnknownChargeAndRecordsOnlyZeroCostVoid() {
        var u=unit(500);var original=charge(u,"original");var recovery=charge(u,"recovery");
        assertTrue(service.authorize(u,original).allowed());record(u,original,"unknown",1,null);
        var refused=service.authorize(u,recovery);
        assertFalse(refused.allowed());assertEquals("TEXT_BUDGET_EXHAUSTED",refused.code());
        assertTrue(calls.find(recovery.id()).isEmpty());
        record(u,recovery,"void",1,null);
        assertEquals("UNKNOWN",calls.find(original.id()).orElseThrow().status());
        assertEquals("VOID",calls.find(recovery.id()).orElseThrow().status());
        assertEquals(0L,calls.find(recovery.id()).orElseThrow().reservedPointMicro());
        assertEquals(340L,calls.reserved(u.taskId()).longValueExact());
        assertEquals(1,authorizations.usages(u.taskId()).size());
        assertEquals("MISSING",authorizations.usages(u.taskId()).getFirst().integrity());
        assertEquals("RECONCILING",billing.finalizeAuthorization(u.taskId()).status());
        assertEquals(500L,credits.account(u.userId()).orElseThrow().reservedMicro());
        assertEquals(1000000L,credits.account(u.userId()).orElseThrow().balanceMicro());
        assertEquals(0L,credits.ledgerCount(u.userId(),List.of("SETTLE")));
    }

    @Test
    void voidReleasesCallReservationWithoutChargingAndCannotBeReauthorized() {
        var u = unit(500); var c = charge(u, "a");
        assertTrue(service.authorize(u, c).allowed());
        record(u, c, "void", 1, null);
        assertEquals(0L, calls.reserved(u.taskId()).longValueExact());
        assertFalse(service.authorize(u, c).allowed());
        assertTrue(service.authorize(u, charge(u, "b")).allowed());
        record(u, charge(u, "b"), "void", 1, null);
        assertEquals("RELEASED", billing.finalizeAuthorization(u.taskId()).status());
        assertEquals(1000000L, credits.account(u.userId()).orElseThrow().balanceMicro());
    }

    @Test
    void voidBeforeAuthorizeLeavesPermanentTombstone() {
        var u = unit(500); var c = charge(u, "a");
        record(u, c, "void", 1, null);
        assertFalse(service.authorize(u, c).allowed());
        assertEquals("VOID", calls.find(c.id()).orElseThrow().status());
        assertTrue(authorizations.usages(u.taskId()).isEmpty());
        assertEquals("RELEASED", billing.finalizeAuthorization(u.taskId()).status());
        record(u, c, "void", 1, null);
        assertEquals("RELEASED", billing.authorization(u.taskId()).status());
    }

    @Test
    void parallelRequestsCannotOverAllocateTheSameAuthorization() throws Exception {
        var u = unit(500); var ready = new CountDownLatch(2); var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { ready.countDown(); assertTrue(start.await(5, TimeUnit.SECONDS)); return service.authorize(u, charge(u, "a")).allowed(); });
            var second = executor.submit(() -> { ready.countDown(); assertTrue(start.await(5, TimeUnit.SECONDS)); return service.authorize(u, charge(u, "b")).allowed(); });
            assertTrue(ready.await(5, TimeUnit.SECONDS)); start.countDown();
            assertNotEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        } finally { start.countDown(); }
        assertEquals(340L, calls.reserved(u.taskId()).longValueExact());
        assertEquals(1, authorizations.usages(u.taskId()).size());
    }

    @Test
    void completedUsagePlusRemainingReservationsControlsNextRequest() {
        var u = unit(360); var c = charge(u, "a");
        assertTrue(service.authorize(u, c).allowed()); record(u, c, "settled", 1, tokens);
        assertFalse(service.authorize(u, charge(u, "b")).allowed()); // 35 + 340 > 360
        assertEquals(0L, calls.reserved(u.taskId()).longValueExact());
    }

    @Test
    void resultBeforeRecordKeepsOpenReservationAndLateRecordSettlesIt() {
        var u = unit(500); var c = charge(u, "a"); assertTrue(service.authorize(u, c).allowed());
        var handler = mock(CompletionHandler.class); when(handler.supports("CHAT")).thenReturn(true);
        var result = new UnitResult(u.unitId(), "completed", "结果", null, "run", false);
        units(handler).complete(u, result);
        assertEquals("COMPLETED", tasks.unit(u.unitId()).orElseThrow().status());
        assertEquals("RECONCILING", billing.authorization(u.taskId()).status());
        assertFalse(service.authorize(u, charge(u, "b")).allowed());
        record(u, c, "settled", 1, tokens);
        assertEquals("SETTLED", billing.authorization(u.taskId()).status());
    }

    @Test
    void publicationFailureRollsBackCompletionAndSettlementThenRetrySucceeds() {
        var u = unit(500); var c = charge(u, "a"); assertTrue(service.authorize(u, c).allowed());
        record(u, c, "settled", 1, tokens);
        var handler = mock(CompletionHandler.class); when(handler.supports("CHAT")).thenReturn(true);
        doThrow(new IllegalStateException("发布失败")).doNothing().when(handler).complete(any(), any(), any());
        var units = units(handler); var result = new UnitResult(u.unitId(), "completed", "结果", null, "run", false);
        assertThrows(IllegalStateException.class, () -> units.complete(u, result));
        assertEquals("RUNNING", tasks.unit(u.unitId()).orElseThrow().status());
        assertEquals(0L, billing.authorization(u.taskId()).settledTextMicro());
        assertEquals(1000000L, credits.account(u.userId()).orElseThrow().balanceMicro());
        verify(handler, never()).afterComplete(any(), any());
        units.complete(u, result); units.complete(u, result);
        assertEquals("COMPLETED", tasks.unit(u.unitId()).orElseThrow().status());
        assertEquals(35L, billing.authorization(u.taskId()).settledTextMicro());
        assertEquals(1L, credits.ledgerCount(u.userId(), List.of("SETTLE")));
        verify(handler, times(2)).complete(any(), any(), any());
    }

    @Test
    void mismatchedResultUnitIsRejectedBeforeMutation() {
        var u = unit(500);
        assertThrows(BusinessException.class, () -> units(mock(CompletionHandler.class)).complete(u,
                new UnitResult("other", "completed", "结果", null, "run", false)));
        assertEquals("RUNNING", tasks.unit(u.unitId()).orElseThrow().status());
    }

    @Test
    void administratorReconciliationUpdatesSameChargeAndLateSdkDoesNotOverride() {
        var u = unit(500); var c = charge(u, "a"); assertTrue(service.authorize(u, c).allowed());
        record(u, c, "unknown", 1, null); billing.finalizeAuthorization(u.taskId());
        long usageId = authorizations.usages(u.taskId()).getFirst().id();
        var editedModel = mock(com.vimix.modelcfg.model.ModelRows.ModelRow.class);
        when(editedModel.protocol()).thenReturn("anthropic-messages");
        doReturn(editedModel).when(catalog).model(99);
        try { billing.resolveUsage(u.taskId(), usageId, new RawUsage(true, 17L, 1L, 5L, 2L)); }
        finally { doReturn(SdkBillingPolicyTest.model()).when(catalog).model(99); }
        assertEquals("RECONCILED", calls.find(c.id()).orElseThrow().status());
        assertEquals(35L, billing.authorization(u.taskId()).settledTextMicro());
        record(u, c, "settled", 2, new Tokens(20L, 1L, 0L, 0L));
        assertEquals(35L, billing.authorization(u.taskId()).settledTextMicro());
        assertEquals(0L, calls.reserved(u.taskId()).longValueExact());
    }

    @Test
    void administratorWaiverFinalizesWithoutReopeningOnLateSdk() {
        var u = unit(500); var c = charge(u, "a"); assertTrue(service.authorize(u, c).allowed());
        record(u, c, "unknown", 1, null); billing.finalizeAuthorization(u.taskId());
        billing.waivePending(u.taskId()); record(u, c, "settled", 2, tokens);
        assertEquals("WAIVED", calls.find(c.id()).orElseThrow().status());
        assertEquals("RELEASED", billing.authorization(u.taskId()).status());
        assertEquals(0L, credits.account(u.userId()).orElseThrow().reservedMicro());
    }

    @Test
    void unknownEvidenceSurvivesAcknowledgmentWithoutCharging() {
        var u = unit(500); var c = charge(u, "a"); assertTrue(service.authorize(u, c).allowed());
        service.record(u, new RecordRequest(c, new Outcome("unknown", 1L, tokens, 10L,
                "evidence", "待核费用", "provider-response")));
        var call = calls.find(c.id()).orElseThrow();
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var saved = json.readTree(call.outcomeJson());
        assertEquals(10, saved.path("tokens").path("input").asInt());
        assertEquals("待核费用", saved.path("reason").asText());
        assertEquals("provider-response", call.responseId());
        assertEquals(c.id(), json.readTree(call.chargeJson()).path("id").asText());
        assertEquals("MISSING", authorizations.usages(u.taskId()).getFirst().integrity());
    }

    @Test
    void interruptedResultKeepsPendingUsageForReconciliation() {
        var u = unit(500); var c = charge(u, "a"); assertTrue(service.authorize(u, c).allowed());
        units(mock(CompletionHandler.class)).complete(u, new UnitResult(u.unitId(), "interrupted", null, "进程中断", "run", false));
        assertEquals("FAILED", tasks.unit(u.unitId()).orElseThrow().status());
        assertEquals("RECONCILING", billing.authorization(u.taskId()).status());
    }

    @Test
    void rejectedOldModelCanStillAcknowledgeVoidAndNeverAllocateAgain() {
        var u = unit(500); var c = charge(u, "a");
        var old = new Charge(c.id(), c.account(), c.purpose(), c.projectId(), c.sessionId(), c.runId(),
                c.routeId(), c.kind(), "old-model", "openai-responses", c.reservedMicros());
        assertThrows(BusinessException.class, () -> service.authorize(u, old));
        record(u, old, "void", 1, null);
        assertFalse(service.authorize(u, old).allowed());
        assertEquals("VOID", calls.find(c.id()).orElseThrow().status());
        assertTrue(authorizations.usages(u.taskId()).isEmpty());
    }

    @Test
    void duplicateAutomaticGenerationPauseNoticeIsPersistedOnce() {
        var u = unit(500);
        sql("INSERT INTO project(id,user_id,mode,title,status,created_at,updated_at) VALUES (" + u.userId()
                + "," + u.userId() + ",'REFERENCE','测试','DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        projects.insertNoticeOnce(u.userId(), "auto-plan-paused:1", "原通知", java.time.Instant.now());
        projects.insertNoticeOnce(u.userId(), "auto-plan-paused:1", "重复通知", java.time.Instant.now());
        assertEquals(1, projects.recentMessages(u.userId(), 100).size());
        assertEquals("原通知", projects.messageByClientId(u.userId(), "auto-plan-paused:1").orElseThrow().content());
    }

    @Test
    void activeUnitUsesPersistedRouteLimitEvenWhenLiveModelChanges() {
        var u = unit(500); var c = charge(u, "a");
        when(catalog.model(99)).thenThrow(new IllegalStateException("当前模型已编辑"));
        try {
            assertTrue(service.authorize(u, c).allowed());
            assertEquals(340L, calls.find(c.id()).orElseThrow().reservedPointMicro());
            assertEquals(100, calls.find(c.id()).orElseThrow().contextWindow());
            record(u, c, "settled", 1, tokens);
        } finally { doReturn(SdkBillingPolicyTest.model()).when(catalog).model(99); }
    }

    @Test
    void legacyUnitWithoutTrustedRouteSnapshotCannotStartNewRequests() {
        var u = unit(500); var c = charge(u, "a");
        sql("UPDATE agent_unit SET billing_model_code = NULL WHERE unit_id = '" + u.unitId() + "'");
        assertThrows(BusinessException.class, () -> service.authorize(u, c));
        record(u, c, "void", 1, null);
        assertEquals("VOID", calls.find(c.id()).orElseThrow().status());
    }

    @Test
    void staleUnitRetainsPendingChargeAndAcceptsRecoveredTerminalResult() {
        var u = unit(500); var c = charge(u, "a"); assertTrue(service.authorize(u, c).allowed());
        sql("UPDATE agent_unit SET created_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE unit_id = '" + u.unitId() + "'");
        sql("UPDATE business_task SET updated_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE id=" + u.taskId());
        var handler = mock(CompletionHandler.class); when(handler.supports("CHAT")).thenReturn(true);
        var units = units(handler); units.markStaleUnits();
        assertEquals("UNKNOWN", tasks.find(u.taskId()).orElseThrow().status());
        assertEquals("RECONCILING", billing.authorization(u.taskId()).status());
        record(u, c, "settled", 1, tokens);
        units.complete(u, new UnitResult(u.unitId(), "completed", "恢复后的结果", null, "run", false));
        assertEquals("COMPLETED", tasks.unit(u.unitId()).orElseThrow().status());
        assertEquals("SETTLED", billing.authorization(u.taskId()).status());
        verify(handler).complete(any(), any(), any());
    }

    @Test void longPlanIsNotDeclaredStaleWhileWithinItsBoundedRuntimeAndDeliveryWindow() {
        var u = unit(500);
        tasks.insertStep(new com.vimix.common.web.GeneratedId(),u.taskId(),1,"PLAN_SAVE",null,null);
        sql("UPDATE business_task SET created_at = UTC_TIMESTAMP(3) - INTERVAL 2 HOUR, updated_at = UTC_TIMESTAMP(3) - INTERVAL 2 HOUR WHERE id="+u.taskId());
        sql("UPDATE agent_unit SET created_at = UTC_TIMESTAMP(3) - INTERVAL 30 MINUTE WHERE unit_id='"+u.unitId()+"'");
        units(mock(CompletionHandler.class)).markStaleUnits();
        assertEquals("RUNNING",tasks.find(u.taskId()).orElseThrow().status());
        assertEquals("RUNNING",tasks.unit(u.unitId()).orElseThrow().status());
        assertEquals("RESERVED",billing.authorization(u.taskId()).status());
    }

    @Test void heartbeatKeepsAnOldButActiveUnitAndItsOriginalBudgetAliveWithoutReplacingProgress() {
        var u=unit(500);
        sql("UPDATE agent_unit SET created_at=UTC_TIMESTAMP(3)-INTERVAL 1 HOUR, progress_text='正在保存本批分镜…' WHERE unit_id='"+u.unitId()+"'");
        sql("UPDATE business_task SET sdk_unit_id='"+u.unitId()+"',updated_at=UTC_TIMESTAMP(3)-INTERVAL 1 HOUR WHERE id="+u.taskId());
        var units=units(mock(CompletionHandler.class));
        units.heartbeat(u);units.markStaleUnits();
        assertEquals("RUNNING",tasks.find(u.taskId()).orElseThrow().status());
        assertEquals("RUNNING",tasks.unit(u.unitId()).orElseThrow().status());
        assertEquals("正在保存本批分镜…",tasks.unit(u.unitId()).orElseThrow().progressText());
        assertEquals("RESERVED",billing.authorization(u.taskId()).status());
    }

    @Test void ordinaryChatStillBecomesStaleAfterTwentyMinutesAndPlanEventuallyExpires() {
        var ordinary=unit(500);var plan=unit(500);
        tasks.insertStep(new com.vimix.common.web.GeneratedId(),plan.taskId(),1,"PLAN_SAVE",null,null);
        sql("UPDATE agent_unit SET created_at = UTC_TIMESTAMP(3) - INTERVAL 30 MINUTE WHERE unit_id='"+ordinary.unitId()+"'");
        sql("UPDATE agent_unit SET created_at = UTC_TIMESTAMP(3) - INTERVAL 51 MINUTE WHERE unit_id='"+plan.unitId()+"'");
        sql("UPDATE business_task SET updated_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE id IN ("+ordinary.taskId()+","+plan.taskId()+")");
        units(mock(CompletionHandler.class)).markStaleUnits();
        assertEquals("UNKNOWN",tasks.find(ordinary.taskId()).orElseThrow().status());
        assertEquals("UNKNOWN",tasks.find(plan.taskId()).orElseThrow().status());
        assertEquals("UNIT_STALE",tasks.find(plan.taskId()).orElseThrow().errorCode());
    }
}
