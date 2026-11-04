package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.*;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.*;
import com.vimix.workbench.model.CreationStudioAiModels.*;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

class CreationStudioAiServiceTest {
    private final Instant now=Instant.parse("2026-10-27T00:00:00Z");
    private final JsonMapper json=JsonMapper.builder().build();
    private CreationStudioAiMapper rows;
    private CreationStudioMapper documents;
    private ProjectMapper projectRows;
    private ProjectService projects;
    private TaskMapper tasks;
    private TaskCreationService creation;
    private ModelCatalogService catalog;
    private BillingService billing;
    private AgentUnitService units;
    private CreationStudioAiService service;
    private AtomicReference<TaskRow> task;
    private AtomicReference<Row> saved;
    private String document;
    private static final RunRequest REQUEST=new RunRequest("ASSETS",2,"request_test_1",10L,20L,"high",30L);

    @BeforeEach void setup() {
        rows=mock(CreationStudioAiMapper.class);documents=mock(CreationStudioMapper.class);projectRows=mock(ProjectMapper.class);
        projects=mock(ProjectService.class);tasks=mock(TaskMapper.class);creation=mock(TaskCreationService.class);
        catalog=mock(ModelCatalogService.class);billing=mock(BillingService.class);units=mock(AgentUnitService.class);
        var transaction=mock(TransactionTemplate.class);
        when(transaction.execute(any())).thenAnswer(call->((TransactionCallback<?>)call.getArgument(0)).doInTransaction(mock(TransactionStatus.class)));
        doAnswer(call->{((java.util.function.Consumer<TransactionStatus>)call.getArgument(0)).accept(mock(TransactionStatus.class));return null;})
                .when(transaction).executeWithoutResult(any());
        service=new CreationStudioAiService(rows,documents,projectRows,projects,tasks,creation,catalog,billing,units,transaction,json,Clock.fixed(now,ZoneOffset.UTC));
        var project=new ProjectRow(4,7,null,"SAME_STYLE","NONE","剧本", "DRAFT",null,null,null,null,null,now,now);
        when(projects.get(7,4)).thenReturn(project);when(projectRows.lock(4)).thenReturn(Optional.of(project));
        document=json.writeValueAsString(Map.of("schemaVersion",1,"script","林夏拿起信。","assets",List.of(),"settings",Map.of()));
        var source=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,document,now);
        when(documents.find(4)).thenReturn(Optional.of(source));when(documents.lock(4)).thenReturn(Optional.of(source));
        var model=new ModelRow(10,"text","文字模型","TEXT","openai-responses","provider",null,null,"text-model",false,
                "high",128000,16000,"text",null,true,"v1",true,false,false,now,null);
        var price=new PriceRow(20,10,1,BigDecimal.ONE,BigDecimal.TEN,BigDecimal.ZERO,BigDecimal.ZERO,null,null,now,true,now);
        when(catalog.resolve(7,Kind.TEXT,10L)).thenReturn(new Resolved(model,price,"EXPLICIT"));
        var authorization=new AuthorizationRow(80,7,"studio:4:request_test_1","STUDIO",4L,null,null,
                10,20,30000000,0,0,"RESERVED",0,0,BigDecimal.ZERO,false,now);
        when(billing.authorize(any())).thenReturn(authorization);
        when(billing.lockAuthorization(80)).thenReturn(authorization);
        task=new AtomicReference<>();saved=new AtomicReference<>();
        when(tasks.findByKey(eq(7L),anyString())).thenAnswer(call->Optional.ofNullable(task.get()).filter(t->t.idempotencyKey().equals(call.getArgument(1))));
        when(tasks.find(42)).thenAnswer(call->Optional.ofNullable(task.get()));
        when(tasks.lockTask(42)).thenAnswer(call->Optional.ofNullable(task.get()));
        when(rows.find(4,42)).thenAnswer(call->Optional.ofNullable(saved.get()));
        when(rows.insert(any(),any())).thenAnswer(call->{saved.set(call.getArgument(0));return 1;});
        doAnswer(call->{((GeneratedId)call.getArgument(0)).setId(42L);TaskRow value=call.getArgument(1);
            task.set(copy(value,"RUNNING",null,null));return null;}).when(creation).create(any(),any(),any());
        when(tasks.updateStatus(eq(42L),anyString(),nullable(String.class),nullable(String.class),any())).thenAnswer(call->{
            task.set(copy(task.get(),call.getArgument(1),call.getArgument(2),call.getArgument(3)));return 1;});
    }

    @Test void quotingShowsActualSelectionAndBudgetWithoutAuthorizationOrModelCall() {
        var quote=service.quote(7,4,new QuoteRequest("ASSETS",10L,"high",30L));
        assertEquals(20,quote.priceVersionId());assertEquals(30,quote.maxPoints());assertEquals("文字模型",quote.modelName());
        assertEquals(BigDecimal.TEN,quote.rateOutput());verifyNoInteractions(billing,units,creation);
    }
    @Test void screenplayCreationFreezesBriefAndDraftUsesExistingIdempotencyAndNeverWritesUserScript(){
        var video=new ModelRow(11,"video","6秒视频模型","VIDEO","grok-video","provider",null,null,"video",true,
                null,null,null,"text,image",6,false,"v1",true,false,false,now,null);
        when(catalog.resolve(7,Kind.VIDEO,null)).thenReturn(new Resolved(video,null,"PREFERENCE"));
        String sourceJson=json.writeValueAsString(Map.of("schemaVersion",1,"script","","scriptDraft","用户正在编辑的旧草稿", "scriptBrief",CreationStudioScriptPolicyTest.brief(),
                "scriptProductionBudget",Map.of("maxShotDurationSeconds",999),
                "assets",List.of(Map.of("id","unused","kind","prop","name","旧素材","imageUrl","https://unused.invalid/image"))));
        var source=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,sourceJson,now);
        when(documents.find(4)).thenReturn(Optional.of(source));when(documents.lock(4)).thenReturn(Optional.of(source));
        var request=new RunRequest("SCRIPT_CREATE",2,"request_test_1",10L,20L,"high",30L);
        var quote=service.quote(7,4,new QuoteRequest("SCRIPT_CREATE",10L,"high",30L));assertEquals("SCRIPT_CREATE",quote.operation());
        var job=service.run(7,4,request);assertEquals("",job.sourceScript());assertEquals("用户正在编辑的旧草稿",job.sourceScriptDraft());
        assertEquals(CreationStudioScriptPolicyTest.brief(),job.scriptBrief());
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        var input=json.readTree(start.getValue().text());
        assertTrue(input.has("scriptBrief"));assertFalse(start.getValue().text().contains("unused.invalid"));
        var budget=input.path("scriptProductionBudget");
        assertEquals(60,budget.path("targetDurationSeconds").asInt());assertEquals(6,budget.path("maxShotDurationSeconds").asInt());
        assertEquals(10,budget.path("minimumShotCount").asInt());
        assertEquals(4.2,budget.path("maximumDialogueCharactersPerSecond").asDouble());
        assertTrue(budget.path("videoCapabilityKnown").asBoolean());
        assertTrue(start.getValue().instructions().contains("影视编剧"));assertTrue(start.getValue().tools().isEmpty());
        assertEquals(CreationStudioOutputSchema.forOperation("SCRIPT_CREATE"),start.getValue().outputSchema());
        assertTrue(start.getValue().instructions().contains("submit_result"));
        assertEquals(job.taskId(),service.run(7,4,request).taskId());verify(billing,times(1)).authorize(notNull());verify(units,times(1)).start(any());
        verify(documents,never()).insert(anyLong(),anyString(),any());verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void invalidScreenplayBriefCannotReserveBudgetOrLaunchModel(){
        var brief=CreationStudioScriptPolicyTest.brief();brief.put("characterCount",200);
        var source=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(Map.of("script","","scriptBrief",brief)),now);
        when(documents.find(4)).thenReturn(Optional.of(source));when(documents.lock(4)).thenReturn(Optional.of(source));
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("SCRIPT_CREATE",2,"request_test_1",10L,20L,"high",30L)));
        verifyNoInteractions(billing,units,creation);
    }
    @Test void ideaRecommendationHasSeparateTaskAndPreservesFrozenBriefAndUserDraftWithoutImages(){
        var brief=CreationStudioScriptPolicyTest.brief();brief.put("characters","");brief.put("scenes","");brief.put("props","");brief.put("dialogueStyle","");
        var source=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(Map.of("script","","scriptDraft","尚未确认的草稿","scriptBrief",brief)),now);
        when(documents.find(4)).thenReturn(Optional.of(source));when(documents.lock(4)).thenReturn(Optional.of(source));
        var quote=service.quote(7,4,new QuoteRequest("SCRIPT_RECOMMEND",10L,"high",30L));assertEquals("SCRIPT_RECOMMEND",quote.operation());
        var request=new RunRequest("SCRIPT_RECOMMEND",2,"request_test_1",10L,20L,"high",30L);var job=service.run(7,4,request);
        assertEquals(brief,job.scriptBrief());assertEquals("尚未确认的草稿",job.sourceScriptDraft());assertEquals("SCRIPT_RECOMMEND",job.operation());
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertTrue(start.getValue().text().contains("SCRIPT_RECOMMEND"));assertTrue(start.getValue().instructions().contains("等待用户调整后再创作剧本"));assertTrue(start.getValue().tools().isEmpty());
        assertEquals(CreationStudioOutputSchema.forOperation("SCRIPT_RECOMMEND"),start.getValue().outputSchema());
        assertEquals(job.taskId(),service.run(7,4,request).taskId());verify(billing,times(1)).authorize(notNull());verify(units,times(1)).start(any());
        verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void nullableTargetPreservesLegacyRequestBytesAndNewTargetsAffectHash() {
        String legacy="{\"operation\":\"ASSETS\",\"expectedRevision\":2,\"clientRequestId\":\"request_test_1\",\"textModelId\":10,\"priceVersionId\":20,\"reasoningEffort\":\"high\",\"maxPoints\":30}";
        assertEquals(legacy,json.writeValueAsString(REQUEST));
        assertEquals(legacy,json.writeValueAsString(new RunRequest("ASSETS",2,"request_test_1",10L,20L,"high",30L,null)));
        assertEquals(legacy,json.writeValueAsString(new RunRequest("ASSETS",2,"request_test_1",10L,20L,"high",30L,null,null)));
        assertEquals(legacy,json.writeValueAsString(new RunRequest("ASSETS",2,"request_test_1",10L,20L,"high",30L,null,null,null)));
        assertNotEquals(json.writeValueAsString(new RunRequest("ASSET_DESCRIPTION",2,"request_test_1",10L,20L,"high",30L,"a")),
                json.writeValueAsString(new RunRequest("ASSET_DESCRIPTION",2,"request_test_1",10L,20L,"high",30L,"b")));
    }
    @Test void singleDescriptionFreezesOnlyTheSelectedTargetAndReplaysOriginalTask() {
        String sourceJson=json.writeValueAsString(Map.of("schemaVersion",1,"script","林夏拿起信。","assets",List.of(
                Map.of("id","actor","kind","character","name"," 林夏 ","description"," 用户描述 ","imageUrl","/original.png","assetId",12),
                Map.of("id","letter","kind","prop","name","信","description","信封")),"settings",Map.of("visualStyle","水彩")));
        var source=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,sourceJson,now);
        when(documents.find(4)).thenReturn(Optional.of(source));when(documents.lock(4)).thenReturn(Optional.of(source));
        var request=new RunRequest("ASSET_DESCRIPTION",2,"request_test_1",10L,20L,"high",30L,"actor");
        var job=service.run(7,4,request);
        assertEquals(new DescriptionTarget("actor","character"," 林夏 "," 用户描述 "),job.targetAsset());
        assertTrue(saved.get().sourceDocument().contains("targetAsset"));assertNull(job.result());
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertTrue(start.getValue().text().contains("targetAsset"));assertTrue(start.getValue().tools().isEmpty());
        assertEquals(job.taskId(),service.run(7,4,request).taskId());
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ASSET_DESCRIPTION",2,"request_test_1",10L,20L,"high",30L,"letter")));
        verify(billing,times(1)).authorize(notNull());verify(units,times(1)).start(any());verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void missingDescriptionTargetFailsBeforeAnyAuthorization() {
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ASSET_DESCRIPTION",2,"request_test_1",10L,20L,"high",30L)));
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ASSET_DESCRIPTION",2,"request_test_1",10L,20L,"high",30L,"missing")));
        verifyNoInteractions(billing,units,creation);
    }
    @Test void fixedAssetDescriptionCannotBeOptimizedWithoutExplicitUnlock() {
        String sourceJson=json.writeValueAsString(Map.of("script","林夏拿起信。","assets",List.of(Map.of(
                "id","actor","kind","character","name","林夏","description","原外观","identityLocked",true)),"settings",Map.of()));
        var source=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,sourceJson,now);
        when(documents.find(4)).thenReturn(Optional.of(source));when(documents.lock(4)).thenReturn(Optional.of(source));
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ASSET_DESCRIPTION",2,"request_test_1",10L,20L,"high",30L,"actor")));
        verifyNoInteractions(billing,units,creation);
    }
    @Test void originalSingleDescriptionPreservesLockedTargetExactMessagesAndRawReplyWithoutASecondCall() {
        var source=OriginalAssetDescriptionRequestTest.source("character");String sourceJson=json.writeValueAsString(source);
        var stored=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,sourceJson,now);
        when(documents.find(4)).thenReturn(Optional.of(stored));when(documents.lock(4)).thenReturn(Optional.of(stored));
        var frozen=OriginalAssetDescriptionRequestTest.request(source);
        var request=new RunRequest("ORIGINAL_ASSET_DESCRIPTION",2,"request_test_1",10L,20L,"high",30L,"actor",null,frozen);
        var job=service.run(7,4,request);assertEquals(new DescriptionTarget("actor","character"," 原目标 "," 原描述 "),job.targetAsset());
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertEquals(frozen.get("system"),start.getValue().instructions());assertEquals(frozen.get("content"),start.getValue().text());assertNull(start.getValue().outputSchema());
        assertEquals(8192,start.getValue().maxOutputTokens());assertTrue(start.getValue().exactInstructions());assertNull(start.getValue().expectedRouteProof());
        String raw=" \n{\"characters\":[ 未闭合原描述回包";service.complete(unit(),task.get(),new UnitResult("u","completed",raw,null,"run1",true));
        var reply=ArgumentCaptor.forClass(String.class);verify(rows).result(eq(42L),reply.capture(),any());assertEquals(raw,json.readTree(reply.getValue()).path("originalResponse").asString());
        assertEquals(job.taskId(),service.run(7,4,request).taskId());verify(units,times(1)).start(any());verify(billing,times(1)).authorize(notNull());
        verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void originalDescriptionRunBindsTargetProjectModelKeyAndRejectsAnyParentBeforeAuthorization() {
        var source=OriginalAssetDescriptionRequestTest.source("character");var stored=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(source),now);
        when(documents.find(4)).thenReturn(Optional.of(stored));when(documents.lock(4)).thenReturn(Optional.of(stored));
        var frozen=OriginalAssetDescriptionRequestTest.request(source);
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ORIGINAL_ASSET_DESCRIPTION",2,"request_test_1",10L,20L,"high",30L,"missing",null,frozen)));
        for(String field:List.of("modelId","singleRequestKey")) {
            var changed=OriginalAssetDescriptionRequestTest.copy(frozen);changed.put(field,field.equals("modelId")?"11":"changed_request");
            assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ORIGINAL_ASSET_DESCRIPTION",2,"request_test_1",10L,20L,"high",30L,"actor",null,changed)));
        }
        var changed=OriginalAssetDescriptionRequestTest.copy(frozen);((Map<String,Object>)((Map<?,?>)changed.get("input")).get("project")).put("id","5");
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ORIGINAL_ASSET_DESCRIPTION",2,"request_test_1",10L,20L,"high",30L,"actor",null,changed)));
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ORIGINAL_ASSET_DESCRIPTION",2,"request_test_1",10L,20L,"high",30L,"actor",null,frozen,42L)));
        assertThrows(BusinessException.class,()->service.quote(7,4,new QuoteRequest("ORIGINAL_ASSET_DESCRIPTION",10L,"high",30L,42L)));
        verifyNoInteractions(billing,units,creation);
    }
    @Test void auditFreezesCompleteAssetSnapshotAndSendsExplicitSourceRowCoverage() {
        var asset=Map.of("id","actor","kind","character","name","林夏","description","原外观","imageUrl","/original.png","assetId",12,"identityLocked",true);
        String sourceJson=json.writeValueAsString(Map.of("script","林夏拿起信。\n\n林夏坐下。","assets",List.of(asset),"settings",Map.of()));
        var source=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,sourceJson,now);
        when(documents.find(4)).thenReturn(Optional.of(source));when(documents.lock(4)).thenReturn(Optional.of(source));
        Job job=service.run(7,4,new RunRequest("ASSET_AUDIT",2,"request_test_1",10L,20L,"high",30L));
        assertEquals(json.readTree(json.writeValueAsString(List.of(asset))),json.readTree(json.writeValueAsString(job.sourceAssets())));
        assertNull(job.targetShots());assertNull(job.targetAsset());
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertEquals(2,json.readTree(start.getValue().text()).path("sourceRows").size());
        assertTrue(start.getValue().instructions().contains("propChecks"));
        verify(billing,times(1)).authorize(notNull());verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void targetedRefinementFreezesExactTargetsInAuthoringOrderAndDoesNotTrustImportedMetadata() {
        var first=Map.of("id","first","prompt","原始手写要求","imageUrl","/first.png","durationSeconds",5,"timeline",List.of(Map.of("sourceBeatId","beat-1","sourceStart",0,"sourceEnd",3)));
        var second=Map.of("id","second","prompt","另一镜的手写要求","durationSeconds",5,"timeline",List.of(Map.of("sourceBeatId","beat-1","sourceStart",3,"sourceEnd",7)));
        var sourceJson=json.writeValueAsString(Map.of("script","林夏：请拿起这封信。","analysedScript","林夏：请拿起这封信。","storyboardSourceScript","林夏：请拿起这封信。",
                "assets",List.of(),"settings",Map.of(),"beats",CompatibleStoryboardPolicy.canonicalBeats("林夏：请拿起这封信。"),"shots",List.of(first,second),"targetShots",List.of(Map.of("id","forged"))));
        var source=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,sourceJson,now);
        when(documents.find(4)).thenReturn(Optional.of(source));when(documents.lock(4)).thenReturn(Optional.of(source));
        var request=new RunRequest("STORYBOARD_REFINE",2,"request_test_1",10L,20L,"high",30L,null,List.of("second","first"));
        var job=service.run(7,4,request);assertEquals(List.of("first","second"),job.targetShots().stream().map(item->item.get("id")).toList());
        assertEquals("原始手写要求",job.targetShots().getFirst().get("prompt"));assertEquals("/first.png",job.targetShots().getFirst().get("imageUrl"));
        assertEquals(job.taskId(),service.run(7,4,request).taskId());
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("STORYBOARD_REFINE",2,"request_test_1",10L,20L,"high",30L,null,List.of("first"))));
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertEquals(2,json.readTree(start.getValue().text()).path("targetShots").size());verify(billing,times(1)).authorize(notNull());
    }
    @Test void invalidRefinementRangeAndOtherOperationTargetInjectionFailBeforeAuthorization() {
        for(List<String> ids:List.of(List.<String>of(),List.of("same","same"),List.of("missing")))
            assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("STORYBOARD_REFINE",2,"request_test_1",10L,20L,"high",30L,null,ids)));
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("STORYBOARD_REFINE",2,"request_test_1",10L,20L,"high",30L)));
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ASSET_AUDIT",2,"request_test_1",10L,20L,"high",30L,null,List.of("first"))));
        verifyNoInteractions(billing,units,creation);
    }
    @Test void storyboardFreezesConfiguredVideoCapabilityWithoutAuthorizingVideoGeneration() {
        var video=new ModelRow(11,"video","6秒视频模型","VIDEO","grok-video","provider",null,null,"video",true,
                null,null,null,"text,image",6,false,"v1",true,false,false,now,null);
        when(catalog.resolve(7,Kind.VIDEO,null)).thenReturn(new Resolved(video,null,"PREFERENCE"));
        String original=json.writeValueAsString(Map.of("script","林夏拿起信。","analysedScript","林夏拿起信。","beats",CompatibleStoryboardPolicy.canonicalBeats("林夏拿起信。"),
                "assets",List.of(),"settings",Map.of("durationSeconds",15)));
        var source=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,original,now);
        when(documents.find(4)).thenReturn(Optional.of(source));when(documents.lock(4)).thenReturn(Optional.of(source));
        service.run(7,4,new RunRequest("STORYBOARD",2,"request_test_1",10L,20L,"high",30L));
        assertEquals(6,json.readTree(saved.get().sourceDocument()).path("storyboardVideoLimitSeconds").asInt());
        assertEquals(15,json.readTree(saved.get().sourceDocument()).path("settings").path("durationSeconds").asInt());
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertEquals(6,json.readTree(start.getValue().text()).path("settings").path("durationSeconds").asInt());
        assertEquals(6,json.readTree(start.getValue().text()).path("maxShotDurationSeconds").asInt());
        assertEquals(CreationStudioOutputSchema.forOperation("STORYBOARD"),start.getValue().outputSchema());
        var authorization=ArgumentCaptor.forClass(BillingService.AuthorizationRequest.class);verify(billing).authorize(authorization.capture());
        assertEquals("STUDIO",authorization.getValue().purpose());assertEquals(10,authorization.getValue().modelConfigId());
    }
    @Test void unavailableVideoModelDoesNotBlockTextStoryboardingOrTrustClientCapabilityMetadata() {
        when(catalog.resolve(7,Kind.VIDEO,null)).thenThrow(new BusinessException(ErrorCode.MODEL_UNAVAILABLE,"未配置视频模型"));
        String original=json.writeValueAsString(Map.of("script","林夏拿起信。","analysedScript","林夏拿起信。","beats",CompatibleStoryboardPolicy.canonicalBeats("林夏拿起信。"),
                "assets",List.of(),"settings",Map.of("durationSeconds",15),"storyboardVideoLimitSeconds",1));
        var source=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,original,now);
        when(documents.find(4)).thenReturn(Optional.of(source));when(documents.lock(4)).thenReturn(Optional.of(source));
        assertEquals("RUNNING",service.run(7,4,new RunRequest("STORYBOARD",2,"request_test_1",10L,20L,"high",30L)).status());
        assertFalse(json.readTree(saved.get().sourceDocument()).has("storyboardVideoLimitSeconds"));
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertFalse(json.readTree(start.getValue().text()).has("maxShotDurationSeconds"));
        assertEquals(15,json.readTree(start.getValue().text()).path("settings").path("durationSeconds").asInt());
        verify(billing,times(1)).authorize(notNull());
    }
    @Test void screenplayTwelveSecondTargetReachesProviderAndFortySixSecondReplyIsRetainedAsRejectedWithoutChangingScript() {
        var source=compatibleDocument();source.put("scriptDraft"," \n"+source.get("script")+" \n");
        var brief=CreationStudioScriptPolicyTest.brief();brief.put("durationSeconds",12);source.put("scriptBrief",brief);
        var video=new ModelRow(11,"video","6秒视频模型","VIDEO","grok-video","provider",null,null,"video",true,
                null,null,null,"text,image",6,false,"v1",true,false,false,now,null);
        when(catalog.resolve(7,Kind.VIDEO,null)).thenReturn(new Resolved(video,null,"PREFERENCE"));
        var row=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(source),now);
        when(documents.find(4)).thenReturn(Optional.of(row));when(documents.lock(4)).thenReturn(Optional.of(row));
        service.run(7,4,new RunRequest("STORYBOARD_REGENERATE",2,"request_test_1",10L,20L,"high",30L));
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        var input=json.readTree(start.getValue().text());assertEquals(12,input.path("targetDurationSeconds").asInt());
        assertEquals(12,input.path("settings").path("targetDurationSeconds").asInt());
        assertEquals(12,input.path("compatibility").path("targetDurationSeconds").asInt());
        assertEquals(6,input.path("maxShotDurationSeconds").asInt());assertEquals(15,input.path("compatibility").path("planningDurationSeconds").asInt());
        assertTrue(start.getValue().instructions().contains("targetDurationSeconds"));assertTrue(start.getValue().instructions().contains("不能被单镜上限"));
        assertEquals(source.get("script"),json.readTree(saved.get().sourceDocument()).path("script").asString());
        var shots=new java.util.ArrayList<Map<String,Object>>();
        for(int index=0;index<8;index++) {
            int seconds=index==5?4:6;var piece=Map.of("beatId","beat-1","start",index==0?0:4,"end",4,"startSeconds",0,"endSeconds",seconds);
            shots.add(Map.of("title","按原文继续动作","scene","未标记场景","visual","按原文起身跳舞","durationSeconds",seconds,
                    "characters",List.of(),"startState","承接已发生的动作","endState","动作继续","transition","rebuild","sources",List.of(piece)));
        }
        String raw=json.writeValueAsString(Map.of("shots",shots));
        service.complete(unit(),task.get(),new UnitResult("u","completed",raw,null,"run",true));
        assertEquals("FAILED",task.get().status());assertEquals("STUDIO_RESULT_INVALID",task.get().errorCode());
        assertTrue(task.get().errorMessage().contains("46秒"));assertTrue(task.get().errorMessage().contains("12秒"));
        var retained=ArgumentCaptor.forClass(String.class);verify(rows).result(eq(42L),retained.capture(),any());
        var result=json.readTree(retained.getValue());assertEquals(raw,result.path("modelResponse").asString());
        assertEquals(12,result.path("compatibility").path("sourceScope").path("targetDurationSeconds").asInt());
        verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());verify(billing,times(1)).authorize(notNull());verify(units,times(1)).start(any());
    }
    @Test void selectedRefinementSendsFrozenLocalLengthSeparatelyFromTheWholeFilmTarget() {
        var source=compatibleDocument();source.put("settings",Map.of("durationSeconds",15,"targetDurationSeconds",12,"targetDurationSourceScript",source.get("script")));
        source.put("storyboardSourceScript",source.get("script"));
        source.put("shots",List.of(Map.of("id","selected","durationSeconds",4,"timeline",List.of(Map.of("sourceBeatId","beat-1","sourceStart",0,"sourceEnd",4)))));
        var row=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(source),now);
        when(documents.find(4)).thenReturn(Optional.of(row));when(documents.lock(4)).thenReturn(Optional.of(row));
        service.run(7,4,new RunRequest("STORYBOARD_REFINE",2,"request_test_1",10L,20L,"high",30L,null,List.of("selected")));
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        var input=json.readTree(start.getValue().text());assertEquals(12,input.path("targetDurationSeconds").asInt());assertEquals(4,input.path("scopeDurationSeconds").asInt());
        assertEquals(12,input.path("compatibility").path("targetDurationSeconds").asInt());assertEquals(4,input.path("compatibility").path("scopeDurationSeconds").asInt());
    }
    @Test void compatibilityUsesOnlySanitizedAuthoringInputAndServerDerivedProvenance() {
        compatibleDocument();var request=new RunRequest("STORYBOARD_SPLIT",2,"request_test_1",10L,20L,"high",30L);
        var job=service.run(7,4,request);assertEquals("RUNNING",job.status());assertEquals(job.taskId(),service.run(7,4,request).taskId());
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertFalse(start.getValue().instructions().contains("PRIVATE_SENTINEL"));assertFalse(start.getValue().text().contains("PRIVATE_SENTINEL"));assertFalse(start.getValue().text().contains("private.invalid"));
        var provider=json.readTree(start.getValue().text());assertEquals("VIMIX_COMPAT",provider.path("compatibility").path("origin").asString());assertEquals("PLAN",provider.path("compatibility").path("stage").asString());
        assertTrue(start.getValue().images().isEmpty());verify(billing,times(1)).authorize(notNull());verify(units,times(1)).start(any());
        assertEquals(CreationStudioOutputSchema.forOperation("STORYBOARD_SPLIT"),start.getValue().outputSchema());
        assertTrue(start.getValue().instructions().contains("submit_result"));assertTrue(start.getValue().tools().isEmpty());
    }
    @Test void nativeIdentificationDispatchesOnlyItsDeclaredOutputSchemaWithoutBusinessTools() {
        service.run(7,4,REQUEST);
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertEquals(CreationStudioOutputSchema.forOperation("ASSETS"),start.getValue().outputSchema());
        assertTrue(start.getValue().instructions().contains("submit_result"));
        assertTrue(start.getValue().tools().isEmpty());assertTrue(start.getValue().skills().isEmpty());
        verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void incompatibleOrIncompleteSourceFailsBeforeAuthorizationAndInvalidReplyKeepsOneRawReceipt() {
        var source=compatibleDocument();var malformed=new LinkedHashMap<>(source);malformed.put("beats",List.of());
        when(documents.find(4)).thenReturn(Optional.of(new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(malformed),now)));
        var request=new RunRequest("STORYBOARD",2,"request_test_1",10L,20L,"high",30L);
        assertThrows(BusinessException.class,()->service.run(7,4,request));verifyNoInteractions(billing,units,creation);
        compatibleDocument();service.run(7,4,request);String raw=" 原模型不合法 JSON \n";service.complete(unit(),task.get(),new UnitResult("u","completed",raw,null,"run",true));
        var retained=ArgumentCaptor.forClass(String.class);verify(rows).result(eq(42L),retained.capture(),any());var result=json.readTree(retained.getValue());
        assertEquals("FAILED",task.get().status());assertEquals(raw,result.path("modelResponse").asString());assertEquals("VIMIX_COMPAT",result.path("compatibility").path("origin").asString());
        assertEquals("error",result.path("diagnostics").get(0).path("severity").asString());assertEquals(42,service.run(7,4,request).taskId());
        verify(billing,times(1)).authorize(notNull());verify(units,times(1)).start(any());verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void missingAiVideoBodyRetainsOriginalReplyAndCannotSilentlyTriggerAnotherPaidRewrite() {
        videoPromptDocument();var request=new RunRequest("VIDEO_PROMPT",2,"request_test_1",10L,20L,"high",30L,null,List.of("first"));service.run(7,4,request);
        String raw=json.writeValueAsString(Map.of("shots",List.of(Map.of("id","first")),"warnings",List.of()));
        service.complete(unit(),task.get(),new UnitResult("u","completed",raw,null,"run",true));
        assertEquals("FAILED",task.get().status());assertTrue(task.get().errorMessage().contains("视频正文"));
        var retained=ArgumentCaptor.forClass(String.class);verify(rows).result(eq(42L),retained.capture(),any());
        assertEquals(raw,json.readTree(retained.getValue()).path("modelResponse").asString());
        assertEquals(1,json.readTree(saved.get().sourceDocument()).path("compatibleStoryboardContext").path("videoPromptVersion").asInt());
        assertEquals(42,service.run(7,4,request).taskId());verify(billing,times(1)).authorize(notNull());verify(units,times(1)).start(any());
        verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void separateVideoPromptStepFreezesSelectedDocumentOrderAndOnlyPublishesBodies() {
        videoPromptDocument();var quote=service.quote(7,4,new QuoteRequest("VIDEO_PROMPT",10L,"high",30L));assertEquals("VIDEO_PROMPT",quote.operation());verifyNoInteractions(billing,units);
        var request=new RunRequest("VIDEO_PROMPT",2,"request_test_1",10L,20L,"high",30L,null,List.of("second","first"));
        var job=service.run(7,4,request);assertEquals(List.of("first","second"),job.targetShots().stream().map(shot->shot.get("id")).toList());
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());var input=json.readTree(start.getValue().text());
        assertEquals("VIDEO_PROMPT",input.path("operation").asString());assertEquals("first",input.path("targetShots").get(0).path("id").asString());
        assertEquals(22,input.path("referenceImageMetadata").get(0).path("assetId").asInt());assertFalse(start.getValue().text().contains("private.invalid"));
        assertEquals(1,input.path("compatibility").path("videoPromptVersion").asInt());assertEquals("VIDEO_PROMPT",input.path("compatibility").path("stage").asString());
        assertEquals(2,input.path("compatibility").path("frameDecisionVersion").asInt());
        assertEquals("all",input.path("referenceMode").asString());
        assertEquals(json.readTree("[\"GENERATE\"]"),input.path("targetShots").get(0).path("allowedFirstFrameModes"));
        assertEquals(CreationStudioOutputSchema.forOperation("VIDEO_PROMPT"),start.getValue().outputSchema());assertTrue(start.getValue().images().isEmpty());
        String first=" \n[0–3秒]（0–1秒）准备起身。（1–3秒）站稳后跳舞。 ",second="[0-3秒]（0–1秒）承接前镜的舞步。（1–3秒）维持原机位，人物继续跳舞。";
        var decision=Map.of("mode","GENERATE","reason","用静态首帧建立本镜人物起身前的姿势");
        String raw=json.writeValueAsString(Map.of("shots",List.of(Map.of("id","first","videoPrompt",first,"firstFrameDecision",decision),
                Map.of("id","second","videoPrompt",second,"firstFrameDecision",decision)),"warnings",List.of()));
        service.complete(unit(),task.get(),new UnitResult("u","completed",raw,null,"run",true));assertEquals("SUCCEEDED",task.get().status());
        var retained=ArgumentCaptor.forClass(String.class);verify(rows).result(eq(42L),retained.capture(),any());var result=json.readTree(retained.getValue());
        assertEquals(first,result.path("shots").get(0).path("videoPrompt").asString());assertFalse(result.path("shots").get(0).has("durationSeconds"));
        assertEquals("GENERATE",result.path("shots").get(0).path("firstFrameDecision").path("mode").asString());
        assertEquals("VIDEO_PROMPT",result.path("compatibility").path("operation").asString());
        assertEquals("原手写全文",result.path("compatibility").path("sourceScope").path("shots").get(0).path("prompt").asString());
        assertEquals(42,service.run(7,4,request).taskId());verify(billing,times(1)).authorize(notNull());verify(units,times(1)).start(any());verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void videoPromptRewriteUsesTheActualUnselectedPredecessorAndRetainsOnlyAuthoringDirectionInItsInput() {
        var source=videoPromptDocument();
        var original=(List<Map<String,Object>>)source.get("shots");
        var first=new LinkedHashMap<>(original.getFirst());
        first.put("videoPrompt","OLD_FIRST_GENERATED_BODY");
        first.put("endState","第一镜状态不能代替紧邻前镜");
        var middle=new LinkedHashMap<>(original.getLast());
        middle.put("id","middle");middle.put("sceneName","排练室");middle.put("characters",List.of("甲"));
        middle.put("characterLooks",Map.of("甲","练功服"));middle.put("endState","甲落脚站稳，面对镜子");
        middle.put("shotSize","中景");middle.put("cameraPosition","平视");
        middle.put("videoPrompt","OLD_MIDDLE_GENERATED_BODY");middle.put("firstFrameUrl","https://private.invalid/tail");
        middle.put("firstFrameAssetId",9182);middle.put("prompt","PREVIOUS_MANUAL_ONLY");
        var continued=new LinkedHashMap<>(original.getLast());
        continued.put("id","continued");continued.put("transition","continue");
        continued.put("sceneName","排练室");continued.put("characters",List.of("甲"));
        continued.put("characterLooks",Map.of("甲","练功服"));continued.put("startState","甲落脚站稳，面对镜子");
        continued.put("shotSize","中景");continued.put("cameraPosition","平视");
        continued.put("videoPrompt","OLD_CONTINUED_GENERATED_BODY");continued.put("prompt","当前镜手写要求");
        var rebuild=new LinkedHashMap<>(original.getLast());
        rebuild.put("id","rebuild");rebuild.put("transition","rebuild");
        source.put("shots",List.of(first,middle,continued,rebuild));
        source.put("settings",Map.of("targetDurationSeconds",12,"targetDurationSourceScript",source.get("script")));
        var documentRow=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(source),now);
        when(documents.find(4)).thenReturn(Optional.of(documentRow));when(documents.lock(4)).thenReturn(Optional.of(documentRow));

        service.run(7,4,new RunRequest("VIDEO_PROMPT",2,"request_test_1",10L,20L,"high",30L,null,List.of("rebuild","continued","first")));
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        String sent=start.getValue().text();var targets=json.readTree(sent).path("targetShots");
        assertEquals("first",targets.get(0).path("id").asString());assertFalse(targets.get(0).has("previousShotEndState"));
        assertTrue(targets.get(0).path("promptOverride").asBoolean());assertEquals("原手写全文",targets.get(0).path("prompt").asString());
        assertEquals("continued",targets.get(1).path("id").asString());assertEquals("当前镜手写要求",targets.get(1).path("prompt").asString());
        assertEquals(json.readTree("[\"PREVIOUS_TAIL\"]"),targets.get(1).path("allowedFirstFrameModes"));
        var previous=targets.get(1).path("previousShotEndState");assertEquals("middle",previous.path("id").asString());
        assertEquals("排练室",previous.path("sceneName").asString());assertEquals("甲落脚站稳，面对镜子",previous.path("endState").asString());
        assertEquals("练功服",previous.path("characterLooks").path("甲").asString());
        assertEquals("rebuild",targets.get(2).path("id").asString());assertFalse(targets.get(2).has("previousShotEndState"));
        assertFalse(sent.contains("OLD_"));assertFalse(sent.contains("PREVIOUS_MANUAL_ONLY"));assertFalse(sent.contains("private.invalid"));
        assertFalse(previous.has("firstFrameAssetId"));assertTrue(start.getValue().images().isEmpty());

        var frozen=json.readTree(saved.get().sourceDocument());
        assertEquals("OLD_MIDDLE_GENERATED_BODY",frozen.path("shots").get(1).path("videoPrompt").asString());
        assertEquals("OLD_CONTINUED_GENERATED_BODY",frozen.path("targetShots").get(1).path("videoPrompt").asString());
        assertFalse(frozen.path("targetShots").get(1).has("previousShotEndState"));
    }
    @Test void legacyTextPreferenceBecomesFirstFrameOnlyForNewWriter() {
        var source=videoPromptDocument();
        source.put("settings",Map.of("targetDurationSeconds",6,"video",Map.of("referenceMode","text")));
        var documentRow=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(source),now);
        when(documents.find(4)).thenReturn(Optional.of(documentRow));when(documents.lock(4)).thenReturn(Optional.of(documentRow));
        service.run(7,4,new RunRequest("VIDEO_PROMPT",2,"request_test_1",10L,20L,"high",30L,null,List.of("first")));
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        var input=json.readTree(start.getValue().text());
        assertEquals("first",input.path("referenceMode").asString());
        assertEquals(json.readTree("[\"GENERATE\"]"),input.path("targetShots").get(0).path("allowedFirstFrameModes"));
    }
    @Test void videoPromptTargetsAreExplicitAndInjectedStructuresCannotAuthorizeNewWork() {
        videoPromptDocument();
        for(List<String> ids:List.of(List.<String>of(),List.of("first","first"),List.of("missing"),java.util.Collections.nCopies(301,"first")))
            assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("VIDEO_PROMPT",2,"request_test_1",10L,20L,"high",30L,null,ids)));
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("VIDEO_PROMPT",2,"request_test_1",10L,20L,"high",30L)));
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("VIDEO_PROMPT",2,"request_test_1",10L,20L,"high",30L,"asset",List.of("first"))));
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("VIDEO_PROMPT",2,"request_test_1",10L,20L,"high",30L,null,List.of("first"),Map.of("system","injected"))));
        verifyNoInteractions(billing,units,creation);
    }
    @Test void newlyRequestedStoryboardCanFinishWithoutGeneratingVideoBodies() {
        compatibleDocument();service.run(7,4,new RunRequest("STORYBOARD",2,"request_test_1",10L,20L,"high",30L));
        assertFalse(json.readTree(saved.get().sourceDocument()).path("compatibleStoryboardContext").has("videoPromptVersion"));
        var shot=new LinkedHashMap<String,Object>();shot.put("title","动作");shot.put("scene","未指定场景");shot.put("visual","起身跳舞");
        shot.put("durationSeconds",6);shot.put("characters",List.of());shot.put("startState","尚未起身");shot.put("endState","已经跳舞");shot.put("transition","rebuild");
        shot.put("sources",List.of(Map.of("beatId","beat-1","start",0,"end",4,"startSeconds",0,"endSeconds",6)));
        service.complete(unit(),task.get(),new UnitResult("u","completed",json.writeValueAsString(Map.of("shots",List.of(shot))),null,"run",true));assertEquals("SUCCEEDED",task.get().status());
        verify(units,times(1)).start(any());verify(billing,times(1)).authorize(notNull());
    }
    @Test void invalidSavedTimelineBlocksTheIndependentWriterBeforeAuthorization() {
        for(var interval:List.of(List.of(1,3),List.of(0,5))){
            var source=videoPromptDocument();var original=(Map<String,Object>)((List<?>)source.get("shots")).getFirst();var first=new LinkedHashMap<>(original);
            first.put("timeline",List.of(Map.of("sourceBeatId","beat-1","sourceStart",0,"sourceEnd",4,"startSeconds",interval.get(0),"endSeconds",interval.get(1),"action","起身跳舞")));
            source.put("shots",List.of(first,((List<?>)source.get("shots")).get(1)));
            var row=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(source),now);when(documents.find(4)).thenReturn(Optional.of(row));when(documents.lock(4)).thenReturn(Optional.of(row));
            assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("VIDEO_PROMPT",2,"request_test_1",10L,20L,"high",30L,null,List.of("first"))));
            assertEquals(3,first.get("durationSeconds"));assertEquals(interval.get(1),((Map<?,?>)((List<?>)first.get("timeline")).getFirst()).get("endSeconds"));
        }
        verifyNoInteractions(billing,units,creation);
        verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    private Map<String,Object> videoPromptDocument(){
        var source=compatibleDocument();source.put("storyboardSourceScript",source.get("script"));source.put("settings",Map.of("durationSeconds",15,"targetDurationSeconds",6,"targetDurationSourceScript",source.get("script")));
        source.put("assets",List.of(Map.of("id","actor","kind","character","name","甲","description","已有角色设定","assetId",22L,"imageUrl","https://private.invalid/reference")));
        source.put("shots",List.of(Map.of("id","first","durationSeconds",3,"characters",List.of(),"prompt","原手写全文","promptOverride",true,"timeline",List.of(
                Map.of("sourceBeatId","beat-1","sourceStart",0,"sourceEnd",4,"startSeconds",0,"endSeconds",3,"action","起身跳舞"))),
                Map.of("id","second","durationSeconds",3,"characters",List.of(),"timeline",List.of(Map.of("sourceBeatId","beat-1","sourceStart",4,"sourceEnd",4,"startSeconds",0,"endSeconds",3,"actionContinuation",true,"action","延续前段动作")))));
        source.put("targetShots",List.of(Map.of("id","forged")));
        var row=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(source),now);when(documents.find(4)).thenReturn(Optional.of(row));when(documents.lock(4)).thenReturn(Optional.of(row));return source;
    }
    @Test void legacyCandidateIsReadOnlyAndKeepsHistoricalFailureAndFrozenAuthoringBindings() {
        prepareLegacyCandidate();Row before=saved.get();TaskRow failed=task.get();
        clearInvocations(billing,units,documents,tasks,rows,creation);
        var job=service.get(7,4,42);
        assertEquals("FAILED",job.status());assertEquals("STUDIO_RESULT_INVALID",job.errorCode());
        var candidate=(Map<?,?>)job.result().get("validatedRecoveredResult");assertNotNull(candidate);
        assertEquals(1,((List<?>)candidate.get("shots")).size());
        var scope=(Map<?,?>)((Map<?,?>)candidate.get("compatibility")).get("sourceScope");
        assertEquals(List.of(),scope.get("shots"));assertNotNull(scope.get("assets"));assertNotNull(scope.get("settings"));
        var metadata=(Map<?,?>)job.result().get("recoveryCandidate");
        assertEquals(42L,metadata.get("taskId"));assertEquals(2L,metadata.get("sourceRevision"));
        assertEquals(com.vimix.common.auth.Tokens.sha256(before.sourceDocument()),metadata.get("sourceFingerprint"));
        assertEquals(com.vimix.common.auth.Tokens.sha256((String)job.result().get("modelResponse")),metadata.get("modelResponseSha256"));
        assertEquals(before,saved.get());assertSame(failed,task.get());
        assertFalse(json.readTree(saved.get().resultJson()).has("validatedRecoveredResult"));
        verify(rows,never()).result(anyLong(),anyString(),any());verify(tasks,never()).updateStatus(anyLong(),anyString(),any(),any(),any());
        verifyNoInteractions(billing,units,documents,creation);
    }
    @Test void sdkFailureOrUnrelatedCompletedUnitCanNeverAdvertiseALegacyCandidate() {
        prepareLegacyCandidate();
        for(var unit:List.of(new AgentUnitRow("u",7,42,4L,"STUDIO","hash","FAILED",null,null,null,null,null,null,null,false,null,now,now),
                new AgentUnitRow("u",8,42,4L,"STUDIO","hash","COMPLETED",null,null,null,null,null,null,null,false,null,now,now),
                new AgentUnitRow("u",7,99,4L,"STUDIO","hash","COMPLETED",null,null,null,null,null,null,null,false,null,now,now),
                new AgentUnitRow("u",7,42,5L,"STUDIO","hash","COMPLETED",null,null,null,null,null,null,null,false,null,now,now))) {
            when(tasks.unitByTask(42)).thenReturn(Optional.of(unit));
            assertFalse(service.get(7,4,42).result().containsKey("validatedRecoveredResult"));
            assertFalse(service.get(7,4,42).result().containsKey("recoveryCandidate"));
        }
    }
    private void prepareLegacyCandidate() {
        compatibleDocument();service.run(7,4,new RunRequest("STORYBOARD",2,"request_test_1",10L,20L,"high",30L));
        var shot=new LinkedHashMap<String,Object>();shot.put("title","动作");shot.put("scene","未指定场景");shot.put("visual","起身跳舞");
        shot.put("durationSeconds",6);shot.put("characters",List.of());shot.put("props",List.of());shot.put("characterLooks",Map.of());
        shot.put("shotSize","中景");shot.put("camera","固定");shot.put("cameraPosition","平视");shot.put("startState","尚未起身");shot.put("endState","已经跳舞");shot.put("transition","rebuild");
        shot.put("sources",List.of(Map.of("beatId","beat-1","start",0,"end",4,"startSeconds",0,"endSeconds",6)));
        String raw=json.writeValueAsString(Map.of("shots",List.of(shot),"warnings",List.of()))+"\n附加说明不属于原结构。";
        Row row=saved.get();var historical=json.readValue(row.sourceDocument(),new tools.jackson.core.type.TypeReference<Map<String,Object>>() { });
        ((Map<?,?>)historical.get(CompatibleStoryboardPolicy.contextKey())).remove("videoPromptVersion");
        saved.set(new Row(row.taskId(),row.projectId(),row.operation(),row.sourceRevision(),row.requestHash(),json.writeValueAsString(historical),
                json.writeValueAsString(Map.of("modelResponse",raw,"modelResponseTruncated",false)),row.createdAt(),row.updatedAt()));
        task.set(copy(task.get(),"FAILED","STUDIO_RESULT_INVALID","结构未通过"));
        when(tasks.unitByTask(42)).thenReturn(Optional.of(new AgentUnitRow("u",7,42,4L,"STUDIO","hash","COMPLETED",null,null,null,null,null,null,null,false,null,now,now)));
    }
    private Map<String,Object> compatibleDocument() {
        var value=new LinkedHashMap<String,Object>();value.put("script","起身跳舞");value.put("analysedScript","起身跳舞");value.put("beats",CompatibleStoryboardPolicy.canonicalBeats("起身跳舞"));value.put("assets",List.of());value.put("shots",List.of());
        value.put("settings",Map.of("durationSeconds",15,"visualStyle","水彩","video",Map.of("voiceReferences",List.of("https://private.invalid/voice"))));
        value.put("originalStoryboard",Map.of("originalRequest",Map.of("system","PRIVATE_SENTINEL")));
        var row=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(value),now);when(documents.find(4)).thenReturn(Optional.of(row));when(documents.lock(4)).thenReturn(Optional.of(row));return value;
    }
    @Test void storyboardInputCarriesTheExactTwentyFourSecondDialogueAndOriginalLengthBudget() {
        String script="【场景：室内】\n动作：起身。\n甲：你捡到我的证了？\n甲：奇遇算不算……先帮你找回工作证？\n甲：今晚，你来开场。\n甲：那我唱给你听。";
        var source=compatibleDocument();source.put("script",script);source.put("analysedScript",script);
        source.put("beats",CompatibleStoryboardPolicy.canonicalBeats(script));source.put("settings",Map.of("targetDurationSeconds",24,"targetDurationSourceScript",script,"durationSeconds",15));
        var documentRow=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(source),now);
        when(documents.find(4)).thenReturn(Optional.of(documentRow));when(documents.lock(4)).thenReturn(Optional.of(documentRow));
        service.run(7,4,new RunRequest("STORYBOARD",2,"request_test_1",10L,20L,"high",30L));
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        var input=json.readTree(start.getValue().text());assertEquals(24,input.path("targetDurationSeconds").asInt());
        var budget=input.path("dialogueBudget");assertEquals(4,budget.path("dialogueCount").asInt());assertEquals(32,budget.path("spokenCharacterCount").asInt());
        assertEquals(9.0,budget.path("minimumDialogueSeconds").asDouble());assertEquals(15.0,budget.path("remainingSecondsForActions").asDouble());
        assertEquals(3,input.path("beats").get(0).path("sourceLengthUtf16").asInt());
        assertEquals(16,input.path("beats").get(2).path("sourceLengthUtf16").asInt());
        assertEquals(3.4,input.path("beats").get(2).path("minimumDialogueSeconds").asDouble());
        assertTrue(start.getValue().instructions().contains("严禁把总秒数机械均分成每镜2秒"));
        verify(billing,times(1)).authorize(notNull());
    }
    @Test void impossibleDialogueBudgetBlocksQuoteAndNewRunBeforeBillingOrASecondModelCall() {
        String script="甲："+"字".repeat(100)+"。";var source=compatibleDocument();source.put("script",script);source.put("analysedScript",script);
        source.put("beats",CompatibleStoryboardPolicy.canonicalBeats(script));source.put("settings",Map.of("targetDurationSeconds",12,"targetDurationSourceScript",script));
        var documentRow=new com.vimix.workbench.model.CreationStudioModels.Row(4,2,json.writeValueAsString(source),now);
        when(documents.find(4)).thenReturn(Optional.of(documentRow));when(documents.lock(4)).thenReturn(Optional.of(documentRow));
        assertThrows(BusinessException.class,()->service.quote(7,4,new QuoteRequest("STORYBOARD",10L,"high",30L)));
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("STORYBOARD",2,"request_test_1",10L,20L,"high",30L)));
        verifyNoInteractions(billing,units,creation);
    }
    @Test void failedHistoricalGetReplaysOnlyForSpecificDiagnosticsWithoutChangingHistoryOrCharging() {
        prepareLegacyCandidate();Row original=saved.get();
        var rawMap=json.readValue(((String)json.readTree(original.resultJson()).path("modelResponse").asString()).split("\\n附加说明",2)[0],new tools.jackson.core.type.TypeReference<Map<String,Object>>(){});
        var shot=(Map<String,Object>)((List<?>)rawMap.get("shots")).getFirst();
        shot.put("sources",List.of(Map.of("beatId","beat-1","start",0,"end",53,"startSeconds",0,"endSeconds",6)));
        String raw=json.writeValueAsString(rawMap);
        saved.set(new Row(original.taskId(),original.projectId(),original.operation(),original.sourceRevision(),original.requestHash(),original.sourceDocument(),
                json.writeValueAsString(Map.of("modelResponse",raw,"modelResponseTruncated",false,"diagnostics",List.of(Map.of("message","untrusted private provider")))),original.createdAt(),original.updatedAt()));
        task.set(copy(task.get(),"FAILED","STUDIO_RESULT_INVALID","Bearer private-provider-secret"));
        Row before=saved.get();TaskRow failed=task.get();clearInvocations(rows,tasks,billing,units,documents,creation);
        var job=service.get(7,4,42);
        assertTrue(job.errorMessage().contains("第1镜beat-1"));assertTrue(job.errorMessage().contains("长度为4"));
        assertFalse(job.errorMessage().contains("private"));assertEquals(raw,job.result().get("modelResponse"));
        assertEquals("STORYBOARD_SOURCE_RANGE",((Map<?,?>)((List<?>)job.result().get("diagnostics")).getFirst()).get("reasonCode"));
        assertFalse(job.result().containsKey("validatedRecoveredResult"));assertSame(before,saved.get());assertSame(failed,task.get());
        verify(rows,never()).result(anyLong(),anyString(),any());verify(tasks,never()).updateStatus(anyLong(),anyString(),any(),any(),any());
        verifyNoInteractions(billing,units,documents,creation);
    }
    @Test void emptyStoryboardKeepsSafeModelTimingExplanationAndNeverTurnsWarningsIntoAnApplicableCandidate() {
        compatibleDocument();service.run(7,4,new RunRequest("STORYBOARD",2,"request_test_1",10L,20L,"high",30L));
        String warning="时长冲突：12秒无法自然安排全部原文动作与对白，请增加目标时长。";
        String raw=json.writeValueAsString(Map.of("shots",List.of(),"warnings",List.of(warning,"Bearer private-secret")));
        service.complete(unit(),task.get(),new UnitResult("u","completed",raw,null,"run",true));
        var receipt=ArgumentCaptor.forClass(String.class);verify(rows).result(eq(42L),receipt.capture(),any());
        var retained=json.readTree(receipt.getValue());assertEquals(warning,retained.path("warnings").get(0).asString());
        assertEquals(1,retained.path("warnings").size());assertTrue(task.get().errorMessage().contains("时长冲突"));
        assertFalse(task.get().errorMessage().contains("private-secret"));assertEquals("FAILED",task.get().status());
        assertEquals(raw,retained.path("modelResponse").asString());assertFalse(retained.has("shots"));verify(billing,times(1)).authorize(notNull());
    }
    @Test void ownershipBudgetExplicitModelAndEffortAreCheckedBeforeAuthorization() {
        doThrow(BusinessException.notFound()).when(projects).get(8,4);
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.quote(8,4,new QuoteRequest("ASSETS",10L,"high",30L))).code());
        assertThrows(BusinessException.class,()->service.quote(7,4,new QuoteRequest("ASSETS",null,null,30L)));
        assertThrows(BusinessException.class,()->service.quote(7,4,new QuoteRequest("ASSETS",10L,"ultra",30L)));
        assertThrows(BusinessException.class,()->service.quote(7,4,new QuoteRequest("ASSETS",10L,null,0L)));
        assertThrows(BusinessException.class,()->service.quote(7,4,new QuoteRequest("UNKNOWN",10L,null,30L)));
        verifyNoInteractions(billing,units,creation);
    }
    @Test void changedPriceOrRevisionAndActiveTaskCannotAuthorize() {
        assertEquals(ErrorCode.AUTHORIZATION_CHANGED,assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ASSETS",2,"request_test_2",10L,19L,"high",30L))).code());
        assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ASSETS",1,"request_test_2",10L,20L,"high",30L))).code());
        when(rows.active(4)).thenReturn(Optional.of(99L));
        assertThrows(BusinessException.class,()->service.run(7,4,REQUEST));verifyNoInteractions(billing,units,creation);
    }
    @Test void explicitConfirmationStartsBoundedToolFreeUnitAndRetryUsesSameTask() {
        var job=service.run(7,4,REQUEST);assertEquals(42,job.taskId());assertEquals("request_test_1",job.clientRequestId());
        assertEquals("RUNNING",job.status());assertEquals("林夏拿起信。",job.sourceScript());assertNull(job.result());
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertEquals("STUDIO",start.getValue().purpose());assertTrue(start.getValue().tools().isEmpty());assertEquals(4,start.getValue().maxSteps());
        assertTrue(start.getValue().text().contains("林夏拿起信。"));
        service.run(7,4,REQUEST);verify(billing,times(1)).authorize(notNull());verify(units,times(1)).start(any());
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ASSETS",2,"request_test_1",10L,20L,"high",31L)));
        verify(billing,times(1)).authorize(notNull());
    }
    @Test void versionRaceReleasesOnlyUnstartedAuthorization() {
        when(documents.lock(4)).thenReturn(Optional.of(new com.vimix.workbench.model.CreationStudioModels.Row(4,3,document,now)));
        assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->service.run(7,4,REQUEST)).code());
        verify(billing).releaseUnused(80);verifyNoInteractions(units,creation);
    }
    @Test void knownPreStartFailureReleasesBudgetButAmbiguousHostAcceptanceIsPreserved() {
        when(units.start(any())).thenThrow(new BusinessException(ErrorCode.AGENT_UNAVAILABLE));
        assertEquals("FAILED",service.run(7,4,REQUEST).status());verify(billing).releaseUnused(80);
        reset(billing);task.set(null);saved.set(null);
        when(billing.authorize(any())).thenReturn(new AuthorizationRow(80,7,"key","STUDIO",4L,null,null,10,20,30000000,0,0,"RESERVED",0,0,BigDecimal.ZERO,false,now));
        when(billing.lockAuthorization(80)).thenAnswer(call->billing.authorize(null));
        when(tasks.unitByTask(42)).thenReturn(Optional.of(unit()));
        assertEquals("UNKNOWN",service.run(7,4,REQUEST).status());verify(billing,never()).releaseUnused(80);
    }
    @Test void completionStoresValidatedSuggestionAndNeverWritesUserDocument() {
        service.run(7,4,REQUEST);
        service.complete(unit(),task.get(),new UnitResult("u","completed",json.writeValueAsString(Map.of("assets",List.of(
                Map.of("kind","character","name","林夏","description","原文未说明外观","sourceText","林夏")))),null,"run1",true));
        verify(rows).result(eq(42L),contains("sourceText"),any());assertEquals("SUCCEEDED",task.get().status());
        verify(documents,never()).insert(anyLong(),anyString(),any());verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void invalidOrCancelledOutputDoesNotPublishFakeSuccess() {
        service.run(7,4,REQUEST);service.complete(unit(),task.get(),new UnitResult("u","completed","我已生成图片",null,"run1",true));
        assertEquals("FAILED",task.get().status());assertEquals("STUDIO_RESULT_INVALID",task.get().errorCode());verify(rows,never()).result(anyLong(),anyString(),any());
        service.complete(unit(),task.get(),new UnitResult("u","cancelled","",null,"run1",true));assertEquals("CANCELLED",task.get().status());
    }
    @Test void storyboardCannotUseStaleOrMissingParsedOriginal() {
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("STORYBOARD",2,"request_test_2",10L,20L,"high",30L)));
        verifyNoInteractions(billing,creation,units);
    }
    @Test void concurrentlyReleasedAuthorizationCannotStartANewTask() {
        when(billing.lockAuthorization(80)).thenReturn(new AuthorizationRow(80,7,"key","STUDIO",4L,null,null,
                10,20,30000000,0,0,"RELEASED",0,0,BigDecimal.ZERO,false,now));
        assertEquals(ErrorCode.AUTHORIZATION_CHANGED,assertThrows(BusinessException.class,()->service.run(7,4,REQUEST)).code());
        verifyNoInteractions(creation,units);verify(billing,never()).releaseUnused(80);
    }
    @Test void originalDirectorStartsWithExactFrozenMessagesAndSameKeyCannotChargeOrStartTwice() {
        var frozen=originalRequest();
        String exactSystem=(String)frozen.get("system"),exactContent=(String)frozen.get("content");
        var request=originalRun(frozen);
        var result=service.run(7,4,request);
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertEquals(exactSystem,start.getValue().instructions());assertEquals(exactContent,start.getValue().text());
        assertNull(start.getValue().outputSchema());
        assertTrue(start.getValue().exactInstructions());assertNull(start.getValue().maxOutputTokens());
        assertTrue(start.getValue().tools().isEmpty());assertEquals(4,start.getValue().maxSteps());
        assertEquals("ORIGINAL_STORYBOARD",result.operation());
        assertEquals(frozen,result.originalRequest());
        assertEquals(json.readTree(json.writeValueAsString(frozen)),json.readTree(saved.get().sourceDocument()).path("originalRequest"));
        assertEquals(42,service.run(7,4,request).taskId());
        frozen.put("system",exactSystem+"\n修改后的另一个请求");
        assertThrows(BusinessException.class,()->service.run(7,4,originalRun(frozen)));
        assertEquals(exactSystem,json.readTree(saved.get().sourceDocument()).path("originalRequest").path("system").asString());
        verify(billing,times(1)).authorize(notNull());verify(units,times(1)).start(any());
        verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void originalAssetsStartsTheExactNativePromptWithRequestedOutputLimitAndRetainsItsRawReply() {
        var frozen=originalRequest();frozen.remove("template");frozen.put("mode","asset-extraction-single");
        frozen.put("modelKey","native-upstream-code");frozen.put("maxOutputTokens",8192);
        String system=" \n原识别system：角色、场景、物品。\t ", content=" {\"script\":\"林夏拿起信。\",\"existingAssets\":{}} \n";
        frozen.put("system",system);frozen.put("content",content);
        var request=new RunRequest("ORIGINAL_ASSETS",2,"request_test_1",10L,20L,"high",30L,null,null,frozen);
        var job=service.run(7,4,request);
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertEquals(system,start.getValue().instructions());assertEquals(content,start.getValue().text());assertNull(start.getValue().outputSchema());
        assertTrue(start.getValue().exactInstructions());assertEquals(8192,start.getValue().maxOutputTokens());
        assertEquals("ORIGINAL_ASSETS",job.operation());assertEquals(frozen,job.originalRequest());
        assertEquals(job.taskId(),service.run(7,4,request).taskId());verify(units,times(1)).start(any());
        String raw="\n```json\n{\"characters\":[\n```\n保留未闭合识别结果。 ";
        service.complete(unit(),task.get(),new UnitResult("u","completed",raw,null,"run1",true));
        var reply=ArgumentCaptor.forClass(String.class);verify(rows).result(eq(42L),reply.capture(),any());
        assertEquals(raw,json.readTree(reply.getValue()).path("originalResponse").asString());
        assertEquals("SUCCEEDED",task.get().status());verify(billing,times(1)).authorize(notNull());
        verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void optedInOriginalStaticFramesKeepNativeMessagesAndFreezeTheActualSupplementWithoutExtraCalls() {
        var frozen=originalRequest();String system=(String)frozen.get("system"),content=(String)frozen.get("content");
        frozen.put("outputContract",Map.of("kind","vimix-original-shot-details","version",1));
        var request=originalRun(frozen);var job=service.run(7,4,request);
        var start=ArgumentCaptor.forClass(AgentUnitService.StartRequest.class);verify(units).start(start.capture());
        assertTrue(start.getValue().instructions().startsWith(system+"\n\n"));
        assertTrue(start.getValue().instructions().contains("vimixShotDetails"));
        assertTrue(start.getValue().instructions().contains("sourceShotIndex从1开始"));
        assertEquals(content,start.getValue().text());assertNull(start.getValue().outputSchema());
        assertEquals(frozen,job.originalRequest());assertEquals(system,job.originalRequest().get("system"));
        assertEquals(start.getValue().instructions(),json.readTree(saved.get().sourceDocument()).path("resolvedOriginalSystem").asString());
        assertEquals(job.taskId(),service.run(7,4,request).taskId());
        var changed=originalRequest();assertThrows(BusinessException.class,()->service.run(7,4,originalRun(changed)));
        verify(billing,times(1)).authorize(notNull());verify(units,times(1)).start(any());
        String raw="{\"shots\":[],\"vimixShotDetails\":[{\"sourceShotIndex\":1,\"firstFramePrompt\":\"窗光从左侧进入，信仍在木桌上尚未拿起\"}]}";
        service.complete(unit(),task.get(),new UnitResult("u","completed",raw,null,"run",true));
        var result=ArgumentCaptor.forClass(String.class);verify(rows).result(eq(42L),result.capture(),any());
        assertEquals(raw,json.readTree(result.getValue()).path("originalResponse").asString());
        verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void malformedStaticFrameVersionsAndAssetOperationOptInAreRejectedBeforeAuthorization() {
        for(var contract:List.of(Map.of("kind","vimix-original-shot-details","version",2),
                Map.of("kind","vimix-original-shot-details","version","1"),
                Map.of("kind","vimix-original-shot-details","version",1,"instructions","untrusted"),
                Map.of("kind","vimix-original-shot-details"))) {
            var frozen=originalRequest();frozen.put("outputContract",contract);
            assertThrows(BusinessException.class,()->service.run(7,4,originalRun(frozen)));
        }
        var asset=originalRequest();asset.remove("template");asset.put("mode","asset-extraction-single");
        asset.put("outputContract",Map.of("kind","vimix-original-shot-details","version",1));
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ORIGINAL_ASSETS",2,"request_test_1",10L,20L,"high",30L,null,null,asset)));
        verifyNoInteractions(billing,units,creation);
    }
    @Test void originalAssetsRejectsMismatchedOperationsAndInsufficientOutputCapacityBeforeAuthorization() {
        var frozen=originalRequest();frozen.remove("template");frozen.put("mode","asset-extraction-fast");frozen.put("maxOutputTokens",32768);
        var request=new RunRequest("ORIGINAL_ASSETS",2,"request_test_1",10L,20L,"high",30L,null,null,frozen);
        assertEquals(ErrorCode.CAPABILITY_UNSUPPORTED,assertThrows(BusinessException.class,()->service.run(7,4,request)).code());
        frozen.put("maxOutputTokens",8192);
        assertThrows(BusinessException.class,()->service.run(7,4,originalRun(frozen)));
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ORIGINAL_ASSETS",2,"request_test_1",10L,20L,"high",30L,null,null,originalRequest())));
        verifyNoInteractions(billing,units,creation);
    }
    @Test void originalDirectorSourceChangesAndPrivateProtocolsFailBeforeAnyAuthorization() {
        var changedScript=originalRequest();changedScript.put("sourceScript","林夏拿起另一封信。");
        assertThrows(BusinessException.class,()->service.run(7,4,originalRun(changedScript)));
        var changedAssets=originalRequest();changedAssets.put("sourceAssets",List.of(Map.of("id","injected")));
        assertThrows(BusinessException.class,()->service.run(7,4,originalRun(changedAssets)));
        var changedSettings=originalRequest();changedSettings.put("sourceSettings",Map.of("visualStyle","水彩"));
        assertThrows(BusinessException.class,()->service.run(7,4,originalRun(changedSettings)));
        for(String template:List.of("智能导演分镜","短剧专用15秒分镜","短剧专用30秒分镜")) {
            var privateRequest=originalRequest();privateRequest.put("template",template);
            assertThrows(BusinessException.class,()->service.run(7,4,originalRun(privateRequest)));
        }
        assertThrows(BusinessException.class,()->service.run(7,4,new RunRequest("ASSETS",2,"request_test_1",10L,20L,"high",30L,null,null,originalRequest())));
        verifyNoInteractions(billing,units,creation);
    }
    @Test void originalReplyIsStoredVerbatimEvenWhenItNeedsClientRecoveryAndNeverWritesUserDocument() {
        service.run(7,4,originalRun(originalRequest()));
        String raw="\n  ```json\n{\"shots\":[\n```\n原始未闭合回包😀  ";
        service.complete(unit(),task.get(),new UnitResult("u","completed",raw,null,"run1",true));
        var reply=ArgumentCaptor.forClass(String.class);verify(rows).result(eq(42L),reply.capture(),any());
        assertEquals(raw,json.readTree(reply.getValue()).path("originalResponse").asString());
        assertEquals("SUCCEEDED",task.get().status());
        var row=saved.get();saved.set(new Row(row.taskId(),row.projectId(),row.operation(),row.sourceRevision(),row.requestHash(),
                row.sourceDocument(),reply.getValue(),row.createdAt(),row.updatedAt()));
        var job=service.get(7,4,42);
        assertEquals(raw,job.result().get("originalResponse"));assertEquals(originalRequest(),job.originalRequest());
        verify(billing,times(1)).authorize(notNull());verify(units,times(1)).start(any());
        verify(documents,never()).insert(anyLong(),anyString(),any());verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    private Map<String,Object> originalRequest() {
        var request=new LinkedHashMap<String,Object>();
        request.put("version",1);request.put("template","标准分镜");
        request.put("system","原导演system\n仅按原文拍摄，不要改台词。  ");
        request.put("content"," {\"script\":\"林夏拿起信。\",\"dialogueUnits\":[]} \n");
        request.put("sourceScript","林夏拿起信。");request.put("sourceAssets",List.of());request.put("sourceSettings",Map.of());
        request.put("input",Map.of("chunk","林夏拿起信。","template","标准分镜","project",Map.of("id","4")));
        return request;
    }
    @Test void runningJobProjectsBoundHostRetryWithoutPublishingRawProviderText() {
        service.run(7,4,REQUEST);
        var unit=unit();
        when(tasks.unitByTask(42)).thenReturn(Optional.of(new AgentUnitRow(unit.unitId(),unit.userId(),unit.taskId(),unit.projectId(),unit.purpose(),unit.tokenHash(),unit.status(),null,null,null,null,null,null,null,false,"模型连接暂时中断，正在自动重连（第 1/3 次）",now,null)));
        assertEquals("模型连接暂时中断，正在自动重连（第 1/3 次）",service.get(7,4,42).progressText());
        when(tasks.unitByTask(42)).thenReturn(Optional.of(new AgentUnitRow(unit.unitId(),999,unit.taskId(),unit.projectId(),unit.purpose(),unit.tokenHash(),unit.status(),null,null,null,null,null,null,null,false,"private text",now,null)));
        assertEquals("正在准备模型请求…",service.get(7,4,42).progressText());
    }
    @Test void modelTimeLimitHasSpecificControlledTerminalReasonAndDoesNotKeepRetryStage() {
        service.run(7,4,REQUEST);
        service.complete(unit(),task.get(),new UnitResult("u","failed","","Run time limit reached", "run1",true));
        assertEquals("STUDIO_MODEL_TIMEOUT",task.get().errorCode());
        var result=service.get(7,4,42);assertNull(result.progressText());assertTrue(result.errorMessage().startsWith("模型响应超时"));
        verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void knownUpstreamFailureCodesKeepAuthenticationDistinctFromRecoverableTransportProblems() {
        service.run(7,4,REQUEST);
        for(String code:List.of("UPSTREAM_RESPONSE_INTERRUPTED","UPSTREAM_UNAVAILABLE","UPSTREAM_RATE_LIMITED","UPSTREAM_AUTH_FAILED","UPSTREAM_USAGE_UNCONFIRMED")) {
            service.complete(unit(),task.get(),new UnitResult("u","failed","",code,"run1",true));
            assertEquals(code,task.get().errorCode());
            var result=service.get(7,4,42);
            assertFalse(result.errorMessage().contains("UPSTREAM_"));
            assertEquals(com.vimix.agent.model.TextModelFailure.from(code).message(),result.errorMessage());
        }
        service.complete(unit(),task.get(),new UnitResult("u","failed","","Provider JSON ended before completion","run1",true));
        assertEquals("UPSTREAM_RESPONSE_INTERRUPTED",task.get().errorCode());
        verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void refusedRecoveryBudgetIsVisibleWithoutDiscardingDraftOrChangingBilling() {
        service.run(7,4,REQUEST);
        clearInvocations(billing);
        for(String detail:List.of("TEXT_BUDGET_EXHAUSTED","Billing refused: TEXT_BUDGET_EXHAUSTED",
                "Billing refused: 剩余授权积分不足以覆盖本次模型请求上限")) {
            service.complete(unit(),task.get(),new UnitResult("u","failed","",detail,"run1",true));
            assertEquals("TEXT_BUDGET_EXHAUSTED",task.get().errorCode());
            assertTrue(service.get(7,4,42).errorMessage().contains("调整预算重新授权"));
        }
        verify(billing,never()).releaseUnused(anyLong());verify(billing,never()).finalizeAuthorization(anyLong());
        verify(rows,never()).result(anyLong(),anyString(),any());
        verify(documents,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    private RunRequest originalRun(Map<String,Object> request) {
        return new RunRequest("ORIGINAL_STORYBOARD",2,"request_test_1",10L,20L,"high",30L,null,null,request);
    }
    private AgentUnitRow unit(){return new AgentUnitRow("u",7,42,4L,"STUDIO","hash","RUNNING",null,null,null,null,null,null,null,false,null,now,null);}
    private TaskRow copy(TaskRow t,String status,String code,String message){return new TaskRow(42,t.userId(),t.projectId(),t.messageId(),t.taskType(),status,t.idempotencyKey(),t.planVersionId(),t.referenceVideoId(),t.authorizationId(),t.modelConfigId(),t.priceVersionId(),t.progressDone(),t.progressTotal(),t.sdkUnitId(),t.sdkRunId(),code,message,t.isDev(),t.createdAt(),now);}
}
