package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.common.config.MediaRecoveryProperties;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class StudioImageCompletionTest {
    @Test void failedStudioSettingDoesNotStopOtherQueuedImagesEvenWithIdentityDependencies() {
        var f=new Fixture(true); when(f.inputs.hasDependencies(2)).thenReturn(true);
        f.completion.finish(2,101,"FAILED",null,"CONTENT_REJECTED","one failed");
        assertEquals("FAILED",f.steps.get(101L).status());assertEquals("QUEUED",f.steps.get(102L).status());
        verify(f.billing,times(1)).recordMediaUnit(eq(99L),anyString(),anyLong(),anyString());
    }
    @Test void workbenchImageStillStopsQueuedPhaseOnDefiniteProviderFailure() {
        var f=new Fixture(false);f.completion.finish(2,101,"FAILED",null,"CONTENT_REJECTED","one failed");
        assertEquals("FAILED",f.steps.get(102L).status());assertEquals("MEDIA_NOT_SUBMITTED",f.steps.get(102L).errorCode());
        verify(f.billing).recordMediaUnit(99,"task:2:step:2",102L,"FAILED");
    }
    @Test void expiredStudioImageReleasesItsUnitWithoutCancellingIndependentQueuedItems() {
        var f=new Fixture(true);when(f.billing.waiveMediaUnit(99,"task:2:step:1",101L)).thenReturn(true);
        assertTrue(f.completion.expire(2,101)); assertEquals("QUEUED",f.steps.get(102L).status());
        verify(f.billing).waiveMediaUnit(99,"task:2:step:1",101L);
    }
    @Test void retryClaimIsOneTimeAndPreservesTheOriginalDeadlineAndReservation() {
        var f=new Fixture(true);
        var now=Instant.parse("2026-10-27T00:00:00Z");
        var started=now.minusSeconds(25);
        f.steps.put(101L,new StepRow(101,2,1,"IMAGE",21L,"RUNNING","model:66",null,null,null,started,null));

        assertTrue(f.completion.claimUnsubmittedRetry(2,101));
        assertFalse(f.completion.claimUnsubmittedRetry(2,101));

        assertEquals("RUNNING",f.steps.get(101L).status());
        assertEquals(started,f.steps.get(101L).startedAt());
        verify(f.billing,never()).recordMediaUnit(anyLong(),anyString(),anyLong(),anyString());
        verify(f.billing,never()).waiveMediaUnit(anyLong(),anyString(),anyLong());
    }
    @Test void retryClaimRejectsExpiredAcceptedAndUnknownSteps() {
        var f=new Fixture(true);
        var started=Instant.parse("2026-10-27T00:00:00Z").minusSeconds(1);

        assertFalse(f.completion.claimUnsubmittedRetry(2,101)); // original fixture is past its deadline
        f.steps.put(101L,new StepRow(101,2,1,"IMAGE",21L,"RUNNING","model:66","provider-original",null,null,started,null));
        assertFalse(f.completion.claimUnsubmittedRetry(2,101));
        f.steps.put(101L,new StepRow(101,2,1,"IMAGE",21L,"UNKNOWN","model:66",null,null,null,started,null));
        assertFalse(f.completion.claimUnsubmittedRetry(2,101));
        verify(f.tasks,never()).updateStep(anyLong(),anyString(),any(),any(),any(),any());
    }
    @Test void studioVideoAcceptedFailureKeepsOtherQueuedSubmissionsButSubmissionFailureStopsThem() {
        var accepted=new Fixture(true,"VIDEO");
        accepted.completion.finish(2,101,"FAILED","accepted-original","PROVIDER_FAILED","later failure");
        assertEquals("QUEUED",accepted.steps.get(102L).status());
        var rejected=new Fixture(true,"VIDEO");rejected.completion.finish(2,101,"FAILED",null,"PROVIDER_FAILED","submit rejected");
        assertEquals("FAILED",rejected.steps.get(102L).status());assertEquals("MEDIA_NOT_SUBMITTED",rejected.steps.get(102L).errorCode());
    }
    @Test void stoppingStudioVideoSubmissionsReleasesOnlyQueuedUnitsAndBeginCannotSubmitThemAfterStop() {
        var f=new Fixture(true,"VIDEO");var original=f.steps.get(101L);
        f.steps.put(103L,new StepRow(103,2,3,"VIDEO",23L,"UNKNOWN","model:66","unknown-original",null,null,original.startedAt(),null));
        f.completion.stopStudioVideoSubmissions(2);
        assertEquals("RUNNING",f.steps.get(101L).status());assertEquals("UNKNOWN",f.steps.get(103L).status());assertEquals("unknown-original",f.steps.get(103L).providerTaskId());
        assertEquals("FAILED",f.steps.get(102L).status());assertFalse(f.completion.begin(2,102));
        verify(f.billing).recordMediaUnit(99,"task:2:step:2",102L,"FAILED");
        verify(f.billing,never()).recordMediaUnit(eq(99L),anyString(),eq(101L),anyString());verify(f.billing,never()).recordMediaUnit(eq(99L),anyString(),eq(103L),anyString());
    }
    private static final class Fixture {
        final TaskMapper tasks=mock(TaskMapper.class);final BillingService billing=mock(BillingService.class);
        final GenerationInputService inputs=mock(GenerationInputService.class);final Map<Long,StepRow> steps=new LinkedHashMap<>();
        final MediaTaskCompletionService completion;
        Fixture(boolean studio) {this(studio,"IMAGE");}
        Fixture(boolean studio,String kind) {
            Instant now=Instant.parse("2026-10-27T00:00:00Z");var task=mock(TaskRow.class);var auth=mock(AuthorizationRow.class);
            when(task.id()).thenReturn(2L);when(task.status()).thenReturn("RUNNING");when(task.planVersionId()).thenReturn(20L);
            when(task.idempotencyKey()).thenReturn("generate:20:direct-video:original-key");
            when(tasks.find(2)).thenReturn(Optional.of(task));when(tasks.lockTask(2)).thenReturn(Optional.of(task));
            when(auth.id()).thenReturn(99L);when(auth.status()).thenReturn("RESERVED");when(billing.lockAuthorization(99)).thenReturn(auth);
            when(tasks.taskAuthorization(2,kind)).thenReturn(Optional.of(99L));
            steps.put(101L,new StepRow(101,2,1,kind,21L,"RUNNING","model:66",null,null,null,now.minusSeconds(121),null));
            steps.put(102L,new StepRow(102,2,2,kind,22L,"QUEUED","model:66",null,null,null,null,null));
            when(tasks.steps(2)).thenAnswer(call->List.copyOf(steps.values()));when(tasks.lockSteps(2)).thenAnswer(call->List.copyOf(steps.values()));
            when(tasks.updateStep(anyLong(),anyString(),any(),any(),any(),any())).thenAnswer(call->{
                long id=call.getArgument(0);var previous=steps.get(id);
                steps.put(id,new StepRow(id,2,previous.stepNo(),kind,previous.shotId(),call.getArgument(1),"model:66",call.getArgument(2),call.getArgument(3),call.getArgument(4),previous.startedAt(),now));return 1;
            });
            var tx=mock(TransactionTemplate.class);
            doAnswer(call->{Consumer<TransactionStatus> callback=call.getArgument(0);callback.accept(mock(TransactionStatus.class));return null;}).when(tx).executeWithoutResult(any());
            when(tx.execute(any())).thenAnswer(call->{org.springframework.transaction.support.TransactionCallback<?> callback=call.getArgument(0);return callback.doInTransaction(mock(TransactionStatus.class));});
            completion=new MediaTaskCompletionService(tasks,mock(ProjectMapper.class),billing,inputs,mock(AdminAuthService.class),tx,Clock.fixed(now,ZoneOffset.UTC),new MediaRecoveryProperties(1,1));
            var plans=mock(PlanService.class);when(plans.isStudio(20)).thenReturn(studio);ReflectionTestUtils.setField(completion,"studioPlans",plans);
        }
    }
}
