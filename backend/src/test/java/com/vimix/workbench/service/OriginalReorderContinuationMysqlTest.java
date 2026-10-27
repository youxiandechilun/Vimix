package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentHostClient;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.mapper.BillingMapper;
import com.vimix.credit.mapper.CreditMapper;
import com.vimix.credit.mapper.SdkBillingMapper;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.model.SdkBillingModels.Charge;
import com.vimix.credit.model.SdkBillingModels.Outcome;
import com.vimix.credit.model.SdkBillingModels.RecordRequest;
import com.vimix.credit.model.SdkBillingModels.Tokens;
import com.vimix.credit.service.BillingService;
import com.vimix.credit.service.SdkBillingService;
import com.vimix.modelcfg.model.ModelRows.*;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.CreationStudioAiMapper;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.model.CreationStudioAiModels.*;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.core.type.TypeReference;

/** Real MySQL/ledger/SDK/unit services in the existing random private database; host and secrets are inert mocks.
 * These message fixtures exercise budget/admission/persistence, not server-side derivation of the original yC prompt.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches="jdbc:mysql://(127\\.0\\.0\\.1|localhost):.*")
class OriginalReorderContinuationMysqlTest extends ProjectConversationMysqlFixture {
    private static final String OP="ORIGINAL_STORYBOARD_REORDER";
    private static final String CALIBRATION="ORIGINAL_STORYBOARD_CALIBRATION";
    private static final long CAP=50_000_000L, FIRST_COST=1_234_567L, REMAINING=48_765_433L;
    private static final String RAW=" \n{\"tasks\":[],\"diagnostic\":\"首轮原回包，逐字保留\"}\n ";
    private static final TypeReference<Map<String,Object>> MAP=new TypeReference<>() { };
    private CreationStudioAiService ai;
    private CreationStudioMapper documents;
    private BillingMapper authorizations;
    private CreditMapper credits;
    private BillingService billing;
    private SdkBillingService sdk;
    private AgentUnitService units;
    private AgentHostClient host;
    private ModelCatalogService catalog;
    private ModelRow model;
    private SecretResolver secrets;
    private SecretResolver.TextCredentials routeOverride;

    @BeforeAll void continuationFixture() {
        documents=mapper(CreationStudioMapper.class);var rows=mapper(CreationStudioAiMapper.class);
        authorizations=mapper(BillingMapper.class);credits=mapper(CreditMapper.class);var calls=mapper(SdkBillingMapper.class);
        host=mock(AgentHostClient.class);catalog=mock(ModelCatalogService.class);secrets=mock(SecretResolver.class);
        model=new ModelRow(10,"continuation-fixture","隔离重排文字模型","TEXT","openai-responses","fixture",
                "https://fixture.invalid",null,"fixture-text-model",false,"high",2_000_000,8192,"text",null,true,"v1",true,false,false,clock.instant(),null);
        when(secrets.forTextModel(any())).thenAnswer(call->{ModelRow selected=call.getArgument(0);return routeOverride==null
                ?new SecretResolver.TextCredentials(selected.baseUrl(),selected.apiKeyEnv(),"fixture-unused"):routeOverride;});
        billing=proxy(new BillingService(credits,authorizations,catalog,calls,clock),BillingService.class);
        sdk=proxy(new SdkBillingService(authorizations,calls,billing,catalog,tasks,clock,json),SdkBillingService.class);
        var handlers=new ArrayList<AgentUnitService.CompletionHandler>();
        units=new AgentUnitService(host,tasks,billing,handlers,clock,secrets,manager,mock(ChatStreamService.class));
        ai=new CreationStudioAiService(rows,documents,projects,projectService,tasks,
                new TaskCreationService(tasks,userTasks,projects,transaction()),catalog,billing,units,transaction(),json,clock,authorizations);
        handlers.add(ai);
    }
    @BeforeEach void defaultPriceAndClearMockCalls() { routeOverride=null;selectPrice(BigDecimal.ONE,BigDecimal.ONE);clearInvocations(host,catalog,secrets); }

    @Test void fractionalRemainderUsesRealSettledMicroAcrossCreditBatchesAndBothRoundsStayInsideCap() {
        var parent=finishedParent();var before=credits.account(parent.user()).orElseThrow();
        var quote=ai.quote(parent.user(),parent.project(),quote(parent.job().taskId()));
        assertEquals(50L,quote.maxPoints());assertEquals(parent.job().taskId(),quote.parentTaskId());
        assertEquals(REMAINING,quote.continuationBudgetMicro());assertEquals(childKey(parent),quote.continuationRequestId());
        assertEquals(before,credits.account(parent.user()).orElseThrow(),"quote must not reserve credit");
        var child=ai.run(parent.user(),parent.project(),child(parent));var authorization=auth(child);
        assertEquals(parent.job().taskId(),child.parentTaskId());assertEquals(REMAINING,authorization.maxMicro());
        assertEquals(REMAINING,credits.account(parent.user()).orElseThrow().reservedMicro());
        assertEquals(2,allocationCount(parent.job()),"the first 50 points span both real credit batches");
        assertClosedAllocations(parent.job(),FIRST_COST,REMAINING);
        chargeAndFinish(child,1_000_000L,"second reply");
        assertEquals(1_000_000L,auth(child).settledTextMicro());assertEquals(0,credits.account(parent.user()).orElseThrow().reservedMicro());
        assertEquals(100_000_000L-FIRST_COST-1_000_000L,credits.account(parent.user()).orElseThrow().balanceMicro());
        assertTrue(auth(parent.job()).settledMicro()+auth(child).settledMicro()<=CAP);
        verify(host,times(2)).start(any());
    }

    @Test void succeededModelWithUnreconciledUsageAndUnknownParentCannotAuthorizeContinuation() {
        for(boolean unknownTask:List.of(false,true)) {
            var parent=runningParent();var unit=unit(parent.job());var charge=charge(unit,"first-unknown");
            assertTrue(sdk.authorize(unit,charge).allowed());
            sdk.record(unit,new RecordRequest(charge,new Outcome("unknown",1L,null,null,null,"waiting","first-response")));
            units.complete(unit,new UnitResult(unit.unitId(),"completed",RAW,null,"run-first",true));
            assertEquals("SUCCEEDED",tasks.find(parent.job().taskId()).orElseThrow().status());assertEquals("RECONCILING",auth(parent.job()).status());
            if(unknownTask)tasks.updateStatus(parent.job().taskId(),"UNKNOWN","UNIT_STALE","等待核实",clock.instant());
            var before=credits.account(parent.user()).orElseThrow();
            assertThrows(BusinessException.class,()->ai.quote(parent.user(),parent.project(),quote(parent.job().taskId())));
            assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),child(parent)));
            assertEquals(before,credits.account(parent.user()).orElseThrow());assertCounts(parent,1,1);
        }
    }

    @Test void sameBodyConcurrentRetriesCreateAtMostOneChildAuthorizationTaskAndHostSubmission() throws Exception {
        var parent=finishedParent();var request=child(parent);var outcomes=race(()->ai.run(parent.user(),parent.project(),request),()->ai.run(parent.user(),parent.project(),request));
        var successful=outcomes.stream().filter(outcome->outcome.job()!=null).toList();assertFalse(successful.isEmpty());
        long id=successful.getFirst().job().taskId();assertTrue(successful.stream().allMatch(outcome->outcome.job().taskId()==id));
        outcomes.stream().filter(outcome->outcome.failure()!=null).forEach(outcome->assertInstanceOf(BusinessException.class,outcome.failure()));
        assertCounts(parent,2,2);assertEquals(REMAINING,childAuthorization(parent).maxMicro());
        assertEquals(id,ai.run(parent.user(),parent.project(),request).taskId());verify(host,times(2)).start(any());
    }

    @Test void differentBodiesCompeteForTheOneServerChildKeyAndUnknownOnlyResumesWinningBody() throws Exception {
        var parent=finishedParent();var first=child(parent);var changed=change(first,value->value.put("content",value.get("content")+"另一份第二轮正文"));
        var outcomes=race(()->ai.run(parent.user(),parent.project(),first),()->ai.run(parent.user(),parent.project(),changed));
        assertEquals(1,outcomes.stream().filter(outcome->outcome.job()!=null).count());
        outcomes.stream().filter(outcome->outcome.failure()!=null).forEach(outcome->assertInstanceOf(BusinessException.class,outcome.failure()));
        var winning=outcomes.get(0).job()!=null?first:changed;var losing=winning==first?changed:first;
        var task=tasks.findByKey(parent.user(),fullChildKey(parent)).orElseThrow();
        tasks.updateStatus(task.id(),"UNKNOWN","STUDIO_START_UNKNOWN","仅查询原任务",clock.instant());
        assertEquals(task.id(),ai.run(parent.user(),parent.project(),winning).taskId());
        assertEquals("UNKNOWN",ai.get(parent.user(),parent.project(),task.id()).status());
        assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),losing));
        assertCounts(parent,2,2);assertEquals(REMAINING,childAuthorization(parent).maxMicro());verify(host,times(2)).start(any());
    }

    @Test void reservedPrefixCannotBeUsedByFirstRoundAndSecondRoundCannotBecomeAThirdRoundParent() {
        var parent=finishedParent();var key=childKey(parent);var first=request(parent.project(),key,1,null,RAW);
        assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),first));assertCounts(parent,1,1);
        var child=ai.run(parent.user(),parent.project(),child(parent));chargeAndFinish(child,10L,"second raw");
        assertThrows(BusinessException.class,()->ai.quote(parent.user(),parent.project(),quote(child.taskId())));
        assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),request(parent.project(),"original_reorder_2_"+child.taskId(),2,child.taskId(),"second raw")));
        assertCounts(parent,2,2);verify(host,times(2)).start(any());
    }

    @Test void parentOwnershipAndProjectScopeAreLoadedFromRealRowsBeforeAnyChildReservation() {
        var parent=finishedParent();long anotherUser=user(),anotherProject=project(parent.user()).id();
        documents.insert(anotherProject,json.writeValueAsString(document(parent.project())),clock.instant());
        assertThrows(BusinessException.class,()->ai.quote(anotherUser,parent.project(),quote(parent.job().taskId())));
        assertThrows(BusinessException.class,()->ai.run(anotherUser,parent.project(),child(parent)));
        assertThrows(BusinessException.class,()->ai.quote(parent.user(),anotherProject,quote(parent.job().taskId())));
        assertThrows(BusinessException.class,()->ai.run(parent.user(),anotherProject,child(parent)));
        assertCounts(parent,1,1);assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM business_task WHERE project_id=?",Integer.class,anotherProject));verify(host,times(1)).start(any());
    }

    @Test void changedPriorReplyFlowInputTargetsModelPriceEffortOrInitialCapNeverGetsAnotherAuthorization() {
        var parent=finishedParent();var original=child(parent);var mutations=List.<Consumer<Map<String,Object>>>of(
                value->value.put("priorResponses",List.of(RAW.trim())),value->value.put("priorResponses",List.of(RAW,RAW)),
                value->value.put("flowKey","different_flow"),value->value.put("targetShotIds",List.of("other")),
                value->value.put("sourceShots",List.of()),value->value.put("sourceOriginalState",Map.of("version",2)),
                value->value.put("singleRequestKey","different_child_key"),value->{var input=new LinkedHashMap<>((Map<String,Object>)value.get("input"));input.put("targetDuration",30);value.put("input",input);});
        for(var mutation:mutations)assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),change(original,mutation)));
        for(var changed:List.of(new RunRequest(OP,1,childKey(parent),11L,20L,"high",50L,null,null,original.originalRequest(),parent.job().taskId()),
                new RunRequest(OP,1,childKey(parent),10L,21L,"high",50L,null,null,original.originalRequest(),parent.job().taskId()),
                new RunRequest(OP,1,childKey(parent),10L,20L,"low",50L,null,null,original.originalRequest(),parent.job().taskId()),
                new RunRequest(OP,1,childKey(parent),10L,20L,"high",49L,null,null,original.originalRequest(),parent.job().taskId())))
            assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),changed));
        assertCounts(parent,1,1);assertEquals(0,credits.account(parent.user()).orElseThrow().reservedMicro());verify(host,times(1)).start(any());
    }

    @Test void editedSavedSourceAndInconsistentClosedAllocationCannotSpendTheOldRemainder() {
        var parent=finishedParent();var source=document(parent.project());source.put("assets",List.of(Map.of("id","later","kind","prop","name","用户后来新增","description","新稿")));
        assertEquals(1,documents.update(parent.project(),1,json.writeValueAsString(source),clock.instant()));
        var original=child(parent);var edited=new RunRequest(OP,2,original.clientRequestId(),10L,20L,"high",50L,null,null,original.originalRequest(),parent.job().taskId());
        assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),edited));assertCounts(parent,1,1);
        var other=finishedParent();
        assertEquals(1,jdbc.update("UPDATE reservation_allocation SET released_micro=released_micro-1 WHERE authorization_id=? AND released_micro>0 LIMIT 1",auth(other.job()).id()));
        var before=credits.account(other.user()).orElseThrow();
        assertThrows(BusinessException.class,()->ai.quote(other.user(),other.project(),quote(other.job().taskId())));
        assertThrows(BusinessException.class,()->ai.run(other.user(),other.project(),child(other)));assertEquals(before,credits.account(other.user()).orElseThrow());assertCounts(other,1,1);
    }

    @Test void unchangedConfigurationIdCannotSwitchTheParentsPersistedPhysicalModelOrAdapter() {
        var parent=finishedParent();var originalModel=model;
        try {
            for(var route:List.of(List.of("different-physical-model",originalModel.protocol()),List.of(originalModel.modelId(),"openai-completions"))) {
                model=new ModelRow(originalModel.id(),originalModel.code(),originalModel.displayName(),originalModel.kind(),route.get(1),originalModel.provider(),
                        originalModel.baseUrl(),originalModel.apiKeyEnv(),route.get(0),originalModel.acceptsImages(),originalModel.reasoningEfforts(),
                        originalModel.contextWindow(),originalModel.maxOutputTokens(),originalModel.inputTypes(),originalModel.maxDurationSeconds(),
                        originalModel.supportsCancel(),originalModel.usageMappingVersion(),originalModel.enabled(),originalModel.isDefault(),originalModel.isDev(),clock.instant(),originalModel.connectionId());
                selectPrice(BigDecimal.ONE,BigDecimal.ONE);
                assertThrows(BusinessException.class,()->ai.quote(parent.user(),parent.project(),quote(parent.job().taskId())));
                assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),child(parent)));
                assertCounts(parent,1,1);
            }
        } finally { model=originalModel;selectPrice(BigDecimal.ONE,BigDecimal.ONE); }
        verify(host,times(1)).start(any());
    }

    @Test void fullySpentFirstCapHasNoContinuationAndClosedParentLateSdkCannotIncreaseItsCharge() {
        selectPrice(new BigDecimal("25"),BigDecimal.ZERO);var spent=runningParent();chargeAndFinish(spent.job(),2_000_000L,RAW);
        assertEquals(CAP,auth(spent.job()).settledMicro());assertThrows(BusinessException.class,()->ai.quote(spent.user(),spent.project(),quote(spent.job().taskId())));
        assertThrows(BusinessException.class,()->ai.run(spent.user(),spent.project(),child(spent)));assertCounts(spent,1,1);
        selectPrice(BigDecimal.ONE,BigDecimal.ONE);var parent=finishedParent();ai.run(parent.user(),parent.project(),child(parent));
        var unit=unit(parent.job());var before=auth(parent.job());var account=credits.account(parent.user()).orElseThrow();long ledger=ledgerCount(parent.user());
        sdk.record(unit,new RecordRequest(charge(unit,"usage"),new Outcome("settled",2L,new Tokens(1_500_000L,0L,0L,0L),null,null,null,"late-response")));
        assertFalse(sdk.authorize(unit,charge(unit,"late-new")).allowed());billing.finalizeAuthorization(before.id());
        assertEquals(before,auth(parent.job()));assertEquals(account,credits.account(parent.user()).orElseThrow());assertEquals(ledger,ledgerCount(parent.user()));
    }

    @Test void calibrationSharesTheExactFractionalParentBudgetAndCannotCreateAThirdRound() {
        var parent=finishedCalibrationParent();var before=credits.account(parent.user()).orElseThrow();
        var quote=ai.quote(parent.user(),parent.project(),new QuoteRequest(CALIBRATION,10L,"high",50L,parent.job().taskId()));
        assertEquals("original_calibration_2_"+parent.job().taskId(),quote.continuationRequestId());
        assertEquals(REMAINING,quote.continuationBudgetMicro());assertEquals(before,credits.account(parent.user()).orElseThrow());
        var child=ai.run(parent.user(),parent.project(),calibrationChild(parent));assertEquals(REMAINING,auth(child).maxMicro());
        chargeAndFinish(child,1_000_000L,"calibration second raw");
        assertEquals(FIRST_COST+1_000_000L,auth(parent.job()).settledTextMicro()+auth(child).settledTextMicro());
        assertEquals(0,credits.account(parent.user()).orElseThrow().reservedMicro());
        assertThrows(BusinessException.class,()->ai.quote(parent.user(),parent.project(),new QuoteRequest(CALIBRATION,10L,"high",50L,child.taskId())));
        assertCounts(parent,2,2);verify(host,times(2)).start(any());
    }

    @Test void calibrationAndReorderParentsAndReservedKeysCannotBeBorrowedAcrossOperations() {
        var reorder=finishedParent();var calibration=finishedCalibrationParent();
        assertThrows(BusinessException.class,()->ai.quote(reorder.user(),reorder.project(),new QuoteRequest(CALIBRATION,10L,"high",50L,reorder.job().taskId())));
        assertThrows(BusinessException.class,()->ai.quote(calibration.user(),calibration.project(),quote(calibration.job().taskId())));
        var original=calibrationChild(calibration);
        var wrongParent=new RunRequest(CALIBRATION,1,"original_calibration_2_"+reorder.job().taskId(),10L,20L,"high",50L,null,null,original.originalRequest(),reorder.job().taskId());
        assertThrows(BusinessException.class,()->ai.run(reorder.user(),reorder.project(),wrongParent));
        var wrongKey=new RunRequest(CALIBRATION,1,"original_reorder_2_"+calibration.job().taskId(),10L,20L,"high",50L,null,null,original.originalRequest(),calibration.job().taskId());
        assertThrows(BusinessException.class,()->ai.run(calibration.user(),calibration.project(),wrongKey));
        var firstValue=new LinkedHashMap<>(calibration.job().originalRequest());firstValue.put("singleRequestKey","original_calibration_2_999");
        assertThrows(BusinessException.class,()->ai.run(calibration.user(),calibration.project(),new RunRequest(CALIBRATION,1,"original_calibration_2_999",10L,20L,"high",50L,null,null,firstValue)));
        assertCounts(reorder,1,1);assertCounts(calibration,1,1);verify(host,times(2)).start(any());
    }

    @Test void calibrationAllowsLiveMediaUpdatesAndInflightMediaWithoutBorrowingTheReorderFullSnapshotLock() {
        var parent=finishedCalibrationParent();var source=document(parent.project());
        var nativeShot=(Map<String,Object>)((List<?>)((Map<?,?>)((Map<?,?>)source.get("originalStoryboard")).get("packed")).get("shots")).getFirst();
        nativeShot.put("imageUrl","/new-native.png");nativeShot.put("videoTaskId","new-real-upstream-task");
        var view=(Map<String,Object>)((List<?>)source.get("shots")).getFirst();view.put("videoCandidateId",99);view.put("videoUrl","/new.mp4");view.put("firstFrameAssetId",77);
        ((Map<String,Object>)((List<?>)source.get("assets")).getFirst()).put("imageUrl","/new-asset.png");
        assertEquals(1,documents.update(parent.project(),1,json.writeValueAsString(source),clock.instant()));
        task(parent.user(),parent.project(),"GENERATE","RUNNING");
        var quote=ai.quote(parent.user(),parent.project(),new QuoteRequest(CALIBRATION,10L,"high",50L,parent.job().taskId()));assertEquals(REMAINING,quote.continuationBudgetMicro());
        var child=ai.run(parent.user(),parent.project(),calibrationChild(parent));assertEquals(REMAINING,auth(child).maxMicro());
        assertEquals(parent.job().originalRequest().get("input"),child.originalRequest().get("input"));
        assertEquals(parent.job().originalRequest().get("sourceOriginalState"),child.originalRequest().get("sourceOriginalState"));verify(host,times(2)).start(any());
    }

    @Test void calibrationStructuralEditsRejectTheOldRemainderButUnknownChildResumesOnlyTheOriginalBody() {
        var parent=finishedCalibrationParent();var original=calibrationChild(parent);var source=document(parent.project());
        var nativeShot=(Map<String,Object>)((List<?>)((Map<?,?>)((Map<?,?>)source.get("originalStoryboard")).get("packed")).get("shots")).getFirst();nativeShot.put("durationSeconds",30);
        assertEquals(1,documents.update(parent.project(),1,json.writeValueAsString(source),clock.instant()));
        assertThrows(BusinessException.class,()->ai.quote(parent.user(),parent.project(),new QuoteRequest(CALIBRATION,10L,"high",50L,parent.job().taskId())));
        assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),new RunRequest(CALIBRATION,2,original.clientRequestId(),10L,20L,"high",50L,null,null,original.originalRequest(),parent.job().taskId())));assertCounts(parent,1,1);
        var pending=finishedCalibrationParent();var request=calibrationChild(pending);var child=ai.run(pending.user(),pending.project(),request);
        tasks.updateStatus(child.taskId(),"UNKNOWN","STUDIO_START_UNKNOWN","查询原请求",clock.instant());
        var before=credits.account(pending.user()).orElseThrow();var changed=new LinkedHashMap<>(request.originalRequest());changed.put("content",changed.get("content")+" 改文案");
        assertEquals(child.taskId(),ai.run(pending.user(),pending.project(),request).taskId());
        assertThrows(BusinessException.class,()->ai.run(pending.user(),pending.project(),new RunRequest(CALIBRATION,1,request.clientRequestId(),10L,20L,"high",50L,null,null,changed,pending.job().taskId())));
        assertEquals(before,credits.account(pending.user()).orElseThrow());assertCounts(pending,2,2);verify(host,times(3)).start(any());
    }

    @Test void calibrationSecondRoundCannotChangePriorRawModelPriceEffortOrInputAndConcurrentRetriesSubmitOnce() throws Exception {
        var parent=finishedCalibrationParent();var request=calibrationChild(parent);
        for(String field:List.of("priorResponses","inputSignature","shotsSignature","parentTaskId")) {
            var changed=json.readValue(json.writeValueAsString(request.originalRequest()),MAP);
            changed.put(field,switch(field) {case "priorResponses"->List.of(RAW.trim());case "parentTaskId"->parent.job().taskId()+1;default->"changed signature";});
            assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),new RunRequest(CALIBRATION,1,request.clientRequestId(),10L,20L,"high",50L,null,null,changed,parent.job().taskId())),field);
        }
        for(var changed:List.of(new RunRequest(CALIBRATION,1,request.clientRequestId(),11L,20L,"high",50L,null,null,request.originalRequest(),parent.job().taskId()),
                new RunRequest(CALIBRATION,1,request.clientRequestId(),10L,21L,"high",50L,null,null,request.originalRequest(),parent.job().taskId()),
                new RunRequest(CALIBRATION,1,request.clientRequestId(),10L,20L,"low",50L,null,null,request.originalRequest(),parent.job().taskId()),
                new RunRequest(CALIBRATION,1,request.clientRequestId(),10L,20L,"high",49L,null,null,request.originalRequest(),parent.job().taskId())))
            assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),changed));
        var outcomes=race(()->ai.run(parent.user(),parent.project(),request),()->ai.run(parent.user(),parent.project(),request));
        var jobs=outcomes.stream().filter(value->value.job()!=null).map(Attempt::job).toList();assertFalse(jobs.isEmpty());assertTrue(jobs.stream().allMatch(job->job.taskId()==jobs.getFirst().taskId()));
        assertCounts(parent,2,2);verify(host,times(2)).start(any());
    }
    @Test void calibrationKeepsTheParentsPhysicalRouteAndUnknownUsageDoesNotMintASecondBudget() {
        var parent=finishedCalibrationParent();var originalModel=model;
        try {
            model=new ModelRow(originalModel.id(),originalModel.code(),originalModel.displayName(),originalModel.kind(),"openai-completions",originalModel.provider(),
                    originalModel.baseUrl(),originalModel.apiKeyEnv(),"changed-physical-model",originalModel.acceptsImages(),originalModel.reasoningEfforts(),
                    originalModel.contextWindow(),originalModel.maxOutputTokens(),originalModel.inputTypes(),originalModel.maxDurationSeconds(),
                    originalModel.supportsCancel(),originalModel.usageMappingVersion(),originalModel.enabled(),originalModel.isDefault(),originalModel.isDev(),clock.instant(),originalModel.connectionId());
            selectPrice(BigDecimal.ONE,BigDecimal.ONE);
            assertThrows(BusinessException.class,()->ai.quote(parent.user(),parent.project(),new QuoteRequest(CALIBRATION,10L,"high",50L,parent.job().taskId())));
            assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),calibrationChild(parent)));
        } finally {model=originalModel;selectPrice(BigDecimal.ONE,BigDecimal.ONE);}
        tasks.updateStatus(parent.job().taskId(),"UNKNOWN","USAGE_UNKNOWN","首轮仍待核实",clock.instant());
        assertThrows(BusinessException.class,()->ai.quote(parent.user(),parent.project(),new QuoteRequest(CALIBRATION,10L,"high",50L,parent.job().taskId())));
        assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),calibrationChild(parent)));
        assertCounts(parent,1,1);verify(host,times(1)).start(any());
    }
    @Test void resolvedUrlEnvironmentConnectionAndInlineCredentialChangesCannotBorrowEitherParentsRemainder() {
        for(String operation:List.of(OP,CALIBRATION)) {
            var parent=operation.equals(OP)?finishedParent():finishedCalibrationParent();var originalModel=model;
            var request=operation.equals(OP)?child(parent):calibrationChild(parent);var budgetQuote=new QuoteRequest(operation,10L,"high",50L,parent.job().taskId());
            for(var changed:List.of(new SecretResolver.TextCredentials("https://changed.invalid",null,"fixture-unused"),
                    new SecretResolver.TextCredentials("https://fixture.invalid","CHANGED_ENV",null),
                    new SecretResolver.TextCredentials("https://fixture.invalid",null,"changed-fixture-unused"))) {
                routeOverride=changed;var before=credits.account(parent.user()).orElseThrow();
                assertThrows(BusinessException.class,()->ai.quote(parent.user(),parent.project(),budgetQuote));
                assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),request));
                assertEquals(before,credits.account(parent.user()).orElseThrow());assertCounts(parent,1,1);
            }
            routeOverride=null;
            try {
                model=new ModelRow(originalModel.id(),originalModel.code(),originalModel.displayName(),originalModel.kind(),originalModel.protocol(),originalModel.provider(),
                        originalModel.baseUrl(),originalModel.apiKeyEnv(),originalModel.modelId(),originalModel.acceptsImages(),originalModel.reasoningEfforts(),
                        originalModel.contextWindow(),originalModel.maxOutputTokens(),originalModel.inputTypes(),originalModel.maxDurationSeconds(),
                        originalModel.supportsCancel(),originalModel.usageMappingVersion(),originalModel.enabled(),originalModel.isDefault(),originalModel.isDev(),clock.instant(),999L);
                selectPrice(BigDecimal.ONE,BigDecimal.ONE);
                assertThrows(BusinessException.class,()->ai.quote(parent.user(),parent.project(),budgetQuote));
                assertThrows(BusinessException.class,()->ai.run(parent.user(),parent.project(),request));assertCounts(parent,1,1);
            } finally {model=originalModel;selectPrice(BigDecimal.ONE,BigDecimal.ONE);}
            assertEquals(REMAINING,ai.quote(parent.user(),parent.project(),budgetQuote).continuationBudgetMicro());
        }
        verify(host,times(2)).start(any());
    }

    private void selectPrice(BigDecimal input,BigDecimal output) {
        var price=new PriceRow(20,10,1,input,output,BigDecimal.ZERO,BigDecimal.ZERO,null,"private fixture",clock.instant(),true,clock.instant());
        when(catalog.resolve(anyLong(),eq(Kind.TEXT),anyLong())).thenReturn(new Resolved(model,price,"EXPLICIT"));
        when(catalog.model(10)).thenReturn(model);when(catalog.price(20)).thenReturn(price);
    }
    private record Parent(long user,long project,Job job) { }
    private Parent runningParent() {
        long user=user(),project=project(user).id();
        transaction().executeWithoutResult(ignored->{credits.insertAccount(user,clock.instant());credits.adjustAccount(user,100_000_000L,0,0,clock.instant());
            for(long amount:List.of(25_000_000L,75_000_000L))credits.insertBatch(new GeneratedId(),user,"GRANT","reorder-"+project+"-"+amount,amount,false,clock.instant());});
        var source=new LinkedHashMap<String,Object>();source.put("schemaVersion",1);source.put("script","林夏：你好。");source.put("assets",List.of());
        source.put("settings",Map.of("visualStyle","真人写实","inference",Map.of("template","标准分镜","preferredDuration",15)));
        source.put("shots",List.of(Map.of("id","one","title","招呼","prompt","原分镜提示词","imageUrl","/original.png","videoCandidateId",42)));
        source.put("originalStoryboard",Map.of("version",1,"sourceScript","林夏：你好。","rawShots",List.of(Map.of("sceneName","客厅","visual","林夏说话")),"responseText","原分镜回包"));
        documents.insert(project,json.writeValueAsString(source),clock.instant());
        var job=ai.run(user,project,request(project,"first_reorder_"+project,1,null,null));assertEquals("RUNNING",job.status());return new Parent(user,project,job);
    }
    private Parent finishedParent() { var parent=runningParent();chargeAndFinish(parent.job(),FIRST_COST,RAW);assertEquals("SETTLED",auth(parent.job()).status());return parent; }
    private Parent finishedCalibrationParent() {
        long user=user(),project=project(user).id();
        transaction().executeWithoutResult(ignored->{credits.insertAccount(user,clock.instant());credits.adjustAccount(user,100_000_000L,0,0,clock.instant());
            for(long amount:List.of(25_000_000L,75_000_000L))credits.insertBatch(new GeneratedId(),user,"GRANT","calibration-"+project+"-"+amount,amount,false,clock.instant());});
        var source=OriginalCalibrationSourcePolicyTest.source("标准分镜",15);documents.insert(project,json.writeValueAsString(source),clock.instant());
        String key="first_calibration_"+project;
        var frozen=OriginalCalibrationSourcePolicyTest.request(source,Long.toString(project),key,1,null,null);
        var job=ai.run(user,project,new RunRequest(CALIBRATION,1,key,10L,20L,"high",50L,null,null,frozen));chargeAndFinish(job,FIRST_COST,RAW);
        assertEquals("SETTLED",auth(job).status());return new Parent(user,project,job);
    }
    private RunRequest calibrationChild(Parent parent) {
        var value=json.readValue(json.writeValueAsString(parent.job().originalRequest()),MAP);String key="original_calibration_2_"+parent.job().taskId();
        value.put("attempt",2);value.put("parentTaskId",parent.job().taskId());value.put("singleRequestKey",key);value.put("priorResponses",List.of(RAW));
        value.put("system","原 A5 system 第二轮固定纠错\n");value.put("content","原 k5 第二轮完整修正");
        return new RunRequest(CALIBRATION,documents.find(parent.project()).orElseThrow().revision(),key,10L,20L,"high",50L,null,null,value,parent.job().taskId());
    }
    private void chargeAndFinish(Job job,long inputTokens,String raw) {
        var unit=unit(job);var charge=charge(unit,"usage");assertTrue(sdk.authorize(unit,charge).allowed());
        sdk.record(unit,new RecordRequest(charge,new Outcome("settled",1L,new Tokens(inputTokens,0L,0L,0L),null,null,null,"response-"+job.taskId())));
        units.complete(unit,new UnitResult(unit.unitId(),"completed",raw,null,"run-"+job.taskId(),true));assertEquals("SUCCEEDED",tasks.find(job.taskId()).orElseThrow().status());
    }
    private QuoteRequest quote(long parent) { return new QuoteRequest(OP,10L,"high",50L,parent); }
    private RunRequest child(Parent parent) { return request(parent.project(),childKey(parent),2,parent.job().taskId(),RAW); }
    private RunRequest request(long project,String key,int attempt,Long parent,String priorRaw) {
        var source=document(project);var value=new LinkedHashMap<String,Object>();value.put("version",1);value.put("mode","original-reorder-v1");value.put("template","标准分镜");
        value.put("attempt",attempt);value.put("flowKey",attempt==1?key:"first_reorder_"+project);value.put("singleRequestKey",key);
        value.put("system",attempt==1?"原第一轮system\n":"原第二轮纠正system\n");value.put("content",attempt==1?"原第一轮content":"原第二轮content");value.put("maxOutputTokens",8192);value.put("modelId","10");
        value.put("sourceScript",source.get("script"));value.put("sourceAssets",source.get("assets"));value.put("sourceSettings",source.get("settings"));value.put("sourceShots",source.get("shots"));value.put("sourceOriginalState",source.get("originalStoryboard"));
        value.put("targetShotIds",List.of("one"));value.put("priorResponses",attempt==1?List.of():List.of(priorRaw));
        value.put("input",Map.of("project",Map.of("id",Long.toString(project)),"modelId","10","singleRequestKey",key,"targetDuration",15,"targetShotIds",List.of("one")));
        return new RunRequest(OP,1,key,10L,20L,"high",50L,null,null,value,parent);
    }
    private RunRequest change(RunRequest request,Consumer<Map<String,Object>> change) { var value=json.readValue(json.writeValueAsString(request.originalRequest()),MAP);change.accept(value);return new RunRequest(OP,request.expectedRevision(),request.clientRequestId(),request.textModelId(),request.priceVersionId(),request.reasoningEffort(),request.maxPoints(),null,null,value,request.parentTaskId()); }
    private Map<String,Object> document(long project) { return json.readValue(documents.find(project).orElseThrow().documentJson(),MAP); }
    private AgentUnitRow unit(Job job) { return tasks.unitByTask(job.taskId()).orElseThrow(); }
    private Charge charge(AgentUnitRow unit,String suffix) { return new Charge(unit.unitId()+"-"+suffix,"user:"+unit.userId(),"agent","project-"+unit.projectId(),"session-"+unit.unitId(),"run-"+unit.unitId(),"primary","text",model.modelId(),model.protocol(),0L); }
    private AuthorizationRow auth(Job job) { return authorizations.find(tasks.find(job.taskId()).orElseThrow().authorizationId()).orElseThrow(); }
    private String childKey(Parent parent) { return "original_reorder_2_"+parent.job().taskId(); }
    private String fullChildKey(Parent parent) { return "studio:"+parent.project()+":"+childKey(parent); }
    private AuthorizationRow childAuthorization(Parent parent) { return authorizations.findByKey(parent.user(),fullChildKey(parent)).orElseThrow(); }
    private int allocationCount(Job job) { return jdbc.queryForObject("SELECT COUNT(*) FROM reservation_allocation WHERE authorization_id=?",Integer.class,auth(job).id()); }
    private long ledgerCount(long user) { return jdbc.queryForObject("SELECT COUNT(*) FROM credit_ledger WHERE user_id=?",Long.class,user); }
    private void assertClosedAllocations(Job job,long settled,long released) { var values=jdbc.queryForMap("SELECT SUM(reserved_micro) reserved_amount,SUM(settled_micro) settled_amount,SUM(released_micro) released_amount,SUM(reserved_micro-settled_micro-released_micro) open_amount FROM reservation_allocation WHERE authorization_id=?",auth(job).id());assertEquals(CAP,((Number)values.get("reserved_amount")).longValue());assertEquals(settled,((Number)values.get("settled_amount")).longValue());assertEquals(released,((Number)values.get("released_amount")).longValue());assertEquals(0,((Number)values.get("open_amount")).longValue()); }
    private void assertCounts(Parent parent,int authorizationsExpected,int tasksExpected) { assertEquals(authorizationsExpected,jdbc.queryForObject("SELECT COUNT(*) FROM billing_authorization WHERE user_id=?",Integer.class,parent.user()));assertEquals(tasksExpected,jdbc.queryForObject("SELECT COUNT(*) FROM business_task WHERE project_id=?",Integer.class,parent.project()));assertEquals(tasksExpected,jdbc.queryForObject("SELECT COUNT(*) FROM project_studio_ai WHERE project_id=?",Integer.class,parent.project())); }
    private record Attempt(Job job,RuntimeException failure) { }
    private List<Attempt> race(Callable<Job> first,Callable<Job> second) throws Exception {
        var ready=new CountDownLatch(2);var go=new CountDownLatch(1);var requests=List.of(first,second);
        try(var pool=Executors.newFixedThreadPool(2)) {var futures=requests.stream().map(request->pool.submit(()->{ready.countDown();if(!go.await(5,TimeUnit.SECONDS))throw new IllegalStateException("test start gate timed out");try{return new Attempt(request.call(),null);}catch(RuntimeException failure){return new Attempt(null,failure);}})).toList();assertTrue(ready.await(5,TimeUnit.SECONDS));go.countDown();var outcomes=new ArrayList<Attempt>();for(var future:futures)outcomes.add(future.get(15,TimeUnit.SECONDS));return outcomes;}
    }
}
