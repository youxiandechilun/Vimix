package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.service.AgentHostClient;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class TaskRecoveryServiceTest {
    private final TaskMapper tasks = mock(TaskMapper.class);
    private final AgentHostClient host = mock(AgentHostClient.class);
    private final BillingService billing = mock(BillingService.class);
    private final TaskRecoveryService service = new TaskRecoveryService(tasks, host, billing);

    private TaskRow task(String type, String status, String error, String authStatus) {
        var task = mock(TaskRow.class);
        when(task.id()).thenReturn(31L); when(task.userId()).thenReturn(7L);
        when(task.taskType()).thenReturn(type); when(task.status()).thenReturn(status);
        when(task.errorCode()).thenReturn(error); when(task.sdkUnitId()).thenReturn("unit31");
        when(task.authorizationId()).thenReturn(100L);
        var auth = mock(AuthorizationRow.class); when(auth.status()).thenReturn(authStatus);
        when(billing.authorization(100)).thenReturn(auth);
        when(tasks.find(31)).thenReturn(Optional.of(task));
        return task;
    }

    @Test void receiptRedeliveryUsesOnlyOriginalUnitAndPublishesItsRealTerminalState() {
        task("STUDIO", "UNKNOWN", "UNIT_STALE", "RECONCILING");
        when(host.recovery("unit31", false)).thenReturn(new AgentHostClient.Recovery("unit31", "DELIVERY_PENDING", true, false));
        var before = service.get(7, 31);
        assertTrue(before.canRecover()); assertFalse(before.canRetry()); assertTrue(before.billingPending());
        when(host.recovery("unit31", true)).thenAnswer(ignored -> {
            task("STUDIO", "SUCCEEDED", null, "RECONCILING");
            return new AgentHostClient.Recovery("unit31", "DELIVERED", true, true);
        });
        var recovered = service.recover(7, 31);
        assertEquals("COMPLETED", recovered.state()); assertTrue(recovered.billingPending());
        verify(host).recovery("unit31", true);
        verify(billing, never()).releaseUnused(anyLong());
        verify(billing, never()).finalizeAuthorization(anyLong());
        verify(tasks, never()).updateStatus(anyLong(), anyString(), any(), any(), any());
    }

    @Test void hostUnavailableNeverMeansTheOldRequestWasNotSentOrCanBeResubmitted() {
        task("CHAT", "UNKNOWN", "UNIT_START_UNKNOWN", "RUNNING");
        when(host.recovery("unit31", false)).thenThrow(new BusinessException(ErrorCode.AGENT_UNAVAILABLE));
        var result = service.recover(7, 31);
        assertEquals("VERIFY_REQUIRED", result.state()); assertFalse(result.canRecover()); assertFalse(result.canRetry());
        verify(host, never()).recovery("unit31", true);
        verify(billing, never()).releaseUnused(anyLong());
    }

    @Test void aLiveOriginalExecutionIsNotRestarted() {
        task("ANALYSIS", "RUNNING", null, "RUNNING");
        when(host.recovery("unit31", false)).thenReturn(new AgentHostClient.Recovery("unit31", "RUNNING", false, false));
        var result = service.recover(7, 31);
        assertEquals("RUNNING", result.state()); assertFalse(result.canRecover()); assertFalse(result.canRetry());
        verify(host, never()).recovery("unit31", true);
    }

    @Test void endedStreamFailureCanContinueWithNewAuthorizationWhileOldUnknownUsageRemains() {
        task("CHAT", "FAILED", "PLAN_NOT_SAVED", "RECONCILING");
        var result = service.get(7, 31);
        assertEquals("RETRY_ALLOWED", result.state()); assertTrue(result.canRetry()); assertTrue(result.billingPending());
        assertTrue(result.message().contains("原请求用量仍待核实"));
        verifyNoInteractions(host);
        verify(billing, never()).releaseUnused(anyLong());
    }

    @Test void credentialsAndInputFailuresAreNotAdvertisedAsConnectionRetry() {
        task("ANALYSIS", "FAILED", "UPSTREAM_AUTH_FAILED", "RELEASED");
        var result = service.get(7, 31);
        assertFalse(result.canRetry()); assertFalse(result.canRecover());
        verifyNoInteractions(host);
    }
    @Test void exhaustedBudgetRequiresNewAuthorizationAndRetainsTheOriginalUnknownUsage() {
        task("STUDIO","FAILED","TEXT_BUDGET_EXHAUSTED","RECONCILING");
        var result=service.recover(7,31);
        assertEquals("RETRY_ALLOWED",result.state());assertTrue(result.canRetry());assertTrue(result.billingPending());
        assertFalse(result.canRecover());assertFalse(result.canStopWaiting());
        assertTrue(result.message().contains("调整预算重新授权"));assertTrue(result.message().contains("原请求用量仍待核实"));
        verifyNoInteractions(host);verify(billing,never()).releaseUnused(anyLong());
    }
    @Test void aRejectedStudioCandidateHasAnExplicitNewAuthorizationExitWithoutChangingTheHistoricalTask() {
        task("STUDIO","FAILED","STUDIO_RESULT_INVALID","SETTLED");
        var result=service.recover(7,31);
        assertEquals("RETRY_ALLOWED",result.state());assertTrue(result.canRetry());
        assertFalse(result.canRecover());assertFalse(result.canStopWaiting());assertFalse(result.billingPending());
        assertTrue(result.message().contains("结构或原文校验"));assertTrue(result.message().contains("重新授权重试"));
        verifyNoInteractions(host);
        verify(tasks,never()).updateStatus(anyLong(),anyString(),any(),any(),any());
        verify(billing,never()).releaseUnused(anyLong());verify(billing,never()).finalizeAuthorization(anyLong());
        verify(billing,never()).authorize(any());
    }

    @Test void ownershipAndMediaTasksAreRejectedBeforeHostOrBillingAccess() {
        task("CHAT", "UNKNOWN", "UNIT_STALE", "RESERVED");
        assertThrows(BusinessException.class, () -> service.recover(8, 31));
        task("GENERATE", "UNKNOWN", "RESULT_UNKNOWN", "RECONCILING");
        assertThrows(BusinessException.class, () -> service.recover(7, 31));
        verifyNoInteractions(host); verify(billing, never()).authorization(anyLong());
    }
}
