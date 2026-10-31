package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.workbench.mapper.AutomaticVideoRepairMapper.*;
import com.vimix.workbench.mapper.AutomaticVideoMapper;
import com.vimix.workbench.model.WorkbenchRows.*;
import com.vimix.workbench.service.GenerationPlanner.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** Restarts reconstruct the scheduler from persisted rows, never from in-memory task assumptions. */
class GenerationAutoRepairSchedulerTest {
    GenerationAutoRepairEligibilityTest f;final AtomicReference<Root> root=new AtomicReference<>();final AtomicReference<Attempt> attempt=new AtomicReference<>();
    final ChatService chat=mock(ChatService.class);final GenerationService generation=mock(GenerationService.class);
    final GenerationPlanner planner=mock(GenerationPlanner.class);final TransactionTemplate tx=mock(TransactionTemplate.class);
    ObjectProvider<ChatService> chats;ObjectProvider<GenerationService> generations;AutomaticRepairService service;
    @SuppressWarnings("unchecked") @BeforeEach void fixture(){
        f=new GenerationAutoRepairEligibilityTest();f.fixture();chats=mock(ObjectProvider.class);generations=mock(ObjectProvider.class);when(chats.getObject()).thenReturn(chat);when(generations.getObject()).thenReturn(generation);
        restart();root.set(f.captured("PLANNING",1));when(f.repairs.find(100)).thenAnswer(c->Optional.ofNullable(root.get()));when(f.repairs.lock(100)).thenAnswer(c->Optional.ofNullable(root.get()));
        when(f.repairs.attempt(eq(100L),anyInt())).thenAnswer(c->Optional.ofNullable(attempt.get()).filter(a->a.attemptNo()==c.getArgument(1,Integer.class)));
        var project=mock(ProjectRow.class);when(project.userId()).thenReturn(7L);when(f.projects.lock(3)).thenReturn(Optional.of(project));
        doAnswer(c->{c.getArgument(0,Consumer.class).accept(mock(TransactionStatus.class));return null;}).when(tx).executeWithoutResult(any());
        when(f.repairs.updateRoot(anyLong(),anyString(),anyLong(),anyInt(),any(),any())).thenAnswer(c->{var r=root.get();root.set(new Root(r.rootTaskId(),r.userId(),r.projectId(),r.rootPlanId(),r.stage(),r.maxMicro(),c.getArgument(2),c.getArgument(1),r.canvasRevision(),r.audioFingerprint(),r.modelsJson(),r.textModelId(),r.textPriceVersionId(),r.reasoningEffort(),c.getArgument(3),c.getArgument(4),r.createdAt(),f.now));return 1;});
        when(f.repairs.updateAttempt(anyLong(),anyInt(),anyString(),any(),any())).thenAnswer(c->{var a=attempt.get();if(a!=null)attempt.set(new Attempt(a.rootTaskId(),a.attemptNo(),c.getArgument(2),a.planTaskId(),a.correctedPlanId(),a.generationTaskId(),a.composeTaskId(),a.contextJson(),c.getArgument(3),a.createdAt(),f.now));return 1;});
        when(f.repairs.attachCompose(anyLong(),anyInt(),anyLong(),any())).thenAnswer(c->{var a=attempt.get();attempt.set(new Attempt(a.rootTaskId(),a.attemptNo(),a.state(),a.planTaskId(),a.correctedPlanId(),a.generationTaskId(),c.getArgument(2),a.contextJson(),a.errorMessage(),a.createdAt(),f.now));return 1;});
    }
    void restart(){service=new AutomaticRepairService(f.repairs,f.tasks,f.projects,f.plans,planner,f.billing,f.inputs,f.quality,f.automatic,f.canvas,f.models,f.sourceAudio,chats,generations,tx,f.json,java.time.Clock.fixed(f.now,java.time.ZoneOffset.UTC));f.service=service;}
    String context(){return "{\"planningMaxPoints\":2,\"maxShots\":3,\"targetDurationMs\":11600,\"maxShotDurationMs\":6000,\"physicalCutEndsMs\":[8030,11600],\"expectedCanvasRevision\":\"original-canvas\"}";}
    void state(String value){var r=root.get();root.set(new Root(r.rootTaskId(),r.userId(),r.projectId(),r.rootPlanId(),r.stage(),r.maxMicro(),r.spentMicro(),value,r.canvasRevision(),r.audioFingerprint(),r.modelsJson(),r.textModelId(),r.textPriceVersionId(),r.reasoningEffort(),r.attemptNo(),null,r.createdAt(),f.now));}
    @Test void restartWithPersistedPlanningTaskWaitsWithoutSubmittingAnotherChatAndUnknownStops(){
        attempt.set(new Attempt(100,1,"PLANNING",141L,null,null,null,context(),null,f.now,f.now));
        when(f.tasks.find(141)).thenReturn(Optional.of(f.task(141,7,"CHAT","RUNNING",null,20L,40L)));
        service.advance(100);restart();service.advance(100);assertEquals("PLANNING",root.get().state());verifyNoInteractions(chat,generation);
        when(f.tasks.find(141)).thenReturn(Optional.of(f.task(141,7,"CHAT","UNKNOWN",null,20L,40L)));service.advance(100);
        assertEquals("NEEDS_CONFIRMATION",root.get().state());assertTrue(root.get().errorMessage().contains("未知"));verifyNoInteractions(chat,generation);
    }
    @Test void missingPlanningTaskIsSubmittedOnceAndItsPersistedLinkSurvivesRestart(){
        attempt.set(new Attempt(100,1,"PLANNING",null,null,null,null,context(),null,f.now,f.now));
        when(chat.sendAutomaticRepair(eq(7L),eq(3L),eq(100L),eq(1),any())).thenAnswer(c->{
            attempt.set(new Attempt(100,1,"PLANNING",141L,null,null,null,context(),null,f.now,f.now));
            var task=f.task(141,7,"CHAT","RUNNING",null,20L,40L);when(f.tasks.find(141)).thenReturn(Optional.of(task));return task;
        });
        service.advance(100);restart();service.advance(100);service.advance(100);
        verify(chat,times(1)).sendAutomaticRepair(eq(7L),eq(3L),eq(100L),eq(1),argThat(r->r.clientMessageId().equals("repair-100-1")));
        verifyNoInteractions(generation);assertEquals("PLANNING",root.get().state());
    }
    @Test void submittingReplayUsesTheSameNormalConfirmationKeyAndOriginalRemainingMaximum(){
        state("SUBMITTING");attempt.set(new Attempt(100,1,"SUBMITTING",141L,41L,null,null,context(),null,f.now,f.now));
        when(f.repairs.byCorrectedPlan(41)).thenAnswer(c->Optional.of(attempt.get()));
        var plan=mock(PlanRow.class);when(plan.id()).thenReturn(41L);when(plan.projectId()).thenReturn(3L);when(plan.outputKind()).thenReturn("VIDEO");when(plan.aspectRatio()).thenReturn("9:16");
        var shots=List.of(shot(21,1,6000),shot(22,2,2030),shot(23,3,3570));var detail=new PlanService.PlanDetail(plan,shots,Map.of());when(f.plans.detail(7,41)).thenReturn(detail);
        var lines=List.of(new QuoteLine("IMAGE",10,"Image",5,200000,2,400000,false,"EXPLICIT"),new QuoteLine("VIDEO",11,"Video",6,1400000,3,4200000,false,"EXPLICIT"));
        var quote=new Quote(41,lines,10_600_000,100_000_000,0,List.of(),List.of(),"SMART",f.review(3,"new-count-fingerprint"));
        when(planner.quote(eq(7L),eq(detail),eq(shots),eq(10L),eq(11L),eq("SMART"),anyMap())).thenReturn(quote);
        when(generation.confirm(eq(7L),eq(41L),any())).thenReturn(f.task(142,7,"GENERATE","QUEUED",null,null,null));
        service.advance(100);restart();service.advance(100);
        var requests=ArgumentCaptor.forClass(GenerationService.ConfirmRequest.class);verify(generation,times(2)).confirm(eq(7L),eq(41L),requests.capture());
        assertEquals(requests.getAllValues().get(0),requests.getAllValues().get(1));assertEquals("repair-100-1",requests.getValue().idempotencyKey());assertEquals(10_600_000,requests.getValue().expectedTotalMicro());assertEquals(3,requests.getValue().expectedReview().units());
        verifyNoInteractions(chat);
    }
    @Test void successfulGenerationWaitsForNormalCompositionAndFinalizesWithoutMoreMediaCalls(){
        state("GENERATING");attempt.set(new Attempt(100,1,"GENERATING",141L,41L,142L,null,context(),null,f.now,f.now));
        when(f.tasks.find(142)).thenReturn(Optional.of(f.task(142,7,"GENERATE","SUCCEEDED",null,null,null)));
        when(f.automatic.find(142)).thenReturn(Optional.of(new AutomaticVideoMapper.Run(142,7,3,41,"SMART",143L,"COMPOSING",null,f.now,f.now)));
        when(f.tasks.find(143)).thenReturn(Optional.of(f.task(143,7,"COMPOSE","RUNNING",null,null,null)));
        service.advance(100);restart();service.advance(100);assertEquals("GENERATING",root.get().state());assertEquals(143,attempt.get().composeTaskId());
        verify(f.repairs,times(1)).attachCompose(eq(100L),eq(1),eq(143L),any());verifyNoInteractions(chat,generation);
        when(f.tasks.find(143)).thenReturn(Optional.of(f.task(143,7,"COMPOSE","SUCCEEDED",null,null,null)));service.advance(100);
        assertEquals("SUCCEEDED",root.get().state());assertEquals("SUCCEEDED",attempt.get().state());assertEquals(1_632_386,root.get().spentMicro());verifyNoInteractions(chat,generation);
    }
    ShotRow shot(long id,int no,int duration){return new ShotRow(id,41,no,duration,"动作","",null,null,"IMAGE_TO_VIDEO","动作",null,false);}
}
