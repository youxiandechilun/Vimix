package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.common.web.BusinessException;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.workbench.mapper.AutomaticVideoRepairMapper.*;
import com.vimix.workbench.model.WorkbenchRows.*;
import com.vimix.workbench.service.GenerationPlanner.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** A narrowed authorization preserves the same reviewer and original total, without inventing usage. */
class AutomaticRepairAdaptiveBudgetTest {
    GenerationAutoRepairEligibilityTest f;AutomaticRepairService service;
    final AtomicReference<Root> root=new AtomicReference<>();final AtomicReference<Attempt> attempt=new AtomicReference<>();
    final GenerationPlanner planner=mock(GenerationPlanner.class);final ChatService chat=mock(ChatService.class);final GenerationService generation=mock(GenerationService.class);
    final TransactionTemplate tx=mock(TransactionTemplate.class);PlanService.PlanDetail detail;
    @SuppressWarnings("unchecked") @BeforeEach void fixture(){
        f=new GenerationAutoRepairEligibilityTest();f.fixture();
        f.auths.clear();f.auths.add(f.auth(449,10,5,400_000,200_000,"GENERATION"));f.auths.add(f.auth(450,11,6,4_200_000,1_400_000,"GENERATION"));
        for(long id=451;id<=453;id++)f.auths.add(f.auth(id,9,4,2_000_000,id==451?36_362:0,"VIDEO_REVIEW"));
        var captured=f.captured("NEEDS_CONFIRMATION",0);root.set(new Root(captured.rootTaskId(),captured.userId(),captured.projectId(),captured.rootPlanId(),captured.stage(),10_600_000,1_636_362,"NEEDS_CONFIRMATION",captured.canvasRevision(),captured.audioFingerprint(),captured.modelsJson(),captured.textModelId(),captured.textPriceVersionId(),captured.reasoningEffort(),0,"原固定验收授权不够",f.now,f.now));
        var chats=mock(ObjectProvider.class);when(chats.getObject()).thenReturn(chat);var generations=mock(ObjectProvider.class);when(generations.getObject()).thenReturn(generation);
        service=new AutomaticRepairService(f.repairs,f.tasks,f.projects,f.plans,planner,f.billing,f.inputs,f.quality,f.automatic,f.canvas,f.models,f.sourceAudio,chats,generations,tx,f.json,java.time.Clock.fixed(f.now,java.time.ZoneOffset.UTC));
        when(f.repairs.find(100)).thenAnswer(c->Optional.of(root.get()));when(f.repairs.lock(100)).thenAnswer(c->Optional.of(root.get()));
        when(f.repairs.attempt(eq(100L),anyInt())).thenAnswer(c->Optional.ofNullable(attempt.get()).filter(a->a.attemptNo()==c.getArgument(1,Integer.class)));
        when(f.repairs.byCorrectedPlan(41)).thenAnswer(c->Optional.ofNullable(attempt.get()).filter(a->Objects.equals(a.correctedPlanId(),41L)));
        var project=mock(ProjectRow.class);when(project.userId()).thenReturn(7L);when(f.projects.lock(3)).thenReturn(Optional.of(project));
        doAnswer(c->{c.getArgument(0,Consumer.class).accept(mock(TransactionStatus.class));return null;}).when(tx).executeWithoutResult(any());
        when(f.repairs.updateRoot(anyLong(),anyString(),anyLong(),anyInt(),any(),any())).thenAnswer(c->{var r=root.get();root.set(new Root(r.rootTaskId(),r.userId(),r.projectId(),r.rootPlanId(),r.stage(),r.maxMicro(),c.getArgument(2),c.getArgument(1),r.canvasRevision(),r.audioFingerprint(),r.modelsJson(),r.textModelId(),r.textPriceVersionId(),r.reasoningEffort(),c.getArgument(3),c.getArgument(4),r.createdAt(),f.now));return 1;});
        when(f.repairs.insertAttempt(any())).thenAnswer(c->{attempt.set(c.getArgument(0));return 1;});
        when(f.repairs.updateAttemptContext(anyLong(),anyInt(),anyString(),any())).thenAnswer(c->{var a=attempt.get();attempt.set(new Attempt(a.rootTaskId(),a.attemptNo(),a.state(),a.planTaskId(),a.correctedPlanId(),a.generationTaskId(),a.composeTaskId(),c.getArgument(2),a.errorMessage(),a.createdAt(),f.now));return 1;});
        when(f.repairs.attachCorrectedPlan(anyLong(),anyInt(),anyLong(),any())).thenAnswer(c->{var a=attempt.get();attempt.set(new Attempt(a.rootTaskId(),a.attemptNo(),a.state(),a.planTaskId(),c.getArgument(2),a.generationTaskId(),a.composeTaskId(),a.contextJson(),a.errorMessage(),a.createdAt(),f.now));return 1;});
        when(f.repairs.updateAttempt(anyLong(),anyInt(),anyString(),any(),any())).thenAnswer(c->{var a=attempt.get();if(a!=null)attempt.set(new Attempt(a.rootTaskId(),a.attemptNo(),c.getArgument(2),a.planTaskId(),a.correctedPlanId(),a.generationTaskId(),a.composeTaskId(),a.contextJson(),c.getArgument(3),a.createdAt(),f.now));return 1;});
        detail=f.corrected("9:16",Map.of(),Map.of());when(f.plans.detail(7,41)).thenReturn(detail);
        when(planner.quote(eq(7L),eq(detail),eq(detail.shots()),eq(10L),eq(11L),eq("SMART"),anyMap())).thenAnswer(c->quote(attempt.get()!=null&&attempt.get().correctedPlanId()!=null?f.json.readTree(attempt.get().contextJson()).path("reviewUnitBudgetMicro").asLong():2_000_000));
    }
    void state(String state,int n){var r=root.get();root.set(new Root(r.rootTaskId(),r.userId(),r.projectId(),r.rootPlanId(),r.stage(),r.maxMicro(),r.spentMicro(),state,r.canvasRevision(),r.audioFingerprint(),r.modelsJson(),r.textModelId(),r.textPriceVersionId(),r.reasoningEffort(),n,null,r.createdAt(),f.now));}
    Quote quote(long cap){var lines=List.of(new QuoteLine("IMAGE",10,"Image",5,200000,2,400000,false,"EXPLICIT"),new QuoteLine("VIDEO",11,"Video",6,1400000,3,4200000,false,"EXPLICIT"));
        var units=detail.shots().stream().map(s->new UnitPlan(s.shotNo(),"VIDEO",s.id(),s.shotNo(),"IMAGE_TO_VIDEO",null,false,"动作",s.durationMs(),List.of(),null)).toList();
        return new Quote(41,lines,4_600_000+3*cap,100_000_000,0,List.of(),units,"SMART",new ReviewQuote(9,"Reviewer",4,cap,3,3*cap,"high","fingerprint-"+cap,false));}
    String context(){return "{\"planningMaxPoints\":1,\"maxShots\":3,\"targetDurationMs\":11600,\"maxShotDurationMs\":6000,\"physicalCutEndsMs\":[8030,11600],\"expectedCanvasRevision\":\"original-canvas\"}";}
    void readyPlan(){state("PLANNING",1);attempt.set(new Attempt(100,1,"PLANNING",140L,null,null,null,context(),null,f.now,f.now));
        when(f.tasks.find(140)).thenReturn(Optional.of(f.task(140,7,"CHAT","SUCCEEDED",null,20L,40L)));when(f.repairs.savedPlanTask(7,140)).thenReturn(41L);
        f.auths.add(f.auth(600,20,40,1_000_000,50_000,"CHAT"));}

    @Test void aClosedBudgetPauseCanResumeTheSameRootWithoutResettingItsOriginalMaximumOrSpend(){
        var eligibility=service.eligibility(7,100);assertTrue(eligibility.eligible(),eligibility.reason());assertEquals(10_600_000,eligibility.maxMicro());assertEquals(1_636_362,eligibility.spentMicro());assertTrue(service.get(7,100).canStart());
        assertThrows(BusinessException.class,()->service.start(7,100,new AutomaticRepairService.StartRequest(12_000_000L)));
        var result=service.start(7,100,new AutomaticRepairService.StartRequest(10_600_000L));assertEquals("WATCHING",result.state());assertEquals(10_600_000,result.maxMicro());assertEquals(1_636_362,result.spentMicro());assertEquals(0,root.get().attemptNo());
        verify(f.repairs,never()).insert(any());verify(f.repairs,never()).insertAttempt(any());verifyNoInteractions(chat,generation);
    }
    @Test void watchReservesAtLeastOneReviewCallPerVideoAndOnlyOnePointForPlanningWhenTight(){
        state("WATCHING",0);service.advance(100);assertEquals("PLANNING",root.get().state());assertEquals(1,root.get().attemptNo());
        var context=f.json.readTree(attempt.get().contextJson());assertEquals(1,context.path("planningMaxPoints").asLong());assertEquals(1_000_000,context.path("reviewMinimumUnitBudgetMicro").asLong());
        assertEquals(2_000_000,context.path("originalReviewUnitBudgetMicro").asLong());assertEquals(10_600_000,root.get().maxMicro());
        service.advance(100);verify(chat).sendAutomaticRepair(eq(7L),eq(3L),eq(100L),eq(1),argThat(r->r.maxPoints()==1));verifyNoInteractions(generation);
    }
    @Test void settledPlanningCostAndNormalMediaQuoteFreezeAFittingReviewCapBeforeNormalConfirmation(){
        readyPlan();service.advance(100);assertEquals("SUBMITTING",root.get().state());assertEquals(41,attempt.get().correctedPlanId());
        var frozen=f.json.readTree(attempt.get().contextJson());long cap=(10_600_000L-1_686_362L-4_600_000L)/3;
        assertEquals(cap,frozen.path("reviewUnitBudgetMicro").asLong());assertTrue(cap>=1_000_000&&cap<2_000_000);assertEquals(4_600_000,frozen.path("reviewMediaBaseMicro").asLong());
        assertEquals(1_686_362,root.get().spentMicro());assertEquals(10_600_000,root.get().maxMicro());assertEquals(1,root.get().attemptNo());
        service.advance(100);verify(generation).confirm(eq(7L),eq(41L),argThat(r->r.expectedReview().unitBudgetMicro()==cap&&r.expectedReview().modelId()==9&&r.expectedReview().priceVersionId()==4&&r.expectedReview().reasoningEffort().equals("high")&&r.expectedTotalMicro()==4_600_000+3*cap&&r.idempotencyKey().equals("repair-100-1")));
        assertTrue(root.get().spentMicro()+4_600_000+3*cap<=root.get().maxMicro());verifyNoInteractions(chat);
    }
    @Test void belowOnePointPerReviewCannotAttachOrGenerateAndNeverExpandsTheCap(){
        readyPlan();var r=root.get();root.set(new Root(r.rootTaskId(),r.userId(),r.projectId(),r.rootPlanId(),r.stage(),9_000_000,root.get().spentMicro(),r.state(),r.canvasRevision(),r.audioFingerprint(),r.modelsJson(),r.textModelId(),r.textPriceVersionId(),r.reasoningEffort(),r.attemptNo(),null,f.now,f.now));
        f.auths.add(f.auth(601,20,40,2_000_000,2_000_000,"CHAT"));service.advance(100);assertEquals("NEEDS_CONFIRMATION",root.get().state());assertNull(attempt.get().correctedPlanId());assertEquals(9_000_000,root.get().maxMicro());
        verify(f.repairs,never()).attachCorrectedPlan(anyLong(),anyInt(),anyLong(),any());verifyNoInteractions(chat,generation);
    }
    @Test void unresolvedPriorPlanningAndChangedScopeCannotResumeAndTwoAttemptsRemainAbsolute(){
        state("NEEDS_CONFIRMATION",1);attempt.set(new Attempt(100,1,"NEEDS_CONFIRMATION",129L,null,null,null,context(),null,f.now,f.now));when(f.tasks.find(129)).thenReturn(Optional.of(f.task(129,7,"CHAT","FAILED",null,20L,40L)));
        when(f.repairs.unsafeSdk(449)).thenReturn(1L);assertFalse(service.get(7,100).canStart());assertThrows(BusinessException.class,()->service.start(7,100,new AutomaticRepairService.StartRequest(10_600_000L)));
        when(f.repairs.unsafeSdk(449)).thenReturn(0L);when(f.tasks.find(129)).thenReturn(Optional.of(f.task(129,7,"CHAT","UNKNOWN",null,20L,40L)));assertFalse(service.get(7,100).canStart());
        when(f.tasks.find(129)).thenReturn(Optional.of(f.task(129,7,"CHAT","FAILED",null,20L,40L)));when(f.canvas.inputRevision(7,3)).thenReturn("edited");assertFalse(service.get(7,100).canStart());
        when(f.canvas.inputRevision(7,3)).thenReturn("original-input");state("NEEDS_CONFIRMATION",2);assertFalse(service.get(7,100).canStart());verify(f.repairs,never()).updateRoot(anyLong(),anyString(),anyLong(),anyInt(),any(),any());verifyNoInteractions(chat,generation);
    }
    @Test void aLoweredQuoteMustStillExactlyMatchTheFrozenAttemptCap(){
        readyPlan();service.advance(100);var expected=quote(f.json.readTree(attempt.get().contextJson()).path("reviewUnitBudgetMicro").asLong());assertDoesNotThrow(()->service.guardRework(7,detail.plan(),expected));
        assertThrows(BusinessException.class,()->service.guardRework(7,detail.plan(),quote(1_000_000)));assertThrows(BusinessException.class,()->service.guardRework(7,detail.plan(),quote(999_999)));
    }
}
