package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.analysis.model.AnalysisModels.AnalysisRow;
import com.vimix.analysis.model.AnalysisModels.VideoElement;
import com.vimix.common.web.*;
import com.vimix.credit.mapper.BillingMapper;
import com.vimix.credit.model.CreditModels.*;
import com.vimix.modelcfg.model.ModelRows.*;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.mapper.AutomaticVideoRepairMapper.*;
import com.vimix.workbench.model.WorkbenchRows.*;
import com.vimix.workbench.service.GenerationPlanner.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

class GenerationAutoRepairEligibilityTest {
    final AutomaticVideoRepairMapper repairs=mock(AutomaticVideoRepairMapper.class);final TaskMapper tasks=mock(TaskMapper.class);
    final ProjectMapper projects=mock(ProjectMapper.class);final PlanService plans=mock(PlanService.class);final BillingMapper billing=mock(BillingMapper.class);
    final GenerationInputMapper inputs=mock(GenerationInputMapper.class);final GenerationQualityMapper quality=mock(GenerationQualityMapper.class);
    final AutomaticVideoMapper automatic=mock(AutomaticVideoMapper.class);final ElementCanvasService canvas=mock(ElementCanvasService.class);
    final ModelCatalogService models=mock(ModelCatalogService.class);final SourceAudioStrategy sourceAudio=mock(SourceAudioStrategy.class);
    final Instant now=Instant.parse("2026-10-29T00:00:00Z");final JsonMapper json=JsonMapper.builder().build();
    final Map<Long,ModelRow> routes=new HashMap<>();final Map<Long,PriceRow> prices=new HashMap<>();
    AutomaticRepairService service;TaskRow source;List<AuthorizationRow> auths;ElementCanvasService.CanvasView view;
    @SuppressWarnings("unchecked") @BeforeEach void fixture(){
        service=new AutomaticRepairService(repairs,tasks,projects,plans,mock(GenerationPlanner.class),billing,inputs,quality,automatic,canvas,models,sourceAudio,
            mock(ObjectProvider.class),mock(ObjectProvider.class),mock(TransactionTemplate.class),json,Clock.fixed(now,ZoneOffset.UTC));
        source=task(100,7,"GENERATE","PARTIAL","VIDEO_QUALITY_BLOCKED",null,null);
        when(tasks.find(100)).thenReturn(Optional.of(source));when(tasks.steps(100)).thenReturn(List.of(new StepRow(1,100,1,"VIDEO",11L,"SUCCEEDED",null,null,null,null,now,now)));
        when(inputs.find(1)).thenReturn(Optional.of(mock(GenerationInputMapper.InputRow.class)));
        when(automatic.find(100)).thenReturn(Optional.of(new AutomaticVideoMapper.Run(100,7,3,40,"SMART",null,"FAILED",null,now,now)));
        when(quality.byTask(100)).thenReturn(List.of(new GenerationQualityMapper.Row(1,100,7,451,9,"{}",128L,"REWORK","{\"verdict\":\"REWORK\"}",now,now)));
        auths=new ArrayList<>();auths.add(auth(449,10,5,400_000,200_000,"GENERATION"));auths.add(auth(450,11,6,8_400_000,1_400_000,"GENERATION"));
        for(long id=451;id<=456;id++)auths.add(auth(id,9,4,2_000_000,id==451?32_386:0,"VIDEO_REVIEW"));
        when(repairs.sourceAuthorizations(100)).thenAnswer(c->List.copyOf(auths));when(repairs.chainAuthorizations(100)).thenAnswer(c->List.copyOf(auths));
        when(repairs.sourceText(7,40)).thenReturn(Optional.of(task(126,7,"CHAT","SUCCEEDED",null,20L,40L)));
        when(repairs.reviewPolicy(100)).thenReturn(json.writeValueAsString(review(6,"old-count-fingerprint")));
        routes.put(10L,model(10,"IMAGE",null));routes.put(11L,model(11,"VIDEO",6));routes.put(20L,model(20,"TEXT",null));routes.put(9L,model(9,"TEXT",null));
        prices.put(10L,price(5,10));prices.put(11L,price(6,11));prices.put(20L,price(40,20));prices.put(9L,price(4,9));
        when(models.model(anyLong())).thenAnswer(c->routes.get(c.getArgument(0,Long.class)));
        when(models.resolve(eq(7L),any(),any())).thenAnswer(c->{long id=c.getArgument(2,Long.class);return new ModelCatalogService.Resolved(routes.get(id),prices.get(id),"EXPLICIT");});
        when(repairs.connectionVersion(anyLong())).thenReturn("connection:original");when(repairs.audioState(3)).thenReturn("original-audio");
        view=mock(ElementCanvasService.CanvasView.class);when(view.revision()).thenReturn("original-canvas");when(canvas.view(7,3)).thenReturn(view);when(canvas.revision(7,3)).thenReturn("original-canvas");
        when(view.source()).thenReturn("REFERENCE");
        when(canvas.inputRevision(7,3)).thenReturn("original-input");
        var analysis=mock(AnalysisRow.class);when(analysis.taskId()).thenReturn(124L);when(view.analysis()).thenReturn(analysis);when(tasks.find(124)).thenReturn(Optional.of(task(124,7,"ANALYSIS","SUCCEEDED",null,9L,4L)));
        when(repairs.analysisEvidence(7,124)).thenReturn("{\"visualEvidence\":{\"shots\":[{\"startSec\":0,\"endSec\":8.03},{\"startSec\":8.03,\"endSec\":11.6}]}}");
        var originalPlan=mock(PlanRow.class);when(originalPlan.id()).thenReturn(40L);when(originalPlan.projectId()).thenReturn(3L);when(originalPlan.aspectRatio()).thenReturn("9:16");when(originalPlan.outputKind()).thenReturn("VIDEO");
        var originalShots=new ArrayList<ShotRow>();int no=1;for(int duration:new int[]{2000,2000,2000,2030,1800,1770})originalShots.add(new ShotRow(no,40,no++,duration,"动作","",null,null,"IMAGE_TO_VIDEO","动作",null,false));
        when(plans.detail(7,40)).thenReturn(new PlanService.PlanDetail(originalPlan,List.copyOf(originalShots),Map.of()));
    }
    TaskRow task(long id,long user,String type,String status,String error,Long model,Long price){return new TaskRow(id,user,3L,null,type,status,"test",40L,null,null,model,price,0,1,null,null,error,null,false,now,now);}
    AuthorizationRow auth(long id,long model,long price,long cap,long settled,String purpose){return new AuthorizationRow(id,7,"auth-"+id,purpose,3L,null,40L,model,price,cap,0,model==10?200_000:model==11?1_400_000:0,settled>0?"SETTLED":"RELEASED",0,settled,BigDecimal.ZERO,false,now);}
    ModelRow model(long id,String kind,Integer max){return new ModelRow(id,"model"+id,"Model "+id,kind,"adapter","provider",null,null,"wire"+id,true,"high",100000,10000,"IMAGE",max,false,"v1",true,false,false,now,1L);}
    PriceRow price(long id,long model){return new PriceRow(id,model,1,BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE,1L,"fixture",now,true,now);}
    ReviewQuote review(int units,String fingerprint){return new ReviewQuote(9,"Reviewer",4,2_000_000,units,2_000_000L*units,"high",fingerprint,false);}
    Root captured(String state,int attempts){Root initial=ReflectionTestUtils.invokeMethod(service,"capture",source,20_800_000L,state);
        var root=new Root(initial.rootTaskId(),initial.userId(),initial.projectId(),initial.rootPlanId(),initial.stage(),initial.maxMicro(),initial.spentMicro(),state,initial.canvasRevision(),initial.audioFingerprint(),initial.modelsJson(),initial.textModelId(),initial.textPriceVersionId(),initial.reasoningEffort(),attempts,null,now,now);
        when(repairs.find(100)).thenReturn(Optional.of(root));return root;
    }
    @Test void legacyCapAndSpentRestoreFromDistinctClosedAuthorizationsAndRealCuts(){
        auths.add(auths.getFirst());var e=service.eligibility(7,100);assertTrue(e.eligible(),e.reason());assertEquals(20_800_000,e.maxMicro());assertEquals(1_632_386,e.spentMicro());
        verifyNoInteractions(sourceAudio);verify(tasks,never()).updateStatus(anyLong(),anyString(),any(),any(),any());
    }
    @Test void foreignOwnerAndUnknownStepsOrProjectNeverStartNewCalls(){
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.eligibility(8,100)).code());
        when(tasks.steps(100)).thenReturn(List.of(new StepRow(1,100,1,"VIDEO",11L,"UNKNOWN",null,null,null,null,now,now)));assertFalse(service.canStart(7,100));
        when(tasks.steps(100)).thenReturn(List.of(new StepRow(1,100,1,"VIDEO",11L,"SUCCEEDED",null,null,null,null,now,now)));when(projects.hasUnfinishedWork(7,3)).thenReturn(true);assertFalse(service.canStart(7,100));
        when(projects.hasUnfinishedWork(7,3)).thenReturn(false);when(projects.hasPausedGenerationBlockingPlan(7,3)).thenReturn(true);assertFalse(service.canStart(7,100));
    }
    @Test void onlyFormalFrozenAutomaticQualityFailuresHaveReworkEligibility(){
        when(tasks.find(100)).thenReturn(Optional.of(task(100,7,"GENERATE","SUCCEEDED","VIDEO_QUALITY_BLOCKED",null,null)));assertFalse(service.canStart(7,100));
        when(tasks.find(100)).thenReturn(Optional.of(source));when(automatic.find(100)).thenReturn(Optional.empty());assertFalse(service.canStart(7,100));
        when(automatic.find(100)).thenReturn(Optional.of(new AutomaticVideoMapper.Run(100,7,3,40,"SMART",null,"FAILED",null,now,now)));
        when(inputs.find(1)).thenReturn(Optional.empty());assertFalse(service.canStart(7,100));when(inputs.find(1)).thenReturn(Optional.of(mock(GenerationInputMapper.InputRow.class)));
        when(quality.byTask(100)).thenReturn(List.of());assertFalse(service.canStart(7,100));
    }
    @Test void closedAuthorizationStatusAloneCannotHideOpenReservationOrUnknownUsage(){
        when(billing.allocations(449)).thenReturn(List.of(new AllocationRow(1,449,1,400000,200000,0)));assertFalse(service.canStart(7,100));
        when(billing.allocations(449)).thenReturn(List.of());when(repairs.unsafeSdk(449)).thenReturn(1L);assertFalse(service.canStart(7,100));
        when(repairs.unsafeSdk(449)).thenReturn(0L);when(repairs.unsafeUsage(450)).thenReturn(1L);assertFalse(service.canStart(7,100));
        when(repairs.unsafeUsage(450)).thenReturn(0L);when(repairs.unsafeMedia(450)).thenReturn(1L);assertFalse(service.canStart(7,100));
    }
    @Test void exhaustedOriginalCapCannotBeRefilledByReleasedAuthorizationsOrFreshAttemptQuotes(){
        captured("READY",1);auths.replaceAll(a->auth(a.id(),a.modelConfigId(),a.priceVersionId(),a.maxMicro(),a.maxMicro(),a.purpose()));
        var result=service.eligibility(7,100);assertFalse(result.eligible());assertEquals(20_800_000,result.maxMicro());assertEquals(20_800_000,result.spentMicro());
        assertTrue(result.reason().contains("不足"));
    }
    @Test void twoAttemptsAreTheAbsoluteLimitAndAlreadyStartedCannotBeStartedAgain(){
        captured("READY",2);assertFalse(service.canStart(7,100));captured("PLANNING",1);assertFalse(service.canStart(7,100));captured("READY",1);assertTrue(service.canStart(7,100));
    }
    @Test void changedCanvasSoundMediaModelConnectionAndPricesInvalidateTheFrozenScope(){
        captured("READY",1);when(canvas.inputRevision(7,3)).thenReturn("edited-input");assertFalse(service.canStart(7,100));when(canvas.inputRevision(7,3)).thenReturn("original-input");
        when(repairs.audioState(3)).thenReturn("changed-audio");assertFalse(service.canStart(7,100));when(repairs.audioState(3)).thenReturn("original-audio");
        when(repairs.connectionVersion(11)).thenReturn("connection:changed");assertFalse(service.canStart(7,100));when(repairs.connectionVersion(11)).thenReturn("connection:original");
        prices.put(11L,price(66,11));assertFalse(service.canStart(7,100));
    }
    @Test void savingTheAiCorrectedPlanMayChangeRawRevisionButCannotChangeUserInputScope(){
        captured("READY",1);when(canvas.revision(7,3)).thenReturn("new-plan-id-and-signed-urls");when(view.revision()).thenReturn("new-plan-id-and-signed-urls");
        assertTrue(service.canStart(7,100),"a newly saved AI proposal is output, not a change to approved source inputs");
        when(canvas.inputRevision(7,3)).thenReturn("user-changed-binding");assertFalse(service.canStart(7,100));
    }
    @Test void reviewerConfigurationAndPriceAreCheckedEvenWhenDifferentFromTheOriginalPlanWriter(){
        captured("READY",1);when(repairs.connectionVersion(9)).thenReturn("review-connection-changed");assertFalse(service.canStart(7,100));
        when(repairs.connectionVersion(9)).thenReturn("connection:original");prices.put(9L,price(44,9));assertFalse(service.canStart(7,100));
    }
    @Test void regroupingSixIntoThreeMayChangeReviewCountFingerprintButNeverRouteOrMaximum(){
        captured("SUBMITTING",1);when(repairs.byCorrectedPlan(41)).thenReturn(Optional.of(new Attempt(100,1,"SUBMITTING",130L,41L,null,null,"{}",null,now,now)));
        var plan=mock(PlanRow.class);when(plan.id()).thenReturn(41L);when(plan.projectId()).thenReturn(3L);
        var lines=List.of(new QuoteLine("IMAGE",10,"Image",5,200000,2,400000,false,"EXPLICIT"),new QuoteLine("VIDEO",11,"Video",6,1400000,3,4200000,false,"EXPLICIT"));
        var quote=new Quote(41,lines,10_600_000,100_000_000,0,List.of(),List.of(),"SMART",review(3,"new-count-fingerprint"));
        assertDoesNotThrow(()->service.guardRework(7,plan,quote));
        var wrong=new ReviewQuote(9,"Reviewer",44,2_000_000,3,6_000_000,"high","new",false);
        assertThrows(BusinessException.class,()->service.guardRework(7,plan,new Quote(41,lines,10_600_000,100_000_000,0,List.of(),List.of(),"SMART",wrong)));
        assertThrows(BusinessException.class,()->service.guardRework(7,plan,new Quote(41,lines,20_000_000,100_000_000,0,List.of(),List.of(),"SMART",quote.review())));
    }
    @Test void missingOrNoncontinuousPhysicalCutsCannotBeReplacedBySemanticPlanTimings(){
        when(repairs.analysisEvidence(7,124)).thenReturn("{}");assertFalse(service.canStart(7,100));
        when(repairs.analysisEvidence(7,124)).thenReturn("{\"visualEvidence\":{\"shots\":[{\"startSec\":0,\"endSec\":8.03},{\"startSec\":8.0,\"endSec\":11.6}]}}");assertFalse(service.canStart(7,100));
    }
    @Test void finalCreationTransactionRechecksScopeAfterPreAuthorizationBeforeLinkingTheChild(){
        var root=captured("SUBMITTING",1);when(repairs.lock(100)).thenReturn(Optional.of(root));
        when(repairs.byCorrectedPlan(41)).thenReturn(Optional.of(new Attempt(100,1,"SUBMITTING",130L,41L,null,null,"{}",null,now,now)));
        when(repairs.attachGeneration(anyLong(),anyInt(),anyLong(),any())).thenReturn(1);
        var plan=mock(PlanRow.class);when(plan.id()).thenReturn(41L);when(plan.projectId()).thenReturn(3L);
        var lines=List.of(new QuoteLine("IMAGE",10,"Image",5,200000,2,400000,false,"EXPLICIT"),new QuoteLine("VIDEO",11,"Video",6,1400000,3,4200000,false,"EXPLICIT"));
        var quote=new Quote(41,lines,10_600_000,100_000_000,0,List.of(),List.of(),"SMART",review(3,"new-count-fingerprint"));
        assertDoesNotThrow(()->service.guardRework(7,plan,quote));when(canvas.inputRevision(7,3)).thenReturn("user-edited-after-authorization");
        var child=task(142,7,"GENERATE","QUEUED",null,null,null);
        assertThrows(BusinessException.class,()->service.onGenerationCreated(7,plan,quote,null,child));verify(repairs,never()).attachGeneration(anyLong(),anyInt(),anyLong(),any());verifyNoInteractions(sourceAudio);
    }
    void replacedInputs(){
        when(view.elements()).thenReturn(List.of(replacement("P1","CHARACTER",41,"IMAGE"),replacement("S1","SCENE",42,"IMAGE")));
        var original=plans.detail(7,40);var byShot=new HashMap<Long,List<Long>>();original.shots().forEach(s->byShot.put(s.id(),List.of(41L,42L)));
        when(plans.detail(7,40)).thenReturn(new PlanService.PlanDetail(original.plan(),original.shots(),byShot));
    }
    ElementCanvasService.ElementView replacement(String id,String type,long asset,String assetType){
        return new ElementCanvasService.ElementView(new VideoElement(id,type,id,"确认素材",List.of(1,2),null,null,"原片"),"REPLACE",
            new ElementCanvasService.Replacement("ASSET",asset,id,assetType,null,null,List.of()),false);
    }
    PlanService.PlanDetail corrected(String aspect,Map<Long,List<Long>> assets,Map<Long,Long> frames){
        var plan=mock(PlanRow.class);when(plan.id()).thenReturn(41L);when(plan.projectId()).thenReturn(3L);when(plan.outputKind()).thenReturn("VIDEO");when(plan.aspectRatio()).thenReturn(aspect);
        var shots=List.of(new ShotRow(21,41,1,6000,"动作","",null,null,"IMAGE_TO_VIDEO","动作",null,false),new ShotRow(22,41,2,2030,"继续动作","",null,null,"IMAGE_TO_VIDEO","动作",null,false),new ShotRow(23,41,3,3570,"落点","",null,null,"IMAGE_TO_VIDEO","动作",null,false));
        return new PlanService.PlanDetail(plan,shots,assets,frames);
    }
    Attempt constraintAttempt(){return new Attempt(100,1,"SUBMITTING",130L,41L,null,null,"{\"maxShots\":3,\"targetDurationMs\":11600,\"maxShotDurationMs\":6000,\"physicalCutEndsMs\":[8030,11600]}",null,now,now);}
    Map<Long,List<Long>> allReplacementRefs(){return Map.of(21L,List.of(41L,42L),22L,List.of(41L,42L),23L,List.of(41L,42L));}
    @Test void regroupingRetainsConfirmedAspectAndEveryOverlappingShotsReplacementReferences(){
        replacedInputs();var root=captured("SUBMITTING",1);var attempt=constraintAttempt();
        assertDoesNotThrow(()->ReflectionTestUtils.invokeMethod(service,"validateCorrected",root,attempt,corrected("9:16",allReplacementRefs(),Map.of())));
        assertThrows(BusinessException.class,()->ReflectionTestUtils.invokeMethod(service,"validateCorrected",root,attempt,corrected("16:9",allReplacementRefs(),Map.of())));
        var missing=Map.of(21L,List.of(41L,42L),22L,List.of(41L),23L,List.of(41L,42L));
        assertThrows(BusinessException.class,()->ReflectionTestUtils.invokeMethod(service,"validateCorrected",root,attempt,corrected("9:16",missing,Map.of())));
    }
    @Test void aNewUnapprovedImageOrFirstFrameCannotEnterTheReworkedPlan(){
        replacedInputs();var root=captured("SUBMITTING",1);var attempt=constraintAttempt();
        var extra=Map.of(21L,List.of(41L,42L,99L),22L,List.of(41L,42L),23L,List.of(41L,42L));
        assertThrows(BusinessException.class,()->ReflectionTestUtils.invokeMethod(service,"validateCorrected",root,attempt,corrected("9:16",extra,Map.of())));
        assertThrows(BusinessException.class,()->ReflectionTestUtils.invokeMethod(service,"validateCorrected",root,attempt,corrected("9:16",allReplacementRefs(),Map.of(21L,99L))));
    }
    @Test void legacyDeletedReplacementCannotReuseOldImageBudgetAndAudioAssetsAreNotImageRequirements(){
        replacedInputs();when(view.elements()).thenReturn(List.of(replacement("P1","CHARACTER",41,"IMAGE")));
        var result=service.eligibility(7,100);assertFalse(result.eligible());assertTrue(result.reason().contains("逐项对应"));
        when(view.elements()).thenReturn(List.of(replacement("P1","CHARACTER",41,"IMAGE"),replacement("S1","SCENE",42,"IMAGE"),replacement("V1","VOICE",99,"AUDIO")));
        var root=captured("SUBMITTING",1);assertDoesNotThrow(()->ReflectionTestUtils.invokeMethod(service,"validateCorrected",root,constraintAttempt(),corrected("9:16",allReplacementRefs(),Map.of())));
    }
    @Test void aFailedChildCannotStartAnotherRootOrRefreshTheOriginalTwoAttemptMaximum(){
        assertTrue(service.canStart(7,100));
        when(repairs.byGeneration(100)).thenReturn(Optional.of(new Attempt(90,2,"FAILED",130L,40L,100L,null,"{}",null,now,now)));
        when(repairs.find(90)).thenReturn(Optional.of(new Root(90,7,3,39,"SMART",20_800_000,3_000_000,"NEEDS_CONFIRMATION","canvas","audio","{}",20,40,"high",2,null,now,now)));
        when(tasks.find(90)).thenReturn(Optional.of(new TaskRow(90,7,3L,null,"GENERATE","PARTIAL","parent",39L,null,null,null,null,0,1,null,null,"VIDEO_QUALITY_BLOCKED",null,false,now,now)));
        var eligibility=service.eligibility(7,100);assertFalse(eligibility.eligible());assertTrue(eligibility.reason().contains("自动返工链"));assertFalse(service.get(7,100).canStart());
        verify(repairs,never()).insert(any());
    }
}
