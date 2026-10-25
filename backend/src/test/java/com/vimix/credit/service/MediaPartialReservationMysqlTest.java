package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.credit.model.CreditModels.AuthorizationRow;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.transaction.support.TransactionTemplate;

/** 真实私有 MySQL：逐单位释放、当前读、并发结算与授权终态保护；不访问供应商。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MediaPartialReservationMysqlTest extends SdkBillingMysqlFixture {
    private static final long PRICE = 30_000_000L;
    private static final long MODEL = 399;

    @BeforeAll
    void mediaModel() {
        sql("INSERT INTO model_config(id,code,display_name,kind,protocol,provider,model_id,created_at,updated_at)"
                + " VALUES (399,'private-partial-media','私库视频','VIDEO','local-test','test','test',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
    }

    @Test
    void failuresReleaseImmediatelyWhileUnrecordedQueuedUnitsKeepTheirBudget() {
        var auth = authorization(3);
        record(auth, "first", "FAILED");
        billing.releaseConfirmedMediaFailures(auth.id());
        assertReserved(auth, PRICE * 2);
        assertEquals("RESERVED", billing.authorization(auth.id()).status());
        assertEquals(1, billing.mediaUnits(auth.id()).size());
        billing.releaseConfirmedMediaFailures(auth.id());
        assertEquals(PRICE, released(auth));

        record(auth, "second", "UNKNOWN"); record(auth, "third", "UNKNOWN");
        assertEquals("RECONCILING", billing.finalizeAuthorization(auth.id()).status());
        assertReserved(auth, PRICE * 2);
        assertTrue(billing.waiveMediaUnit(auth.id(), key(auth, "second"), null));
        assertFalse(billing.waiveMediaUnit(auth.id(), key(auth, "second"), null));
        assertReserved(auth, PRICE);
        assertEquals(List.of("FAILED", "WAIVED", "UNKNOWN"), billing.mediaUnits(auth.id()).stream().map(u -> u.status()).toList());
        assertEquals(PRICE * 2, released(auth));

        record(auth, "third", "DELIVERED"); record(auth, "third", "DELIVERED");
        assertEquals("SETTLED", billing.finalizeAuthorization(auth.id()).status());
        assertEquals(PRICE, billing.authorization(auth.id()).settledMediaMicro());
        assertReserved(auth, 0);
        assertEquals(1_000_000_000L - PRICE, credits.account(auth.userId()).orElseThrow().balanceMicro());
        assertEquals(2, releaseCount(auth));
        assertEquals(2, scalar("SELECT COUNT(DISTINCT event_key) FROM credit_ledger WHERE authorization_id="
                + auth.id() + " AND entry_type='RELEASE'"));
        assertEquals(1, scalar("SELECT COUNT(*) FROM credit_ledger WHERE authorization_id=" + auth.id() + " AND entry_type='SETTLE'"));
    }

    @Test
    void finalizingPartiallyUnknownMediaKeepsOnlyUnknownUnitReservation() {
        var auth = authorization(3);
        record(auth, "failed", "FAILED"); record(auth, "delivered", "DELIVERED"); record(auth, "unknown", "UNKNOWN");
        assertEquals("RECONCILING", billing.finalizeAuthorization(auth.id()).status());
        assertReserved(auth, PRICE);
        assertEquals(PRICE, released(auth));
        var before = credits.account(auth.userId()).orElseThrow();
        billing.finalizeAuthorization(auth.id());
        assertEquals(before, credits.account(auth.userId()).orElseThrow());
        assertTrue(billing.waiveMediaUnit(auth.id(), key(auth, "unknown"), null));
        assertEquals("SETTLED", billing.finalizeAuthorization(auth.id()).status());
        assertReserved(auth, 0); assertEquals(PRICE * 2, released(auth));
        assertEquals(PRICE, billing.authorization(auth.id()).settledMediaMicro());
    }

    @Test
    void closedAuthorizationRejectsBothNewAndExistingLateMediaWithoutLedgerChanges() {
        for (boolean delivered : List.of(false, true)) {
            var auth = authorization(1);
            record(auth, "original", delivered ? "DELIVERED" : "FAILED");
            assertEquals(delivered ? "SETTLED" : "RELEASED", billing.finalizeAuthorization(auth.id()).status());
            var beforeAuth = billing.authorization(auth.id());
            var beforeAccount = credits.account(auth.userId()).orElseThrow();
            var beforeUnits = billing.mediaUnits(auth.id());
            long beforeLedger = credits.ledgerCount(auth.userId(), null);
            record(auth, "late-new-unknown", "UNKNOWN"); record(auth, "late-new-delivered", "DELIVERED");
            record(auth, "original", "DELIVERED"); record(auth, "original", "UNKNOWN");
            assertFalse(billing.waiveMediaUnit(auth.id(), key(auth, "late-waive"), null));
            billing.releaseConfirmedMediaFailures(auth.id()); billing.finalizeAuthorization(auth.id());
            assertEquals(beforeAuth, billing.authorization(auth.id()));
            assertEquals(beforeAccount, credits.account(auth.userId()).orElseThrow());
            assertEquals(beforeUnits, billing.mediaUnits(auth.id()));
            assertEquals(beforeLedger, credits.ledgerCount(auth.userId(), null));
        }
    }

    @Test
    void singleUnitWaiverDoesNotWaiveOrReleaseMissingTextUsage() {
        var auth = authorization(2);
        calls.placeholder(auth.id(), "mixed-pending-text", "private-partial-media", "openai-completions", MODEL, Instant.now());
        record(auth, "first", "UNKNOWN"); record(auth, "second", "FAILED");
        billing.releaseConfirmedMediaFailures(auth.id());
        assertReserved(auth, PRICE * 2);
        billing.finalizeAuthorization(auth.id());
        assertTrue(billing.waiveMediaUnit(auth.id(), key(auth, "first"), null));
        assertEquals("MISSING", billing.usages(auth.id()).getFirst().integrity());
        assertEquals("RECONCILING", billing.finalizeAuthorization(auth.id()).status());
        assertReserved(auth, PRICE * 2); assertEquals(0, released(auth));
    }

    @Test
    void oldRepeatableReadSnapshotCannotHideOtherTransactionMediaResults() throws Exception {
        var auth = authorization(2);
        var snapshot = new CountDownLatch(1); var committed = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var waiting = pool.submit(() -> new TransactionTemplate(manager).executeWithoutResult(ignored -> {
                assertTrue(billing.mediaUnits(auth.id()).isEmpty());
                snapshot.countDown(); await(committed);
                billing.releaseConfirmedMediaFailures(auth.id());
                assertEquals("RECONCILING", billing.finalizeAuthorization(auth.id()).status());
            }));
            try {
                assertTrue(snapshot.await(5, TimeUnit.SECONDS));
                record(auth, "failed", "FAILED"); record(auth, "unknown", "UNKNOWN");
            } finally { committed.countDown(); }
            waiting.get(10, TimeUnit.SECONDS);
        }
        assertReserved(auth, PRICE); assertEquals(PRICE, released(auth));
        record(auth, "unknown", "DELIVERED");
        assertEquals("SETTLED", billing.finalizeAuthorization(auth.id()).status());
        assertEquals(PRICE, billing.authorization(auth.id()).settledMediaMicro());
    }

    @Test
    void concurrentWaiverAndDeliveryChargeAtMostOnceAndKeepTheWinningResult() throws Exception {
        var auth = authorization(1); record(auth, "race", "UNKNOWN");
        billing.finalizeAuthorization(auth.id());
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var waive = pool.submit(() -> { await(start); return billing.waiveMediaUnit(auth.id(), key(auth, "race"), null); });
            var deliver = pool.submit(() -> { await(start); record(auth, "race", "DELIVERED"); });
            start.countDown();
            boolean waived = waive.get(10, TimeUnit.SECONDS); deliver.get(10, TimeUnit.SECONDS);
            assertEquals(waived ? "RELEASED" : "SETTLED", billing.finalizeAuthorization(auth.id()).status());
            assertEquals(waived ? "WAIVED" : "DELIVERED", billing.mediaUnits(auth.id()).getFirst().status());
            assertEquals(waived ? 0 : PRICE, billing.authorization(auth.id()).settledMicro());
            assertEquals(waived ? PRICE : 0, released(auth));
            assertEquals(waived ? 0 : 1, scalar("SELECT COUNT(*) FROM credit_ledger WHERE authorization_id="
                    + auth.id() + " AND entry_type='SETTLE'"));
            assertReserved(auth, 0);
        }
    }

    private AuthorizationRow authorization(int units) {
        var owner = unit(0); billing.finalizeAuthorization(owner.taskId());
        sql("UPDATE credit_account SET balance_micro=1000000000 WHERE user_id=" + owner.userId());
        sql("UPDATE credit_batch SET total_micro=1000000000 WHERE user_id=" + owner.userId());
        return billing.authorize(new BillingService.AuthorizationRequest(owner.userId(), "private-media", "GENERATION",
                null, null, null, MODEL, MODEL, PRICE * units, units, PRICE, false));
    }

    private void record(AuthorizationRow auth, String suffix, String status) {
        billing.recordMediaUnit(auth.id(), key(auth, suffix), null, status);
    }

    private static String key(AuthorizationRow auth, String suffix) { return "private:" + auth.id() + ":" + suffix; }
    private void assertReserved(AuthorizationRow auth, long expected) {
        assertEquals(expected, credits.account(auth.userId()).orElseThrow().reservedMicro());
        assertEquals(expected, credits.batches(auth.userId()).getFirst().reservedMicro());
    }
    private long released(AuthorizationRow auth) {
        return scalar("SELECT COALESCE(SUM(amount_micro),0) FROM credit_ledger WHERE authorization_id=" + auth.id() + " AND entry_type='RELEASE'");
    }
    private long releaseCount(AuthorizationRow auth) {
        return scalar("SELECT COUNT(*) FROM credit_ledger WHERE authorization_id=" + auth.id() + " AND entry_type='RELEASE'");
    }
    private static void await(CountDownLatch signal) {
        try { assertTrue(signal.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
    }
}
