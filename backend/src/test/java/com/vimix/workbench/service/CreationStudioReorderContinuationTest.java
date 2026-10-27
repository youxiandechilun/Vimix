package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.mapper.BillingMapper;
import com.vimix.credit.model.CreditModels.AllocationRow;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.*;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.model.CreationStudioAiModels.*;
import com.vimix.workbench.model.CreationStudioModels;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

class CreationStudioReorderContinuationTest {
    private static final Instant NOW=Instant.parse("2026-10-27T00:00:00Z");
    private static final String RAW=" \n原始诊断\n{\"repairs\":[]} \n";
    private static final TypeReference<Map<String,Object>> MAP=new TypeReference<>() { };
    private static final class Fixture {
        final JsonMapper json=JsonMapper.builder().build();
        final CreationStudioAiMapper rows=mock(CreationStudioAiMapper.class);
        final CreationStudioMapper documents=mock(CreationStudioMapper.class);
        final ProjectMapper projectRows=mock(ProjectMapper.class);
        final ProjectService projects=mock(ProjectService.class);
        final TaskMapper tasks=mock(TaskMapper.class);
        final TaskCreationService creation=mock(TaskCreationService.class);
        final ModelCatalogService catalog=mock(ModelCatalogService.class);
        final BillingService billing=mock(BillingService.class);
        final BillingMapper billingRows=mock(BillingMapper.class);
        final AgentUnitService units=mock(AgentUnitService.class);
        final Map<Long,TaskRow> taskData=new HashMap<>();final Map<Long,Row> rowData=new HashMap<>();
        final Map<Long,AuthorizationRow> authData=new HashMap<>();final Map<Long,List<AllocationRow>> allocations=new HashMap<>();
        final Map<String,Object> source=new LinkedHashMap<>(Map.of("schemaVersion",1,"script","林夏：你好。","assets",List.of(),
                "settings",Map.of("visualStyle","真人现代短剧"),"shots",List.of(Map.of("id","shot1","prompt","原镜头")),
                "originalStoryboard",Map.of("version",1,"sourceScript","林夏：你好。")));
        final List<BillingService.AuthorizationRequest> authorizations=new ArrayList<>();
        final CreationStudioAiService service;final AtomicLong taskId=new AtomicLong(100),authId=new AtomicLong(79);
        boolean ambiguous;
        Fixture() {
            var transaction=mock(TransactionTemplate.class);
            when(transaction.execute(any())).thenAnswer(call->((TransactionCallback<?>)call.getArgument(0)).doInTransaction(mock(TransactionStatus.class)));
            doAnswer(call->{((Consumer<TransactionStatus>)call.getArgument(0)).accept(mock(TransactionStatus.class));return null;}).when(transaction).executeWithoutResult(any());
            service=new CreationStudioAiService(rows,documents,projectRows,projects,tasks,creation,catalog,billing,units,transaction,json,Clock.fixed(NOW,ZoneOffset.UTC),billingRows);
            var project=new ProjectRow(4,7,null,"SAME_STYLE","NONE","项目","DRAFT",null,null,null,null,null,NOW,NOW);
            when(projects.get(7,4)).thenReturn(project);when(projectRows.lock(4)).thenReturn(Optional.of(project));
            when(documents.find(4)).thenAnswer(call->Optional.of(new CreationStudioModels.Row(4,2,json.writeValueAsString(source),NOW)));
            when(documents.lock(4)).thenAnswer(call->documents.find(4));
            var model=new ModelRow(10,"text","文字模型","TEXT","openai-responses","provider",null,null,"text-model",false,"low,high",128000,16000,"text",null,true,"v1",true,false,false,NOW,null);
            var price=new PriceRow(20,10,1,BigDecimal.ONE,BigDecimal.TEN,BigDecimal.ZERO,BigDecimal.ZERO,null,null,NOW,true,NOW);
            when(catalog.resolve(7,Kind.TEXT,10L)).thenReturn(new Resolved(model,price,"EXPLICIT"));
            when(tasks.find(anyLong())).thenAnswer(call->Optional.ofNullable(taskData.get(call.getArgument(0,Long.class))));
            when(tasks.lockTask(anyLong())).thenAnswer(call->tasks.find(call.getArgument(0)));
            when(tasks.findByKey(eq(7L),anyString())).thenAnswer(call->taskData.values().stream().filter(task->task.idempotencyKey().equals(call.getArgument(1))).findFirst());
            when(rows.find(eq(4L),anyLong())).thenAnswer(call->Optional.ofNullable(rowData.get(call.getArgument(1,Long.class))));
            when(rows.insert(any(),any())).thenAnswer(call->{Row row=call.getArgument(0);rowData.put(row.taskId(),row);return 1;});
            when(rows.result(anyLong(),anyString(),any())).thenAnswer(call->{long id=call.getArgument(0);var row=rowData.get(id);rowData.put(id,new Row(id,4,row.operation(),row.sourceRevision(),row.requestHash(),row.sourceDocument(),call.getArgument(1),NOW,NOW));return 1;});
            doAnswer(call->{long id=taskId.incrementAndGet();((GeneratedId)call.getArgument(0)).setId(id);TaskRow task=call.getArgument(1);taskData.put(id,copy(task,id,task.status(),null,null));return null;}).when(creation).create(any(),any(),any());
            when(tasks.updateStatus(anyLong(),anyString(),nullable(String.class),nullable(String.class),any())).thenAnswer(call->{long id=call.getArgument(0);taskData.put(id,copy(taskData.get(id),id,call.getArgument(1),call.getArgument(2),call.getArgument(3)));return 1;});
            when(billing.authorize(any())).thenAnswer(call->{BillingService.AuthorizationRequest request=call.getArgument(0);authorizations.add(request);
                var old=authData.values().stream().filter(auth->auth.idempotencyKey().equals(request.idempotencyKey())).findFirst();if(old.isPresent())return old.get();
                long id=authId.incrementAndGet();var auth=new AuthorizationRow(id,7,request.idempotencyKey(),"STUDIO",4L,null,null,10,20,request.maxMicro(),0,0,"RESERVED",0,0,BigDecimal.ZERO,false,NOW);authData.put(id,auth);return auth;});
            when(billing.lockAuthorization(anyLong())).thenAnswer(call->authData.get(call.getArgument(0,Long.class)));
            when(billingRows.allocations(anyLong())).thenAnswer(call->allocations.get(call.getArgument(0,Long.class)));
            when(tasks.unitByTask(anyLong())).thenAnswer(call->ambiguous?Optional.of(unit(call.getArgument(0))):Optional.empty());
            when(units.resolveTextRouteProof(any())).thenReturn(new AgentUnitService.TextRouteProof("https://fixture.invalid",null,null,null));
            when(units.start(any())).thenAnswer(call->{if(ambiguous)throw new RuntimeException("lost acknowledgement");return "unit";});
        }
        Map<String,Object> freeze() {
            var result=new LinkedHashMap<String,Object>();result.put("version",1);result.put("mode","original-reorder-v1");result.put("attempt",1);
            result.put("template","标准分镜");result.put("modelId","10");result.put("system","原R5 system");result.put("content","原R5 content");
            result.put("singleRequestKey","first_request_001");result.put("flowKey","first_request_001");result.put("priorResponses",List.of());
            result.put("sourceScript",source.get("script"));result.put("sourceAssets",source.get("assets"));result.put("sourceSettings",source.get("settings"));
            result.put("sourceShots",source.get("shots"));result.put("sourceOriginalState",source.get("originalStoryboard"));result.put("targetShotIds",List.of("shot1"));
            result.put("input",Map.of("project",Map.of("id","4"),"modelId","10","singleRequestKey","first_request_001","indices",List.of(0)));
            return result;
        }
        Job parent(long settled,String authStatus) {
            var job=service.run(7,4,new RunRequest("ORIGINAL_STORYBOARD_REORDER",2,"first_request_001",10L,20L,"high",50L,null,null,freeze()));
            service.complete(unit(job.taskId()),taskData.get(job.taskId()),new UnitResult("unit","completed",RAW,null,"run",true));
            long id=taskData.get(job.taskId()).authorizationId();var old=authData.get(id);
            authData.put(id,new AuthorizationRow(id,7,old.idempotencyKey(),"STUDIO",4L,null,null,10,20,50_000_000,0,0,authStatus,settled,0,BigDecimal.valueOf(settled,6),false,NOW));
            allocations.put(id,List.of(new AllocationRow(1,id,9,50_000_000,settled,50_000_000-settled)));
            return service.get(7,4,job.taskId());
        }
        RunRequest child(long parent) {
            var original=json.readValue(json.writeValueAsString(rowData.get(parent).sourceDocument()==null?Map.of():json.readValue(rowData.get(parent).sourceDocument(),MAP).get("originalRequest")),MAP);
            String key="original_reorder_2_"+parent;original.put("attempt",2);original.put("singleRequestKey",key);original.put("priorResponses",List.of(RAW));
            original.put("system","原yC第2轮system");original.put("content","原yC纠错content");
            var input=new LinkedHashMap<>((Map<String,Object>)original.get("input"));input.put("singleRequestKey",key);original.put("input",input);
            return new RunRequest("ORIGINAL_STORYBOARD_REORDER",2,key,10L,20L,"high",50L,null,null,original,parent);
        }
    }
    private static AgentUnitRow unit(long task) {return new AgentUnitRow("unit",7,task,4L,"STUDIO","hash","COMPLETED",null,null,null,null,null,null,null,false,null,NOW,NOW);}
    private static TaskRow copy(TaskRow task,long id,String status,String code,String message) {return new TaskRow(id,task.userId(),task.projectId(),task.messageId(),task.taskType(),status,task.idempotencyKey(),task.planVersionId(),task.referenceVideoId(),task.authorizationId(),task.modelConfigId(),task.priceVersionId(),task.progressDone(),task.progressTotal(),task.sdkUnitId(),task.sdkRunId(),code,message,task.isDev(),NOW,NOW);}

    @Test void quoteAndActualChildAuthorizationUseExactRemainingMicroAndServerDerivedIdentity() {
        var f=new Fixture();var parent=f.parent(1_234_567,"SETTLED");
        var quote=f.service.quote(7,4,new QuoteRequest("ORIGINAL_STORYBOARD_REORDER",null,null,null,parent.taskId()));
        assertEquals(48_765_433,quote.continuationBudgetMicro());assertEquals(parent.taskId(),quote.parentTaskId());assertEquals("original_reorder_2_101",quote.continuationRequestId());assertEquals(50,quote.maxPoints());
        assertEquals(10,quote.textModelId());assertEquals(20,quote.priceVersionId());assertEquals("high",quote.reasoningEffort());
        var request=f.child(parent.taskId());var job=f.service.run(7,4,request);
        assertEquals(parent.taskId(),job.parentTaskId());assertEquals(48_765_433,f.authorizations.getLast().maxMicro());
        assertEquals("studio:4:original_reorder_2_101",f.authorizations.getLast().idempotencyKey());
        var capture=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(f.units,times(2)).start(capture.capture());
        assertEquals(request.originalRequest().get("system"),capture.getValue().instructions());assertTrue(capture.getValue().exactInstructions());
        assertTrue(f.rowData.get(job.taskId()).sourceDocument().contains("firstSettledMicro"));
    }
    @Test void childReplaysExistingUnknownTaskWithoutReauthorizingEvenAfterSourceAndPriceChange() {
        var f=new Fixture();var parent=f.parent(35,"SETTLED");f.ambiguous=true;var request=f.child(parent.taskId());
        var child=f.service.run(7,4,request);assertEquals("UNKNOWN",child.status());
        f.source.put("script","后来改稿");when(f.catalog.resolve(anyLong(),any(),any())).thenThrow(new AssertionError("Replay must not select again"));
        assertEquals(child.taskId(),f.service.run(7,4,request).taskId());assertEquals(2,f.authorizations.size());verify(f.units,times(2)).start(any());
        var changed=new LinkedHashMap<>(request.originalRequest());changed.put("content","新消息");
        assertThrows(BusinessException.class,()->f.service.run(7,4,new RunRequest(request.operation(),2,request.clientRequestId(),10L,20L,"high",50L,null,null,changed,parent.taskId())));
    }
    @Test void unsealedOrUnknownParentCannotReserveAnySecondBudget() {
        for(String state:List.of("RECONCILING","AWAITING_USAGE","RUNNING","RESERVED")) {
            var f=new Fixture();var parent=f.parent(0,state);
            assertThrows(BusinessException.class,()->f.service.quote(7,4,new QuoteRequest("ORIGINAL_STORYBOARD_REORDER",10L,"high",50L,parent.taskId())));
            assertThrows(BusinessException.class,()->f.service.run(7,4,f.child(parent.taskId())));assertEquals(1,f.authorizations.size());
        }
        var f=new Fixture();var parent=f.parent(0,"RELEASED");var task=f.taskData.get(parent.taskId());f.taskData.put(task.id(),copy(task,task.id(),"UNKNOWN",null,null));
        assertThrows(BusinessException.class,()->f.service.run(7,4,f.child(parent.taskId())));assertEquals(1,f.authorizations.size());
    }
    @Test void parentIdentitySourceModelPriceEffortAndRawReplyAreCheckedBeforeChildAuthorization() {
        for(String mutation:List.of("raw","flow","input","source","effort","price","budget","key")) {
            var f=new Fixture();var parent=f.parent(1_234_567,"SETTLED");var request=f.child(parent.taskId());var original=request.originalRequest();
            if(mutation.equals("raw"))original.put("priorResponses",List.of(RAW.trim()));
            if(mutation.equals("flow"))original.put("flowKey","another_flow");
            if(mutation.equals("input"))((Map<String,Object>)original.get("input")).put("indices",List.of(1));
            if(mutation.equals("source"))f.source.put("shots",List.of(Map.of("id","changed")));
            var changed=new RunRequest(request.operation(),2,mutation.equals("key")?"client_invented_key":request.clientRequestId(),10L,
                    mutation.equals("price")?21L:20L,mutation.equals("effort")?"low":"high",mutation.equals("budget")?51L:50L,null,null,original,parent.taskId());
            assertThrows(BusinessException.class,()->f.service.run(7,4,changed),mutation);assertEquals(1,f.authorizations.size(),mutation);
        }
    }
    @Test void secondPhaseCannotBecomeAParentAndReservedServerKeysCannotBeUsedForFreshRequests() {
        var f=new Fixture();var parent=f.parent(35,"SETTLED");var child=f.service.run(7,4,f.child(parent.taskId()));
        assertThrows(BusinessException.class,()->f.service.quote(7,4,new QuoteRequest("ORIGINAL_STORYBOARD_REORDER",10L,"high",50L,child.taskId())));
        assertThrows(BusinessException.class,()->f.service.run(7,4,new RunRequest("ASSETS",2,"original_reorder_2_999",10L,20L,"high",50L)));
        assertThrows(BusinessException.class,()->f.service.quote(7,4,new QuoteRequest("ASSETS",10L,"high",50L,parent.taskId())));assertEquals(2,f.authorizations.size());
    }
    @Test void zeroRemainingOrIncompleteAllocationEvidenceNeverRoundsUpOrReopensTheParent() {
        var exhausted=new Fixture();var parent=exhausted.parent(50_000_000,"SETTLED");
        assertEquals(ErrorCode.CREDIT_INSUFFICIENT,assertThrows(BusinessException.class,()->exhausted.service.run(7,4,exhausted.child(parent.taskId()))).code());
        var f=new Fixture();var p=f.parent(1_234_567,"SETTLED");f.allocations.put(80L,List.of(new AllocationRow(1,80,9,50_000_000,1_234_567,0)));
        assertThrows(BusinessException.class,()->f.service.run(7,4,f.child(p.taskId())));assertEquals(1,f.authorizations.size());
    }
    @Test void closedZeroCostParentKeepsOriginalCapAndHistoricalMissingContextCannotGuessEffort() {
        var f=new Fixture();var parent=f.parent(0,"RELEASED");
        var quote=f.service.quote(7,4,new QuoteRequest("ORIGINAL_STORYBOARD_REORDER",999L,"invented",1L,parent.taskId()));
        assertEquals(50_000_000,quote.continuationBudgetMicro());assertEquals(10,quote.textModelId());assertEquals("high",quote.reasoningEffort());assertEquals(50,quote.maxPoints());
        var row=f.rowData.get(parent.taskId());var historical=f.json.readValue(row.sourceDocument(),MAP);historical.remove("originalReorderContext");
        f.rowData.put(row.taskId(),new Row(row.taskId(),row.projectId(),row.operation(),row.sourceRevision(),row.requestHash(),f.json.writeValueAsString(historical),row.resultJson(),NOW,NOW));
        assertThrows(BusinessException.class,()->f.service.quote(7,4,new QuoteRequest("ORIGINAL_STORYBOARD_REORDER",null,null,null,parent.taskId())));
        assertEquals(1,f.authorizations.size());
    }
    @Test void historicalMissingResolvedConnectionProofIsReadOnlyAndCannotExpandTheBudget() {
        var f=new Fixture();var parent=f.parent(35,"SETTLED");var row=f.rowData.get(parent.taskId());
        var source=f.json.readValue(row.sourceDocument(),MAP);((Map<String,Object>)source.get("originalReorderContext")).remove("resolvedRouteProof");
        f.rowData.put(row.taskId(),new Row(row.taskId(),row.projectId(),row.operation(),row.sourceRevision(),row.requestHash(),f.json.writeValueAsString(source),row.resultJson(),NOW,NOW));
        assertEquals(parent.taskId(),f.service.get(7,4,parent.taskId()).taskId());
        assertEquals(parent.taskId(),f.service.run(7,4,new RunRequest("ORIGINAL_STORYBOARD_REORDER",2,"first_request_001",10L,20L,"high",50L,null,null,f.freeze())).taskId());
        assertThrows(BusinessException.class,()->f.service.quote(7,4,new QuoteRequest("ORIGINAL_STORYBOARD_REORDER",null,null,null,parent.taskId())));
        assertThrows(BusinessException.class,()->f.service.run(7,4,f.child(parent.taskId())));assertEquals(1,f.authorizations.size());verify(f.units,times(1)).start(any());
    }
    @Test void optionalParentFieldsPreserveLegacyRequestQuoteAndJobJsonAndRoundTripNewChildMetadata() {
        var f=new Fixture();
        assertEquals("{\"operation\":\"ASSETS\",\"textModelId\":10,\"reasoningEffort\":\"high\",\"maxPoints\":50}",f.json.writeValueAsString(new QuoteRequest("ASSETS",10L,"high",50L)));
        var legacy=new RunRequest("ASSETS",2,"legacy_request_001",10L,20L,"high",50L);
        assertFalse(f.json.readTree(f.json.writeValueAsString(legacy)).has("parentTaskId"));
        var ordinary=f.service.quote(7,4,new QuoteRequest("ASSETS",10L,"high",50L));var ordinaryJson=f.json.readTree(f.json.writeValueAsString(ordinary));
        for(String key:List.of("parentTaskId","continuationRequestId","continuationBudgetMicro"))assertFalse(ordinaryJson.has(key),key);
        var parent=f.parent(35,"SETTLED");assertFalse(f.json.readTree(f.json.writeValueAsString(parent)).has("parentTaskId"));
        var request=f.child(parent.taskId());assertEquals(parent.taskId(),f.json.readValue(f.json.writeValueAsString(request),RunRequest.class).parentTaskId());
        var child=f.service.run(7,4,request);assertEquals(parent.taskId(),f.json.readTree(f.json.writeValueAsString(child)).path("parentTaskId").asLong());
    }
}
