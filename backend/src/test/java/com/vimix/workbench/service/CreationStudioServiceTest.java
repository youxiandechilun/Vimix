package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.service.AssetService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.service.BillingService;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.CreationStudioModels.*;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

class CreationStudioServiceTest {
    @Test void videoBatchFreezesEveryPromptAndImageRoleWithoutCallingGeneration() {
        when(assets.get(7,21)).thenReturn(new AssetRow(21,7,"IMAGE","首帧",null,null,null,"UPLOAD",null,now,now));
        when(assets.get(7,22)).thenReturn(new AssetRow(22,7,"IMAGE","参考",null,null,null,"UPLOAD",null,now,now));
        String prompt="  保留完整提示词\n"+"😀".repeat(9000)+"  ";
        service.mediaPlans(7,4,new MediaBatchPlan("批量",List.of(
                new MediaPlan("VIDEO",prompt,"第一镜","9:16",List.of(22L),1,5,21L),
                new MediaPlan("VIDEO","第二镜纯文本","第二镜","9:16",List.of(),1,6,null))));
        var draft=ArgumentCaptor.forClass(PlanService.PlanDraft.class);
        verify(plans).saveStudio(eq(7L),eq(4L),draft.capture(),eq("VIDEO"));
        assertEquals(2,draft.getValue().shots().size());
        assertEquals(prompt,draft.getValue().shots().getFirst().prompt());
        assertEquals(21L,draft.getValue().shots().getFirst().firstFrameAssetId());
        assertEquals(List.of(22L),draft.getValue().shots().getFirst().assetIds());
        assertEquals("TEXT_TO_VIDEO",draft.getValue().shots().getLast().generationMethod());
    }
    @Test void videoBatchRejectsMixedKindsRatiosAndMoreThan300WithoutPartialPlans() {
        var video=new MediaPlan("VIDEO","画面","镜头","9:16",List.of(),1,5,null);
        assertThrows(BusinessException.class,()->service.mediaPlans(7,4,new MediaBatchPlan("批量",java.util.Collections.nCopies(301,video))));
        assertThrows(BusinessException.class,()->service.mediaPlans(7,4,new MediaBatchPlan("批量",List.of(video,new MediaPlan("IMAGE","图片","图片","9:16",List.of(),1,null)))));
        assertThrows(BusinessException.class,()->service.mediaPlans(7,4,new MediaBatchPlan("批量",List.of(video,new MediaPlan("VIDEO","画面","镜头","16:9",List.of(),1,5)))));
        verifyNoInteractions(plans);
    }
    @Test void original300ShotLimitIsPreservedInOneStudioBatch() {
        var video=new MediaPlan("VIDEO","画面","镜头","9:16",List.of(),1,5,null);
        service.mediaPlans(7,4,new MediaBatchPlan("批量",java.util.Collections.nCopies(300,video)));
        var draft=ArgumentCaptor.forClass(PlanService.PlanDraft.class);
        verify(plans).saveStudio(eq(7L),eq(4L),draft.capture(),eq("VIDEO"));
        assertEquals(300,draft.getValue().shots().size());
    }
    private CreationStudioMapper rows;
    private ProjectMapper projects;
    private ProjectService owned;
    private PlanService plans;
    private AssetService assets;
    private CreationStudioService service;
    private final Instant now=Instant.parse("2026-10-27T00:00:00Z");
    private final JsonMapper json=JsonMapper.builder().build();

    @BeforeEach void setup() {
        rows=mock(CreationStudioMapper.class); projects=mock(ProjectMapper.class); owned=mock(ProjectService.class);
        plans=mock(PlanService.class); assets=mock(AssetService.class);
        var project=new ProjectRow(4,7,null,"SAME_STYLE","NONE","创作空间","DRAFT",null,null,null,null,null,now,now);
        when(projects.lock(4)).thenReturn(Optional.of(project));
        when(owned.get(7,4)).thenReturn(project);
        when(rows.find(4)).thenReturn(Optional.empty()); when(rows.lock(4)).thenReturn(Optional.empty());
        when(plans.saveStudio(eq(7L),eq(4L),any(),anyString())).thenAnswer(call->{
            PlanService.PlanDraft draft=call.getArgument(2);
            var plan=mock(com.vimix.workbench.model.WorkbenchRows.PlanRow.class);when(plan.id()).thenReturn(200L);
            var shots=new java.util.ArrayList<com.vimix.workbench.model.WorkbenchRows.ShotRow>();
            for (int index=0;index<draft.shots().size();index++) {
                var item=draft.shots().get(index);
                shots.add(new com.vimix.workbench.model.WorkbenchRows.ShotRow(1000+index,200,index+1,item.durationMs(),item.visual(),item.copyText(),
                        item.subtitle(),item.audioNote(),item.generationMethod(),item.prompt(),item.sourceRange(),false));
            }
            return new PlanService.PlanDetail(plan,shots,Map.of());
        });
        service=new CreationStudioService(rows,projects,owned,plans,assets,json,Clock.fixed(now,ZoneOffset.UTC));
    }

    @Test void anotherAccountCannotReadOrOverwriteDocument() {
        doThrow(BusinessException.notFound()).when(owned).get(8,4);
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.get(8,4)).code());
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.save(8,4,new SaveDocument(0,doc("别人")))).code());
        verify(rows,never()).insert(anyLong(),anyString(),any()); verify(rows,never()).find(4);
    }
    @Test void screenplayDraftRecommendationAndBackupPersistWithoutRequiringCompletedIdeaOrGeneratingMedia(){
        var document=new java.util.LinkedHashMap<String,Object>(doc(""));var brief=CreationStudioScriptPolicyTest.brief();brief.put("idea","");
        document.put("scriptBrief",brief);document.put("scriptDraft","用户待编辑的剧本");document.put("scriptRecommendationIdea","");
        document.put("scriptBackup",Map.of("script","旧剧本","createdAt",now.toString()));
        var saved=service.save(7,4,new SaveDocument(0,document));assertEquals("",saved.document().get("script"));assertEquals(brief,saved.document().get("scriptBrief"));
        assertEquals("用户待编辑的剧本",saved.document().get("scriptDraft"));assertEquals(document.get("scriptBackup"),saved.document().get("scriptBackup"));
        verifyNoInteractions(plans,assets);
    }
    @Test void optionalStaticFirstFrameSurvivesDocumentSaveAndReadWithoutChangingDynamicVisual() {
        var document=new java.util.LinkedHashMap<String,Object>(doc("林夏拿起信。"));
        String first="  人物位于左侧，手尚未拿起信；右侧窗光、木桌材质和后景虚化均保留。\n同一张0秒画面。  ";
        document.put("shots",List.of(Map.of("id","shot-one","firstFramePrompt",first,"visual","随后拿起信")));
        var saved=service.save(7,4,new SaveDocument(0,document));
        when(rows.find(4)).thenReturn(Optional.of(new Row(4,saved.revision(),json.writeValueAsString(saved.document()),now)));
        var restored=(Map<?,?>)((List<?>)service.get(7,4).document().get("shots")).getFirst();
        assertEquals(first,restored.get("firstFramePrompt"));assertEquals("随后拿起信",restored.get("visual"));
        verifyNoInteractions(plans,assets);
    }
    @Test void optionalAiVideoPromptRoundTripsExactlyAndMalformedBodiesDoNotWriteADocument() {
        String body=" \r\n[0–4秒] 林夏在桌前拿起信，镜末保持持信状态。\t";
        var document=new java.util.LinkedHashMap<String,Object>(doc("林夏拿起信。"));
        document.put("shots",List.of(Map.of("id","one","visual","拿信","videoPrompt",body,"prompt","原手写补充","promptOverride",true)));
        var saved=service.save(7,4,new SaveDocument(0,document));
        when(rows.find(4)).thenReturn(Optional.of(new Row(4,saved.revision(),json.writeValueAsString(saved.document()),now)));
        var shot=(Map<?,?>)((List<?>)service.get(7,4).document().get("shots")).getFirst();
        assertEquals(body,shot.get("videoPrompt"));assertEquals("原手写补充",shot.get("prompt"));assertEquals(true,shot.get("promptOverride"));
        clearInvocations(rows);
        for(Object invalid:List.of(123,true," ","文".repeat(16001))){
            var changed=new java.util.LinkedHashMap<String,Object>(document);changed.put("shots",List.of(Map.of("id","one","videoPrompt",invalid)));
            assertThrows(BusinessException.class,()->service.save(7,4,new SaveDocument(0,changed)));
        }
        verify(rows,never()).insert(anyLong(),anyString(),any());verify(rows,never()).update(anyLong(),anyLong(),anyString(),any());
    }
    @Test void documentRejectsMalformedStaticFrameButKeepsHistoricalShotsWithoutIt() {
        for(Object invalid:List.of("图".repeat(2001),123)) {
            var document=new java.util.LinkedHashMap<String,Object>(doc("林夏拿起信。"));
            document.put("shots",List.of(Map.of("id","one","firstFramePrompt",invalid)));
            assertThrows(BusinessException.class,()->service.save(7,4,new SaveDocument(0,document)));
        }
        assertDoesNotThrow(()->service.save(7,4,new SaveDocument(0,doc("旧剧本"))));
    }
    @Test void malformedScreenplayDraftAndRecommendationSourceDoNotPersist(){
        for(var value:List.of(Map.of("scriptDraft",(Object)"长".repeat(50001)),Map.of("scriptRecommendationIdea",(Object)"想".repeat(4001)),
                Map.of("scriptBackup",(Object)Map.of("script","旧剧本","createdAt",123)))) {
            var document=new java.util.LinkedHashMap<String,Object>(doc(""));document.putAll(value);
            assertThrows(BusinessException.class,()->service.save(7,4,new SaveDocument(0,document)));
        }
        verify(rows,never()).insert(anyLong(),anyString(),any());
    }

    @Test void staleDifferentEditNeverOverwritesAndLostAcknowledgementCanRecover() {
        var saved=new Row(4,2,json.writeValueAsString(doc("新版")),now);
        when(rows.lock(4)).thenReturn(Optional.of(saved));
        assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,
                ()->service.save(7,4,new SaveDocument(1,doc("旧版")))).code());
        assertEquals(2,service.save(7,4,new SaveDocument(1,doc("新版"))).revision());
        verify(rows,never()).update(anyLong(),anyLong(),anyString(),any());
    }

    @Test void mediaDraftIsExplicitStaticImageAndDoesNotStartVideoOrGeneration() {
        service.mediaPlan(7,4,new MediaPlan("IMAGE","雨夜街道","夜景","1:1",List.of(),4,null));
        var draft=ArgumentCaptor.forClass(PlanService.PlanDraft.class);
        verify(plans).saveStudio(eq(7L),eq(4L),draft.capture(),eq("IMAGE"));
        assertEquals(4,draft.getValue().shots().size());
        assertTrue(draft.getValue().shots().stream().allMatch(s->s.generationMethod().equals("TEXT_TO_IMAGE")));
        assertEquals("1:1",draft.getValue().aspectRatio());
        verifyNoMoreInteractions(plans);
    }

    @Test void mediaReferencesAreOwnedImagesAndLimitsAreNotSilentlyTruncated() {
        when(assets.get(7,20)).thenReturn(new AssetRow(20,7,"VIDEO","素材",null,null,null,"UPLOAD",null,now,now));
        assertThrows(BusinessException.class,()->service.mediaPlan(7,4,new MediaPlan("IMAGE","画面",null,"1:1",List.of(20L),1,null)));
        assertThrows(BusinessException.class,()->service.mediaPlan(7,4,new MediaPlan("VIDEO","画面",null,"9:16",List.of(),1,31)));
        assertThrows(BusinessException.class,()->service.mediaPlan(7,4,new MediaPlan("IMAGE","画面",null,"5:4",List.of(),1,null)));
        assertThrows(BusinessException.class,()->service.mediaPlan(7,4,new MediaPlan("IMAGE","画面",null,"1:1",List.of(),8,null)));
        assertThrows(BusinessException.class,()->service.mediaPlan(7,4,new MediaPlan("IMAGE","字".repeat(20001),null,"1:1",List.of(),1,null)));
        verifyNoInteractions(plans);
    }

    @Test void videoFirstFrameAndReferencesRemainSeparateAndPreserveAspectRatio() {
        for(long id:List.of(20L,21L)) when(assets.get(7,id)).thenReturn(new AssetRow(id,7,"IMAGE","图",null,null,null,"UPLOAD",null,now,now));
        service.mediaPlan(7,4,new MediaPlan("VIDEO","起身跳舞","跳舞","16:9",List.of(21L),1,5,20L));
        var draft=ArgumentCaptor.forClass(PlanService.PlanDraft.class);
        verify(plans).saveStudio(eq(7L),eq(4L),draft.capture(),eq("VIDEO"));
        assertEquals("16:9",draft.getValue().aspectRatio());
        assertEquals("IMAGE_TO_VIDEO",draft.getValue().shots().getFirst().generationMethod());
        assertEquals(20L,draft.getValue().shots().getFirst().firstFrameAssetId());
        assertEquals(List.of(21L),draft.getValue().shots().getFirst().assetIds());
        assertThrows(BusinessException.class,()->service.mediaPlan(7,4,new MediaPlan("VIDEO","跳舞",null,"16:9",List.of(20L),1,5,20L)));
    }

    @Test void videoReferencesWithoutFirstFrameAreNotReinterpretedAsFirstFrame() {
        for(long id:List.of(20L,21L)) when(assets.get(7,id)).thenReturn(new AssetRow(id,7,"IMAGE","图",null,null,null,"UPLOAD",null,now,now));
        service.mediaPlan(7,4,new MediaPlan("VIDEO","人物转身",null,"9:16",List.of(20L,21L),1,5,null));
        var draft=ArgumentCaptor.forClass(PlanService.PlanDraft.class);
        verify(plans).saveStudio(eq(7L),eq(4L),draft.capture(),eq("VIDEO"));
        assertEquals("REFERENCE_TO_VIDEO",draft.getValue().shots().getFirst().generationMethod());
        assertNull(draft.getValue().shots().getFirst().firstFrameAssetId());
        assertEquals(List.of(20L,21L),draft.getValue().shots().getFirst().assetIds());
    }

    @Test void oversizedOriginalScriptAndInvalidAssetKindsAreRejectedBeforeStorage() {
        assertThrows(BusinessException.class,()->service.save(7,4,new SaveDocument(0,doc("字".repeat(50001)))));
        assertThrows(BusinessException.class,()->service.save(7,4,new SaveDocument(0,Map.of("schemaVersion",1.2))));
        assertThrows(BusinessException.class,()->service.save(7,4,new SaveDocument(0,
                Map.of("schemaVersion",1,"assets",List.of(Map.of("kind","invalid"))))));
        verify(rows,never()).insert(anyLong(),anyString(),any());
    }

    @Test void batchAssetPreparationCreatesOneImagePlanInRequestedOrderWithoutStartingExecution() {
        savedAssetDefinitions(List.of("hero","other"));
        for(long id:List.of(91L,12L,58L)) when(assets.get(7,id)).thenReturn(new AssetRow(id,7,"IMAGE","参考图",null,null,null,"UPLOAD",null,now,now));
        service.assetPlans(7,4,new AssetPlans(3,"角色设定图","16:9",List.of(
                new AssetPlanItem("hero","同一角色的正侧背全身",List.of(91L,12L,91L,58L)),
                new AssetPlanItem("other","另一独立角色三视图",List.of()))));
        var draft=ArgumentCaptor.forClass(PlanService.PlanDraft.class);
        verify(plans).saveStudio(eq(7L),eq(4L),draft.capture(),eq("IMAGE"));
        assertEquals("16:9",draft.getValue().aspectRatio());assertEquals(2,draft.getValue().shots().size());
        assertEquals("同一角色的正侧背全身",draft.getValue().shots().getFirst().prompt());
        assertEquals(List.of(91L,12L,58L),draft.getValue().shots().getFirst().assetIds());
        assertEquals("IMAGE_EDIT",draft.getValue().shots().getFirst().generationMethod());
        assertEquals("TEXT_TO_IMAGE",draft.getValue().shots().getLast().generationMethod());
        verifyNoMoreInteractions(plans);
    }

    @Test void batchAssetCountAcceptsAllThreeCategoriesInOneBatchButRejectsOverThreeHundred() {
        var hundred=java.util.stream.IntStream.range(0,300).mapToObj(i->new AssetPlanItem("asset-"+i,"静态主体"+i,List.<Long>of())).toList();
        savedAssetDefinitions(hundred.stream().map(AssetPlanItem::assetKey).toList());
        service.assetPlans(7,4,new AssetPlans(3,null,"1:1",hundred));
        service.assetPlans(7,4,new AssetPlans(3,null,"16:9",List.of(hundred.getFirst())));
        var draft=ArgumentCaptor.forClass(PlanService.PlanDraft.class);
        verify(plans,times(2)).saveStudio(eq(7L),eq(4L),draft.capture(),eq("IMAGE"));
        assertEquals(300,draft.getAllValues().getFirst().shots().size());assertEquals(1,draft.getAllValues().getLast().shots().size());
        assertThrows(BusinessException.class,()->service.assetPlans(7,4,new AssetPlans(3,null,"1:1",List.of())));
        var tooMany=new java.util.ArrayList<>(hundred);tooMany.add(new AssetPlanItem("asset-300","主体",List.of()));
        assertThrows(BusinessException.class,()->service.assetPlans(7,4,new AssetPlans(3,null,"1:1",tooMany)));
        verifyNoMoreInteractions(plans);
    }

    @Test void batchAssetVersionAndOwnershipAreCheckedBeforeSavingOrLookingUpReferences() {
        var items=List.of(new AssetPlanItem("hero","人物三视图",List.of(91L)));
        when(rows.lock(4)).thenReturn(Optional.of(new Row(4,3,json.writeValueAsString(doc("原文")),now)));
        assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->service.assetPlans(7,4,new AssetPlans(2,null,"16:9",items))).code());
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.assetPlans(8,4,new AssetPlans(3,null,"16:9",items))).code());
        verifyNoInteractions(plans,assets);
    }

    @Test void batchAssetRejectsDuplicateKeysUnsupportedRatioAndUnownedOrExcessiveReferences() {
        savedAssetDefinitions(List.of("hero"));
        var one=new AssetPlanItem("hero","人物三视图",List.<Long>of());
        assertThrows(BusinessException.class,()->service.assetPlans(7,4,new AssetPlans(3,null,"5:4",List.of(one))));
        assertThrows(BusinessException.class,()->service.assetPlans(7,4,new AssetPlans(3,null,"16:9",List.of(one,one))));
        assertThrows(BusinessException.class,()->service.assetPlans(7,4,new AssetPlans(3,null,"16:9",List.of(new AssetPlanItem("hero","人物三视图",List.of(1L,2L,3L,4L,5L,6L,7L,8L))))));
        when(assets.get(7,91)).thenThrow(BusinessException.notFound());
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->service.assetPlans(7,4,new AssetPlans(3,null,"16:9",List.of(new AssetPlanItem("hero","人物三视图",List.of(91L)))))).code());
        verifyNoInteractions(plans);
    }
    @Test void lockedSettingCannotPrepareAnotherImageBeforeReferenceOrBillingWork() {
        var document=new java.util.LinkedHashMap<String,Object>(doc("林夏走入房间。"));
        document.put("assets",List.of(Map.of("id","hero","kind","character","name","林夏","description","原始设定","identityLocked",true)));
        when(rows.lock(4)).thenReturn(Optional.of(new Row(4,3,json.writeValueAsString(document),now)));
        assertThrows(BusinessException.class,()->service.assetPlans(7,4,new AssetPlans(3,"重新生成","2:1",List.of(new AssetPlanItem("hero","替换人物",List.of(91L))))));
        verifyNoInteractions(plans,assets);
    }

    @Test void settingsRequireACurrentNamedAuthoredDefinitionRatherThanJustAClientPrompt() {
        var item=new AssetPlanItem("hero","通用图板模板生成的非空提示词",List.of(91L));
        var request=new AssetPlans(3,null,"16:9",List.of(item));
        savedAssetRows(List.of(Map.of("id","another","kind","character","name","现有角色","description","蓝衣")));
        assertTrue(assertThrows(BusinessException.class,()->service.assetPlans(7,4,request)).getMessage().contains("不在当前项目"));
        savedAssetRows(List.of(Map.of("id","hero","kind","character","name","　\u00a0","description","蓝衣")));
        assertTrue(assertThrows(BusinessException.class,()->service.assetPlans(7,4,request)).getMessage().contains("名称"));
        savedAssetRows(List.of(Map.of("id","hero","kind","character","name"," 未命名角色（３） ","description","蓝衣")));
        assertTrue(assertThrows(BusinessException.class,()->service.assetPlans(7,4,request)).getMessage().contains("名称"));
        savedAssetRows(List.of(Map.of("id","hero","kind","character","name","主角","description","　","imagePrompt","\u200b")));
        assertTrue(assertThrows(BusinessException.class,()->service.assetPlans(7,4,request)).getMessage().contains("描述或自定义"));
        savedAssetRows(List.of(Map.of("id","hero","kind","character","name","主角","description","蓝衣","identityId","deleted")));
        assertTrue(assertThrows(BusinessException.class,()->service.assetPlans(7,4,request)).getMessage().contains("主角色已删除"));
        verifyNoInteractions(plans,assets);

        savedAssetRows(List.of(Map.of("id","hero","kind","character","name","主角","description","","imagePrompt","短黑发，蓝色外套")));
        when(assets.get(7,91)).thenReturn(new AssetRow(91,7,"IMAGE","本人参考图",null,null,null,"UPLOAD",null,now,now));
        var plan=service.assetPlans(7,4,request);
        assertEquals("hero",plan.studioAssetItems().get(1000L).assetKey());
        var draft=ArgumentCaptor.forClass(PlanService.PlanDraft.class);
        verify(plans).saveStudio(eq(7L),eq(4L),draft.capture(),eq("IMAGE"));
        assertEquals(List.of(91L),draft.getValue().shots().getFirst().assetIds());
    }

    @Test void unsubmittedAssetPlanRechecksDeletedTargetsBeforeBillingAndKnownReceiptsReturnFirst() {
        var tasks=mock(TaskMapper.class);var billing=mock(BillingService.class);var planner=mock(GenerationPlanner.class);
        var plan=mock(PlanRow.class);
        when(plan.id()).thenReturn(50L);when(plan.projectId()).thenReturn(4L);
        when(plan.status()).thenReturn("DRAFT");when(plan.outputKind()).thenReturn("IMAGE");
        var detail=new PlanService.PlanDetail(plan,List.of(),Map.of());
        when(plans.detail(7,50)).thenReturn(detail);
        var unit=new GenerationPlanner.UnitPlan(1,"IMAGE",61,1,"TEXT_TO_IMAGE",null,false,"冻结图片提示词",1000,List.of(),null);
        when(rows.assetPlanItems(50)).thenReturn(List.of(new AssetPlanRow(61,"hero",null,"16:9")));
        when(planner.quote(7,detail,detail.shots(),3L,null,"IMAGES",Map.of())).thenReturn(new GenerationPlanner.Quote(50,
                List.of(new GenerationPlanner.QuoteLine("IMAGE",3,"图片",8,10,1,10,false,"EXPLICIT")),
                10,100,0,List.of(),List.of(unit),"IMAGES"));
        var generation=new GenerationService(plans,planner,billing,tasks,projects,null,null,json,Clock.systemUTC(),null,null,null,null,null);
        ReflectionTestUtils.setField(generation,"studioAssetPlans",service);
        var request=new GenerationService.ConfirmRequest("setting-image-key",3L,null,10L,"IMAGES",null);

        savedAssetDefinitions(List.of("hero"));
        assertDoesNotThrow(()->service.validateAssetPlanConfirmation(4,50,List.of(unit),true));
        savedAssetRows(List.of());
        assertTrue(assertThrows(BusinessException.class,()->generation.confirm(7,50,request)).getMessage().contains("已删除"));
        verifyNoInteractions(billing);

        var accepted=mock(TaskRow.class);
        when(tasks.findByKey(7,"generate:50:setting-image-key")).thenReturn(Optional.of(accepted));
        clearInvocations(rows,plans);
        assertSame(accepted,generation.confirm(7,50,request));
        verifyNoInteractions(rows,plans,billing);
    }

    @Test void twoToOneIsOnlyAnImageAspectAndIsPreservedInSingleAndBatchPlans() {
        savedAssetDefinitions(List.of("hero"));
        service.mediaPlan(7,4,new MediaPlan("IMAGE","人物三视图",null,"2:1",List.of(),1,null));
        service.assetPlans(7,4,new AssetPlans(3,null,"2:1",List.of(new AssetPlanItem("hero","人物三视图",List.of()))));
        var draft=ArgumentCaptor.forClass(PlanService.PlanDraft.class);
        verify(plans,times(2)).saveStudio(eq(7L),eq(4L),draft.capture(),eq("IMAGE"));
        assertTrue(draft.getAllValues().stream().allMatch(item->"2:1".equals(item.aspectRatio())));
        assertThrows(BusinessException.class,()->service.mediaPlan(7,4,new MediaPlan("VIDEO","镜头",null,"2:1",List.of(),1,5)));
    }

    @Test void identityEdgesAndEachItemAspectArePersistedFromSavedRelationshipInOnePlan() {
        var document=new java.util.LinkedHashMap<String,Object>(doc("林夏穿上雨衣，走进咖啡店。"));
        document.put("assets",List.of(Map.of("id","hero","kind","character","name","林夏","description","长发成年女子"),
                Map.of("id","look","kind","character","name","雨衣","identityId","hero","description","穿蓝色雨衣"),
                Map.of("id","scene","kind","scene","name","咖啡店","description","安静的咖啡店")));
        when(rows.lock(4)).thenReturn(Optional.of(new Row(4,3,json.writeValueAsString(document),now)));
        var input=List.of(new AssetPlanItem("hero","人物",List.of(),null,"2:1"),new AssetPlanItem("look","雨衣",List.of(),"hero","2:1"),
                new AssetPlanItem("scene","咖啡店",List.of(),null,"1:1"));
        var result=service.assetPlans(7,4,new AssetPlans(3,null,"2:1",input));
        assertEquals(1000L,result.studioAssetItems().get(1001L).identitySourceShotId());
        assertEquals("1:1",result.studioAssetItems().get(1002L).aspectRatio());
        verify(rows,times(3)).insertAssetPlan(any());
        assertThrows(BusinessException.class,()->service.assetPlans(7,4,new AssetPlans(3,null,"2:1",List.of(input.get(1),input.get(0)))));
        assertThrows(BusinessException.class,()->service.assetPlans(7,4,new AssetPlans(3,null,"2:1",List.of(input.get(0),new AssetPlanItem("scene","咖啡店",List.of(),"hero","1:1")))));
        verify(plans,times(1)).saveStudio(anyLong(),anyLong(),any(),anyString());
    }

    private static Map<String,Object> doc(String script) {
        return Map.of("schemaVersion",1,"script",script,"assets",List.of(),"shots",List.of(),"settings",Map.of());
    }

    private void savedAssetDefinitions(List<String> keys) {
        var definitions=java.util.stream.IntStream.range(0,keys.size()).mapToObj(index->Map.<String,Object>of(
                "id",keys.get(index),"kind",List.of("character","scene","prop").get(index/100),
                "name",keys.get(index),"description","有作者填写的设定描述")).toList();
        savedAssetRows(definitions);
    }

    private void savedAssetRows(List<Map<String,Object>> definitions) {
        var document=new java.util.LinkedHashMap<>(doc("原文"));document.put("assets",definitions);
        var row=new Row(4,3,json.writeValueAsString(document),now);
        when(rows.lock(4)).thenReturn(Optional.of(row));when(rows.find(4)).thenReturn(Optional.of(row));
    }

    @Test void mediaOriginIsPersistedWhileSettingPlansRemainCreative() {
        var plan=service.mediaPlan(7,4,new MediaPlan("IMAGE","自然光人像","人像","1:1",List.of(),1,null));
        verify(rows).markMedia(plan.plan().id());
    }

    @Test void settingHistoryUsesServerMappingsAndEnforcesProjectOwnership() {
        when(rows.assetPlanIds(4)).thenReturn(List.of(200L));
        var plan=mock(PlanService.PlanDetail.class);
        when(plans.detail(7,200)).thenReturn(plan);
        assertEquals(List.of(plan),service.assetPlanHistory(7,4));
        verify(owned).get(7,4);
        doThrow(BusinessException.notFound()).when(owned).get(8,4);
        assertThrows(BusinessException.class,()->service.assetPlanHistory(8,4));
        verify(plans,never()).detail(8,200);
    }
}
