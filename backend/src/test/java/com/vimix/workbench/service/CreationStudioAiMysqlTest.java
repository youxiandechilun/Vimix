package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.*;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.mapper.CreationStudioAiMapper;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.model.CreationStudioAiModels.*;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.transaction.support.TransactionTemplate;

/** Random private database only; model and billing boundary are mocked, never paid provider calls. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches="jdbc:mysql://(127\\.0\\.0\\.1|localhost):.*")
class CreationStudioAiMysqlTest extends ProjectConversationMysqlFixture {
    private CreationStudioAiService ai;
    private CreationStudioAiMapper results;
    private CreationStudioMapper documents;
    private BillingService billing;
    private AgentUnitService units;

    @BeforeAll void studioFixture() throws Exception {
        documents=mapper(CreationStudioMapper.class);results=mapper(CreationStudioAiMapper.class);
        billing=mock(BillingService.class);units=mock(AgentUnitService.class);var catalog=mock(ModelCatalogService.class);
        var model=new ModelRow(10,"text","文字模型","TEXT","openai-responses","provider",null,null,"m",false,
                "high",128000,16000,"text",null,true,"v1",true,false,false,clock.instant(),null);
        var price=new PriceRow(20,10,1,BigDecimal.ONE,BigDecimal.TEN,BigDecimal.ZERO,BigDecimal.ZERO,null,null,clock.instant(),true,clock.instant());
        when(catalog.resolve(anyLong(),eq(Kind.TEXT),eq(10L))).thenReturn(new Resolved(model,price,"EXPLICIT"));
        when(billing.authorize(any())).thenAnswer(call->{var req=(BillingService.AuthorizationRequest)call.getArgument(0);
            return new AuthorizationRow(80,req.userId(),req.idempotencyKey(),req.purpose(),req.projectId(),null,null,
                    req.modelConfigId(),req.priceVersionId(),req.maxMicro(),0,0,"RESERVED",0,0,BigDecimal.ZERO,false,clock.instant());});
        when(billing.lockAuthorization(80)).thenReturn(new AuthorizationRow(80,1,"key","STUDIO",null,null,null,
                10,20,30000000,0,0,"RESERVED",0,0,BigDecimal.ZERO,false,clock.instant()));
        var transactions=new TransactionTemplate(manager);
        ai=new CreationStudioAiService(results,documents,projects,projectService,tasks,
                new TaskCreationService(tasks,userTasks,projects,transactions),catalog,billing,units,transactions,json,clock);
    }
    @BeforeEach void clearCalls(){clearInvocations(billing,units);}

    @Test void concurrentSameKeyCreatesOneTaskSnapshotAndOneSdkSubmission() throws Exception {
        long user=user(),project=project(user).id();save(project);
        try(var pool=Executors.newFixedThreadPool(2)) {
            Callable<Job> request=()->ai.run(user,project,request("request_same_key"));
            var calls=pool.invokeAll(List.of(request,request));
            assertEquals(calls.getFirst().get().taskId(),calls.getLast().get().taskId());
        }
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM project_studio_ai WHERE project_id=?",Integer.class,project));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM business_task WHERE project_id=?",Integer.class,project));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM user_task_entry e JOIN business_task t ON t.id=e.task_id WHERE t.project_id=?",Integer.class,project));
        verify(units,times(1)).start(any());verify(billing,never()).releaseUnused(anyLong());
    }
    @Test void activeOrChangedRequestNeverBecomesAnotherTaskOrReusesAuthorizationForNewContent() {
        long user=user(),project=project(user).id();save(project);var original=ai.run(user,project,request("request_original"));
        assertThrows(BusinessException.class,()->ai.run(user,project,request("request_different")));
        assertThrows(BusinessException.class,()->ai.run(user,project,new RunRequest("ASSETS",1,"request_original",10L,20L,"high",31L)));
        assertEquals(original.taskId(),ai.run(user,project,request("request_original")).taskId());
        verify(billing,times(1)).authorize(any());verify(units,times(1)).start(any());
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->ai.get(user+1,project,original.taskId())).code());
    }
    @Test void completedSuggestionsRetainSourceRevisionWithoutOverwritingLaterUserEdits() {
        long user=user(),project=project(user).id();save(project);var original=ai.run(user,project,request("request_completion"));
        String newer=json.writeValueAsString(Map.of("schemaVersion",1,"script","用户随后改成了新剧本。","assets",List.of(),"shots",List.of()));
        assertEquals(1,documents.update(project,1,newer,clock.instant()));
        ai.complete(new AgentUnitRow("unit",user,original.taskId(),project,"STUDIO","hash","RUNNING",null,null,null,null,null,null,null,false,null,clock.instant(),null),
                tasks.find(original.taskId()).orElseThrow(),new UnitResult("unit","completed",json.writeValueAsString(Map.of("assets",List.of(
                        Map.of("kind","character","name","林夏","description","外观未说明","sourceText","林夏")))),null,"run",true));
        var complete=ai.get(user,project,original.taskId());
        assertEquals("SUCCEEDED",complete.status());assertEquals(1,complete.sourceRevision());assertEquals("林夏拿起信。",complete.sourceScript());
        assertNotNull(complete.result());assertEquals(json.readTree(newer),json.readTree(documents.find(project).orElseThrow().documentJson()));
        assertEquals(2,documents.find(project).orElseThrow().revision());
        assertEquals(1,ai.recent(user,project).size());
    }
    @Test void descriptionOperationPersistsExactTargetAndCompletesWithoutEditingTheLiveDocument() {
        long user=user(),project=project(user).id();
        var target=Map.of("id","actor","kind","character","name"," 林夏 ","description"," 原外观 ");
        String source=json.writeValueAsString(Map.of("schemaVersion",1,"script","林夏拿起信。","assets",List.of(target),"shots",List.of(),"settings",Map.of()));
        documents.insert(project,source,clock.instant());
        var request=new RunRequest("ASSET_DESCRIPTION",1,"request_description",10L,20L,"high",30L,"actor");
        var original=ai.run(user,project,request);
        assertEquals("ASSET_DESCRIPTION",original.operation());assertEquals(" 原外观 ",original.targetAsset().description());
        String newer=source.replace(" 原外观 ","用户随后修改");
        assertEquals(1,documents.update(project,1,newer,clock.instant()));
        ai.complete(new AgentUnitRow("unit",user,original.taskId(),project,"STUDIO","hash","RUNNING",null,null,null,null,null,null,null,false,null,clock.instant(),null),
                tasks.find(original.taskId()).orElseThrow(),new UnitResult("unit","completed","{\"description\":\"优化后的静态描述\"}",null,"run",true));
        var completed=ai.get(user,project,original.taskId());
        assertEquals("SUCCEEDED",completed.status());assertEquals(original.targetAsset(),completed.targetAsset());
        assertEquals("优化后的静态描述",((Map<?,?>)completed.result().get("assetDescription")).get("description"));
        assertEquals(json.readTree(newer),json.readTree(documents.find(project).orElseThrow().documentJson()));
        assertEquals(original.taskId(),ai.run(user,project,request).taskId());verify(units,times(1)).start(any());
    }
    @Test void auditPersistsCoverageAndFrozenUploadedAssetsWithoutOverwritingConcurrentEdits() {
        long user=user(),project=project(user).id();
        var asset=Map.of("id","actor","kind","character","name","林夏","description","原外观","assetId",12,"imageUrl","/uploaded.png","identityLocked",true);
        String source=json.writeValueAsString(Map.of("schemaVersion",1,"script","林夏拿起信。","assets",List.of(asset),"shots",List.of(),"settings",Map.of()));
        documents.insert(project,source,clock.instant());
        var request=new RunRequest("ASSET_AUDIT",1,"request_asset_audit",10L,20L,"high",30L);
        var original=ai.run(user,project,request);assertEquals(Boolean.TRUE,original.sourceAssets().getFirst().get("identityLocked"));
        String newer=source.replace("原外观","后来修改的外观");assertEquals(1,documents.update(project,1,newer,clock.instant()));
        String output=json.writeValueAsString(Map.of("additions",List.of(Map.of("kind","prop","name","信","description","原文中的信","sourceQuote","林夏拿起信。")),
                "corrections",List.of(),"coverage",List.of(Map.of("sourceId",1,"assets",List.of(Map.of("kind","character","name","林夏"),Map.of("kind","prop","name","信")))),"propChecks",List.of()));
        ai.complete(new AgentUnitRow("unit",user,original.taskId(),project,"STUDIO","hash","RUNNING",null,null,null,null,null,null,null,false,null,clock.instant(),null),
                tasks.find(original.taskId()).orElseThrow(),new UnitResult("unit","completed",output,null,"run",true));
        var completed=ai.get(user,project,original.taskId());assertEquals("SUCCEEDED",completed.status());
        assertEquals("原外观",completed.sourceAssets().getFirst().get("description"));assertEquals(1,((List<?>)completed.result().get("additions")).size());
        assertEquals(json.readTree(newer),json.readTree(documents.find(project).orElseThrow().documentJson()));
        assertEquals(original.taskId(),ai.run(user,project,request).taskId());verify(units,times(1)).start(any());
    }
    @Test void targetedRefinementPersistsExactSourceAndPatchWithoutChangingOtherShotsOrLiveDocument() {
        long user=user(),project=project(user).id();
        var originalShot=Map.of("id","shot-one","prompt","用户手写要求","imageUrl","/original.png","durationSeconds",5,"timeline",List.of(Map.of("sourceBeatId","beat-1","sourceStart",0,"sourceEnd",6)));
        String source=json.writeValueAsString(Map.of("script","林夏拿起信。","analysedScript","林夏拿起信。","storyboardSourceScript","林夏拿起信。",
                "assets",List.of(Map.of("id","actor","kind","character","name","林夏","description","原角色")),"settings",Map.of(),"beats",CompatibleStoryboardPolicy.canonicalBeats("林夏拿起信。"),"shots",List.of(originalShot)));
        documents.insert(project,source,clock.instant());
        var request=new RunRequest("STORYBOARD_REFINE",1,"request_shot_refine",10L,20L,"high",30L,null,List.of("shot-one"));
        var original=ai.run(user,project,request);assertEquals("用户手写要求",original.targetShots().getFirst().get("prompt"));
        String output="{\"shots\":[{\"id\":\"shot-one\",\"title\":\"拿起信\",\"scene\":\"未标记场景\",\"visual\":\"林夏拿起信，镜头缓慢推近\",\"durationSeconds\":5,\"characters\":[\"林夏\"],\"startState\":\"手放在信旁\",\"endState\":\"拿起信\",\"transition\":\"rebuild\",\"sources\":[{\"beatId\":\"beat-1\",\"start\":0,\"end\":6,\"startSeconds\":0,\"endSeconds\":5}]}]}";
        ai.complete(new AgentUnitRow("unit",user,original.taskId(),project,"STUDIO","hash","RUNNING",null,null,null,null,null,null,null,false,null,clock.instant(),null),
                tasks.find(original.taskId()).orElseThrow(),new UnitResult("unit","completed",output,null,"run",true));
        var completed=ai.get(user,project,original.taskId());assertEquals("SUCCEEDED",completed.status());
        assertEquals("shot-one",((Map<?,?>)((List<?>)completed.result().get("shots")).getFirst()).get("id"));
        assertEquals(json.readTree(source),json.readTree(documents.find(project).orElseThrow().documentJson()));
    }
    private void save(long project){documents.insert(project,json.writeValueAsString(Map.of("schemaVersion",1,"script","林夏拿起信。","assets",List.of(),"shots",List.of(),"settings",Map.of())),clock.instant());}
    private RunRequest request(String key){return new RunRequest("ASSETS",1,key,10L,20L,"high",30L);}
}
