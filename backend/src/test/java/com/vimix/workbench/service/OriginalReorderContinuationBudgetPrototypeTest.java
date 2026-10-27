package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.credit.model.CreditModels.AllocationRow;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.UsageNormalizer;
import com.vimix.workbench.service.OriginalReorderContinuationBudgetPrototype.Parent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class OriginalReorderContinuationBudgetPrototypeTest {
    private static final long CAP = 50_000_000;
    private Parent parent(long settled) { return parent(settled, settled == 0 ? "RELEASED" : "SETTLED"); }
    private Parent parent(long settled, String status) {
        var auth = new AuthorizationRow(80,7,"studio:4:first_request","STUDIO",4L,null,null,10,20,CAP,0,0,
                status,settled,0,BigDecimal.valueOf(settled,6),false,Instant.EPOCH);
        return new Parent(42,7,4,"SUCCEEDED",1,null,true,auth,List.of(new AllocationRow(1,80,9,CAP,settled,CAP-settled)));
    }
    private Parent change(Parent p, String taskStatus, int attempt, Long parentTaskId, boolean reply, List<AllocationRow> allocations) {
        return new Parent(p.taskId(),p.userId(),p.projectId(),taskStatus,attempt,parentTaskId,reply,p.authorization(),allocations);
    }
    @Test void fractionalRemainderRemainsExactInMicroPointsRatherThanRoundingToWholePoints() {
        var budget=OriginalReorderContinuationBudgetPrototype.derive(parent(1_234_567));
        assertEquals(48_765_433,budget.remainingMicro());assertEquals(CAP,budget.firstSettledMicro()+budget.remainingMicro());
        long roundedUpPoints=(budget.remainingMicro()+999_999)/1_000_000;
        assertTrue(budget.firstSettledMicro()+roundedUpPoints*1_000_000>CAP,"Rounding a child cap to 49 points breaks the total");
    }
    @Test void finalLedgerCeilingMustBeDeductedInsteadOfExactTokenEstimateOrRoundedPointDisplay() {
        long actual=UsageNormalizer.toMicroCeil(new BigDecimal("49.9999991"));
        assertEquals(CAP,actual);assertEquals(0,OriginalReorderContinuationBudgetPrototype.derive(parent(actual)).remainingMicro());
        long unsafeFloor=new BigDecimal("49.9999991").movePointRight(6).longValue();
        assertEquals(1,CAP-unsafeFloor,"Even one invented micro point could exceed the original cap");
    }
    @Test void zeroCostClosedFirstPhaseMayRetainTheWholeCapButUnknownAndReconcilingNeverDo() {
        assertEquals(CAP,OriginalReorderContinuationBudgetPrototype.derive(parent(0)).remainingMicro());
        for(String status:List.of("RESERVED","RUNNING","RECONCILING","AWAITING_USAGE","PARTIALLY_SETTLED"))
            assertThrows(IllegalArgumentException.class,()->OriginalReorderContinuationBudgetPrototype.derive(parent(1_234_567,status)),status);
        var p=parent(0);
        for(String status:List.of("UNKNOWN","RUNNING","FAILED","CANCELLED","CANCEL_REQUESTED"))
            assertThrows(IllegalArgumentException.class,()->OriginalReorderContinuationBudgetPrototype.derive(change(p,status,1,null,true,p.allocations())),status);
    }
    @Test void aClosedStatusAloneIsInsufficientWithoutCompleteConsistentReleaseEvidence() {
        var p=parent(1_234_567);
        for(var allocations:List.of(List.<AllocationRow>of(),List.of(new AllocationRow(1,80,9,CAP,1_234_567,0)),
                List.of(new AllocationRow(1,80,9,CAP,1_234_566,CAP-1_234_566)),
                List.of(new AllocationRow(1,81,9,CAP,1_234_567,CAP-1_234_567)),List.of(p.allocations().getFirst(),p.allocations().getFirst())))
            assertThrows(IllegalArgumentException.class,()->OriginalReorderContinuationBudgetPrototype.derive(change(p,"SUCCEEDED",1,null,true,allocations)));
    }
    @Test void budgetIsIndependentOfBatchSplitAndCannotBeReappliedToASecondPhaseOrMissingReply() {
        var p=parent(1_234_567);
        var split=List.of(new AllocationRow(1,80,9,1_000_000,1_000_000,0),new AllocationRow(2,80,10,49_000_000,234_567,48_765_433));
        assertEquals(OriginalReorderContinuationBudgetPrototype.derive(p),OriginalReorderContinuationBudgetPrototype.derive(change(p,"SUCCEEDED",1,null,true,split)));
        assertThrows(IllegalArgumentException.class,()->OriginalReorderContinuationBudgetPrototype.derive(change(p,"SUCCEEDED",2,42L,true,p.allocations())));
        assertThrows(IllegalArgumentException.class,()->OriginalReorderContinuationBudgetPrototype.derive(change(p,"SUCCEEDED",1,null,false,p.allocations())));
    }
    @Test void serverDerivedRetryIdentityDoesNotDependOnClientBodyOrRemainingAmount() {
        var first=OriginalReorderContinuationBudgetPrototype.derive(parent(1));
        var other=OriginalReorderContinuationBudgetPrototype.derive(parent(49_999_999));
        assertEquals(first.clientRequestId(),other.clientRequestId());assertEquals("original_reorder_2_42",first.clientRequestId());
        assertEquals("studio:4:original_reorder_2_42",first.authorizationKey());
        assertTrue(first.clientRequestId().matches("[A-Za-z0-9_-]{8,64}"));
    }
    @Test void calibrationContinuationIdentityCannotBorrowTheReorderNamespace() {
        assertEquals("original_reorder_2_42",OriginalReorderContinuationBudgetPolicy.requestKey(42));
        assertEquals("original_reorder_2_42",OriginalReorderContinuationBudgetPolicy.requestKey("ORIGINAL_STORYBOARD_REORDER",42));
        assertEquals("original_calibration_2_42",OriginalReorderContinuationBudgetPolicy.requestKey("ORIGINAL_STORYBOARD_CALIBRATION",42));
        assertTrue(OriginalReorderContinuationBudgetPolicy.reservedKey("original_reorder_2_42"));
        assertTrue(OriginalReorderContinuationBudgetPolicy.reservedKey("original_calibration_2_42"));
        assertFalse(OriginalReorderContinuationBudgetPolicy.reservedKey("fresh_calibration_42"));
        assertThrows(RuntimeException.class,()->OriginalReorderContinuationBudgetPolicy.requestKey("ORIGINAL_ASSETS",42));
        assertThrows(RuntimeException.class,()->OriginalReorderContinuationBudgetPolicy.requestKey("ORIGINAL_STORYBOARD_CALIBRATION",0));
    }
    @Test void everyPossibleSecondSettlementWithinItsCapKeepsBothAuthorizationsWithinTheOriginalBudget() {
        var random=new Random(219);
        for(int i=0;i<10000;i++) {
            long first=random.nextLong(CAP+1),remaining=OriginalReorderContinuationBudgetPrototype.derive(parent(first)).remainingMicro();
            long second=random.nextLong(remaining+1);
            assertTrue(first+second<=CAP);assertEquals(CAP,first+remaining);
        }
    }
}
