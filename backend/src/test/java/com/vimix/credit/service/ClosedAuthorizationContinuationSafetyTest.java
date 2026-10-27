package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.vimix.common.web.BusinessException;
import com.vimix.credit.mapper.BillingMapper;
import com.vimix.credit.mapper.CreditMapper;
import com.vimix.credit.mapper.SdkBillingMapper;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.model.SdkBillingModels.*;
import com.vimix.credit.service.UsageNormalizer.RawUsage;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Tests the actual existing sealing rules relied on by the proposed continuation budget. */
class ClosedAuthorizationContinuationSafetyTest {
    private static final Instant NOW=Instant.parse("2026-10-27T00:00:00Z");
    private final BillingMapper rows=mock(BillingMapper.class);
    private final CreditMapper credits=mock(CreditMapper.class);
    private final SdkBillingMapper calls=mock(SdkBillingMapper.class);
    private final ModelCatalogService catalog=mock(ModelCatalogService.class);
    private final TaskMapper tasks=mock(TaskMapper.class);
    private final BillingService billing=new BillingService(credits,rows,catalog,calls,Clock.fixed(NOW,ZoneOffset.UTC));
    private final SdkBillingService sdk=new SdkBillingService(rows,calls,billing,catalog,tasks,Clock.fixed(NOW,ZoneOffset.UTC),JsonMapper.builder().build());
    private final AgentUnitRow unit=new AgentUnitRow("unit",7,42,4L,"STUDIO","hash","COMPLETED",null,null,null,null,null,null,null,false,null,NOW,NOW);
    private final Charge charge=new Charge("charge", "user:7", "agent", "4", "session", "run", "route", "text", "model", "openai-responses", 0L);
    private AuthorizationRow closed(String status) {
        long settled="SETTLED".equals(status)?1_234_567:0;
        return new AuthorizationRow(80,7,"studio:4:first_request","STUDIO",4L,null,null,10,20,50_000_000,0,0,status,
                settled,0,BigDecimal.valueOf(settled,6),false,NOW);
    }
    private void setup(AuthorizationRow auth,String callState) {
        var task=mock(TaskRow.class);when(task.userId()).thenReturn(7L);when(task.authorizationId()).thenReturn(80L);
        when(tasks.find(42)).thenReturn(Optional.of(task));when(tasks.lockUnit("unit")).thenReturn(Optional.of(unit));
        when(rows.lock(80)).thenReturn(Optional.of(auth));
        when(calls.find("charge")).thenReturn(Optional.of(new CallRow(charge.id(),unit.unitId(),80,7,charge.account(),
                charge.purpose(),charge.projectId(),charge.sessionId(),charge.runId(),charge.routeId(),charge.kind(),charge.model(),charge.adapter(),
                0,10_000_000,128000,8192,callState,1,null,null,null,null,"{}",null,NOW)));
    }
    @Test void actualFinalizeAndMediaPathsNeverIncreaseAlreadySealedParentSettlement() {
        for(String status:java.util.List.of("SETTLED","RELEASED")) {
            var auth=closed(status);when(rows.lock(80)).thenReturn(Optional.of(auth));
            assertSame(auth,billing.finalizeAuthorization(80));billing.recordMediaUnit(80,"late-media",null,"DELIVERED");
            assertFalse(billing.waiveMediaUnit(80,"late-media",null));billing.releaseConfirmedMediaFailures(80);
        }
        verify(rows,never()).lockUsages(anyLong());verify(rows,never()).updateSettlement(anyLong(),anyString(),anyLong(),anyLong(),any(),any());
        verifyNoInteractions(credits,calls,catalog);
    }
    @Test void administratorCannotReopenSettledOrReleasedUsageToIncreaseParentConsumption() {
        for(String status:java.util.List.of("SETTLED","RELEASED")) {
            when(rows.lock(80)).thenReturn(Optional.of(closed(status)));
            assertThrows(BusinessException.class,()->billing.resolveUsage(80,1,new RawUsage(true,10L,1L,0L,0L)));
            assertThrows(BusinessException.class,()->billing.waivePending(80));
        }
        verify(rows,never()).resolveUsage(any(),any(),any(),any(),any());
        verify(rows,never()).updateSettlement(anyLong(),anyString(),anyLong(),anyLong(),any(),any());verifyNoInteractions(credits,calls,catalog);
    }
    @Test void lateSdkCannotAddChargesOrAuthorizeNewRequestsAfterParentIsSealed() {
        for(String status:java.util.List.of("SETTLED","RELEASED")) {
            setup(closed(status),"UNKNOWN");assertFalse(sdk.authorize(unit,charge).allowed());
            assertThrows(BusinessException.class,()->sdk.record(unit,new RecordRequest(charge,new Outcome("settled",2L,new Tokens(1L,1L,0L,0L),1L,null,null,"reply"))));
        }
        verify(calls,never()).usage(any(),any());verify(calls,never()).insert(any(),any());
        verify(rows,never()).updateSettlement(anyLong(),anyString(),anyLong(),anyLong(),any(),any());verifyNoInteractions(credits,catalog);
    }
    @Test void reconciledAndWaivedSdkEvidenceRemainsFinalEvenWhenLaterUsageClaimsAHigherCost() {
        for(String state:java.util.List.of("RECONCILED","WAIVED")) {
            setup(closed("SETTLED"),state);
            assertDoesNotThrow(()->sdk.record(unit,new RecordRequest(charge,new Outcome("settled",99L,new Tokens(100L,100L,0L,0L),999L,null,null,"late"))));
        }
        verify(calls,never()).usage(any(),any());verify(calls,never()).outcome(anyString(),anyString(),any(),anyString(),any());
        verify(rows,never()).updateSettlement(anyLong(),anyString(),anyLong(),anyLong(),any(),any());verifyNoInteractions(credits,catalog);
    }
}
