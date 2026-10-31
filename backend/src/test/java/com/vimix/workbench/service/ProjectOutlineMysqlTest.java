package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.agent.service.AgentUnitService.StartRequest;
import com.vimix.asset.service.AssetService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.model.ModelRows.*;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.ProjectOutlineMapper;
import com.vimix.workbench.mapper.GenerationReviewMapper;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Private real MySQL + ChatService/task persistence; external models and billing are inert mocks. */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectOutlineMysqlTest extends ProjectConversationMysqlFixture {
    private ProjectOutlineService outlines;
    private ProjectOutlineMapper outlineRows;
    private ChatService chat;
    private final AgentUnitService units=mock(AgentUnitService.class);
    private final BillingService billing=mock(BillingService.class);
    private final ModelCatalogService catalog=mock(ModelCatalogService.class);
    private final ProjectAgentContextService contexts=mock(ProjectAgentContextService.class);
    private final List<StartRequest> starts=new ArrayList<>();
    private final String original="第一句：你好🌙。\n第二句原台词，不能删改！\n".repeat(400);
    @BeforeAll void outlineFixture() throws Exception {
        try(var connection=jdbc.getDataSource().getConnection()) {
            var runner=new ScriptRunner(connection);runner.setLogWriter(null);runner.setStopOnError(true);
            try(Reader reader=Files.newBufferedReader(Path.of("..","database","upgrade","047_project_outline.sql"))) { runner.runScript(reader); }
        }
        outlineRows=mapper(ProjectOutlineMapper.class);
        outlines=proxy(new ProjectOutlineService(outlineRows,projects,tasks,json,clock),ProjectOutlineService.class);
        var model=mock(ModelRow.class);when(model.id()).thenReturn(10L);when(model.acceptsImages()).thenReturn(true);when(model.efforts()).thenReturn(List.of("high"));
        var price=mock(PriceRow.class);when(price.id()).thenReturn(11L);
        when(catalog.resolve(anyLong(),eq(Kind.TEXT),any())).thenReturn(new ModelCatalogService.Resolved(model,price,"USER"));
        var auth=mock(AuthorizationRow.class);when(auth.id()).thenReturn(12L);when(auth.status()).thenReturn("ACTIVE");
        when(billing.authorize(any())).thenReturn(auth);
        var feedback=mock(CandidateFeedbackContextService.class);
        when(feedback.prepare(anyLong(),anyLong(),isNull(),anyBoolean())).thenReturn(CandidateFeedbackContextService.Context.none());
        var audio=mock(ChatAudioService.class);when(audio.prepare(anyLong(),anyLong(),isNull(),eq(List.of())))
                .thenReturn(new ChatAudioService.Preparation(List.of(),null));
        chat=new ChatService(projectService,mock(ProjectBriefService.class),projects,tasks,catalog,billing,units,mock(AssetService.class),
                mock(StorageService.class),transaction(),mock(RepeatConfigService.class),json,clock,audio,Runnable::run,
                new TaskCreationService(tasks,userTasks,projects,transaction()),mock(ChatStreamService.class),feedback,mock(CreativeReferenceService.class),planService);
        chat.configureOutlines(outlines);chat.configureAgentContext(contexts);
        when(contexts.contextForQuickPlan(anyLong(),anyLong(),any())).thenAnswer(call->{
            var node=json.createObjectNode();node.put("sourceScript",original);node.put("targetDurationSec",360);node.put("canvasRevision","canvas-v1");return node;
        });
        when(contexts.contextForChat(anyLong(),anyLong(),any())).thenAnswer(call->{var node=json.createObjectNode();node.putObject("canvas").put("revision","canvas-v1");return node;});
        doAnswer(call->{starts.add(call.getArgument(0));return null;}).when(units).start(any());
    }
    @BeforeEach void clearStarts() {
        starts.clear();clearInvocations(units,billing);
        when(contexts.canvasRevision(anyLong(),anyLong())).thenReturn("canvas-v1");
    }
    private record Quick(long owner,long project,TaskRow task,AgentUnitRow unit) {}
    private Quick quick() {
        long owner=user();long project=project(owner).id();
        chat.send(owner,project,new ChatService.SendRequest("生成总体文字方案",key(),10L,"high",20L,null,List.of(),null,List.of(),"QUICK_PLAN",List.of()));
        assertEquals(1,starts.size());var task=starts.getLast().task();
        return new Quick(owner,project,task,unit(task));
    }
    private AgentUnitRow unit(TaskRow task) {
        var unit=mock(AgentUnitRow.class);when(unit.unitId()).thenReturn("outline-unit-"+task.id());when(unit.userId()).thenReturn(task.userId());
        when(unit.projectId()).thenReturn(task.projectId());when(unit.taskId()).thenReturn(task.id());when(unit.purpose()).thenReturn("CHAT");
        when(unit.status()).thenReturn("RUNNING");when(unit.savedPlanId()).thenReturn(null);when(unit.agentMessageId()).thenReturn(task.messageId());return unit;
    }
    private ProjectOutlineService.Draft draft() { return new ProjectOutlineService.Draft("六分钟故事","开场、推进与收束",null,360,"16:9",
            List.of(new ProjectOutlineService.Segment("开场","建立故事与人物",0,120),new ProjectOutlineService.Segment("推进","保留原台词推进事件",120,300),
                    new ProjectOutlineService.Segment("收束","完成事件",300,360)),"原句不改","只调整大段节奏"); }
    private ProjectOutlineService.View saved(Quick q) {
        var saved=outlines.save(q.unit(),draft());
        chat.complete(q.unit(),q.task(),new UnitResult(q.unit().unitId(),"completed","总体方案已保存",null,"fixture",true));
        return saved;
    }
    @Test void quickToolInputIsSmallAndOutlineDoesNotBecomeAnExecutablePlan() {
        var q=quick();var request=starts.getLast();
        assertEquals(List.of("vimix_story_plan_save"),request.tools());assertEquals(List.of("vimix-quick-plan"),request.skills());
        assertTrue(request.images().isEmpty());assertFalse(request.instructions().contains("execution"));
        assertEquals("high",request.reasoningEffort());
        assertEquals(ProjectOutlineService.STEP,tasks.steps(q.task().id()).getFirst().stepType());
        var saved=saved(q);assertEquals(original,saved.script());assertEquals("INHERITED",saved.scriptSource());
        assertTrue(plans.latest(q.project()).isEmpty());assertEquals("SUCCEEDED",tasks.find(q.task().id()).orElseThrow().status());
        assertEquals("SUCCEEDED",tasks.steps(q.task().id()).getFirst().status());
        assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM project_message WHERE project_id=? AND kind='OUTLINE'",Long.class,q.project()));
        var views=new WorkbenchViewService(projects,tasks,planService,mock(CandidateMediaAccess.class),json,clock,mapper(GenerationReviewMapper.class));
        views.configureOutlines(outlines);
        var card=views.messages(q.project()).stream().filter(m->"OUTLINE".equals(m.kind())).findFirst().orElseThrow();
        assertEquals(saved.id(),card.outline().id());assertNull(card.plan());
    }
    @Test void completedTextWithoutASavedOutlineFailsTheDedicatedStep() {
        var q=quick();chat.complete(q.unit(),q.task(),new UnitResult(q.unit().unitId(),"completed","只有正文没有保存",null,"fixture",true));
        var failed=tasks.find(q.task().id()).orElseThrow();assertEquals("FAILED",failed.status());assertEquals("OUTLINE_NOT_SAVED",failed.errorCode());
        assertEquals("FAILED",tasks.steps(q.task().id()).getFirst().status());assertNull(outlines.savedForTask(q.task().id()));
    }
    @Test void defaultScriptInheritanceUsesFrozenSourceNotLaterProjectChangesAndRepeatedSaveIsIdempotent() {
        var q=quick();var first=outlines.save(q.unit(),draft());
        plan(q.project(),1);
        var second=outlines.save(q.unit(),draft());assertEquals(first.id(),second.id());assertEquals(original,second.script());
        assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM project_message WHERE project_id=? AND kind='OUTLINE'",Long.class,q.project()));
        assertThrows(BusinessException.class,()->outlines.get(user(),first.id()));
    }
    @Test void explicitlyRewrittenScriptIsSavedExactlyAndToolOnlyCompletionPreservesEveryPublicReply() {
        var q=quick();var d=draft();String rewritten="用户明确改写的完整新剧本。\n所有新原句保持不动。\n".repeat(100);
        var saved=outlines.save(q.unit(),new ProjectOutlineService.Draft(d.title(),d.summary(),rewritten,d.targetDurationSec(),
                d.aspectRatio(),d.segments(),d.keepNotes(),d.changeNotes()));
        assertEquals(rewritten,saved.script());assertEquals("PROVIDED",saved.scriptSource());
        projects.updateMessage(q.task().messageId(),"先说明已保留的原句。","RUNNING",null);
        chat.complete(q.unit(),q.task(),new UnitResult(q.unit().unitId(),"completed","",null,"fixture",true));
        String text=projects.message(q.task().messageId()).orElseThrow().content();
        assertTrue(text.startsWith("先说明已保留的原句。"));assertTrue(text.contains("总体文字方案已保存"));
    }
    @Test void prepareVideoIsDurableIdempotentAndOnlyStartsDetailedPlanningThenReportsTheSavedPlan() {
        var q=quick();var outline=saved(q);starts.clear();
        var first=chat.prepareOutlineVideo(q.owner(),outline.id(),"prepare-one",10L,"high",20L);
        assertEquals("RUNNING",first.detailStatus());assertNotNull(first.detailTaskId());assertNull(first.detailedPlanId());
        assertEquals(1,starts.size());var request=starts.getLast();
        assertTrue(request.tools().contains("vimix_plan_save_batch"));assertFalse(request.tools().contains("vimix_story_plan_save"));
        assertTrue(request.text().contains("confirmedOutline"));assertTrue(request.text().contains("六分钟故事"));assertTrue(request.images().isEmpty());
        assertEquals(first,chat.prepareOutlineVideo(q.owner(),outline.id(),"prepare-one",10L,"high",20L));
        assertEquals(first,chat.prepareOutlineVideo(q.owner(),outline.id(),"different-while-running",10L,"high",20L));
        assertEquals(1,starts.size());
        long detailed=plan(q.project(),1);var detailedUnit=unit(request.task());when(detailedUnit.savedPlanId()).thenReturn(detailed);
        chat.complete(detailedUnit,request.task(),new UnitResult(detailedUnit.unitId(),"completed","已细化保存",null,"fixture",true));
        chat.afterComplete(detailedUnit,new UnitResult(detailedUnit.unitId(),"completed","已细化保存",null,"fixture",true));
        var restored=new ProjectOutlineService(outlineRows,projects,tasks,json,clock).get(q.owner(),outline.id());
        assertEquals("SUCCEEDED",restored.detailStatus());assertEquals(detailed,restored.detailedPlanId());
        when(contexts.canvasRevision(q.owner(),q.project())).thenReturn("canvas-v2");
        clearInvocations(units,billing);
        assertEquals(restored,chat.prepareOutlineVideo(q.owner(),outline.id(),"prepare-one",10L,"high",20L));
        assertEquals(restored,chat.prepareOutlineVideo(q.owner(),outline.id(),"new-key-after-completion",10L,"high",20L));
        verifyNoInteractions(units,billing);
        verifyNoInteractions((RepeatConfigService)org.springframework.test.util.ReflectionTestUtils.getField(chat,"repeatConfigs"));
    }
    @Test void failedDetailSameKeyReturnsOriginalButNewKeyStartsASeparateAttemptWithoutDeletingTheOutline() {
        var q=quick();var outline=saved(q);starts.clear();
        var first=chat.prepareOutlineVideo(q.owner(),outline.id(),"first",10L,"high",20L);
        var detailed=starts.getLast().task();chat.complete(unit(detailed),detailed,new UnitResult("detail","failed","","fixture failure","fixture",true));
        assertEquals("FAILED",outlines.get(q.owner(),outline.id()).detailStatus());
        chat.prepareOutlineVideo(q.owner(),outline.id(),"first",10L,"high",20L);assertEquals(1,starts.size());
        var retry=chat.prepareOutlineVideo(q.owner(),outline.id(),"second",10L,"high",20L);assertEquals(2,starts.size());
        assertNotEquals(first.detailTaskId(),retry.detailTaskId());assertEquals(original,retry.script());
        assertEquals(first.detailTaskId(),outlines.attempt(q.owner(),outline.id(),"first"));
        assertEquals(first.detailTaskId(),chat.prepareOutlineVideo(q.owner(),outline.id(),"first",10L,"high",20L).detailTaskId());
    }
    @Test void invalidOutlineTimeRangesCannotSaveOrSatisfyTheTask() {
        var q=quick();var valid=draft();
        var invalid=new ProjectOutlineService.Draft(valid.title(),valid.summary(),null,360,"16:9",
                List.of(new ProjectOutlineService.Segment("重叠一","内容",0,180),new ProjectOutlineService.Segment("重叠二","内容",100,360)),null,null);
        assertThrows(BusinessException.class,()->outlines.save(q.unit(),invalid));assertNull(outlines.savedForTask(q.task().id()));
    }

    @Test void controllerBindsAuthenticatedGetAndPrepareAndRejectsOtherOwners() throws Exception {
        var q=quick();var outline=saved(q);starts.clear();
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new com.vimix.workbench.controller.ProjectOutlineController(outlines,chat))
                .setCustomArgumentResolvers(new com.vimix.common.auth.PrincipalArgumentResolver())
                .setControllerAdvice(new com.vimix.common.web.GlobalExceptionHandler()).build();
        var get=org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/outlines/"+outline.id());
        assertEquals(401,mvc.perform(get).andReturn().getResponse().getStatus());
        assertEquals(404,mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/outlines/"+outline.id())
                .requestAttr(com.vimix.common.auth.AuthInterceptor.USER_ATTR,new com.vimix.common.auth.CurrentUser(user())))
                .andReturn().getResponse().getStatus());
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/outlines/"+outline.id()+"/prepare-video")
                .requestAttr(com.vimix.common.auth.AuthInterceptor.USER_ATTR,new com.vimix.common.auth.CurrentUser(q.owner()))
                .contentType("application/json").content("{\"clientMessageId\":\"http-attempt\",\"textModelId\":10,\"reasoningEffort\":\"high\",\"maxPoints\":20}"))
                .andReturn().getResponse();
        assertEquals(200,response.getStatus());var data=json.readTree(response.getContentAsString()).path("data");
        assertEquals(outline.id(),data.path("id").asLong());assertEquals("RUNNING",data.path("detailStatus").asString());
        assertTrue(data.path("detailTaskId").asLong()>0);assertTrue(data.path("detailedPlanId").isNull());assertEquals(1,starts.size());
    }

    @Test void concurrentSamePrepareKeyCreatesOnlyOneDetailTaskAndHostStart() throws Exception {
        var q=quick();var outline=saved(q);starts.clear();
        var gate=new java.util.concurrent.CountDownLatch(1);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<ProjectOutlineService.View> action=()->{
                assertTrue(gate.await(3,java.util.concurrent.TimeUnit.SECONDS));
                return chat.prepareOutlineVideo(q.owner(),outline.id(),"concurrent-key",10L,"high",20L);
            };
            var one=pool.submit(action);var two=pool.submit(action);gate.countDown();
            var first=one.get(10,java.util.concurrent.TimeUnit.SECONDS);var second=two.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(first.detailTaskId(),second.detailTaskId());assertEquals(1,starts.size());
            assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM project_outline_detail_attempt WHERE outline_id=?",Long.class,outline.id()));
        }
    }

    @Test void changedCanvasRejectsNewDetailBeforeAuthorizationOrHostStart() {
        var q=quick();var outline=saved(q);starts.clear();clearInvocations(units,billing);
        when(contexts.canvasRevision(q.owner(),q.project())).thenReturn("canvas-v2");
        var error=assertThrows(BusinessException.class,()->chat.prepareOutlineVideo(q.owner(),outline.id(),"changed-canvas",10L,"high",20L));
        assertEquals(com.vimix.common.web.ErrorCode.VERSION_CONFLICT,error.code());
        assertEquals("画布已更新，请重新生成总体方案",error.getMessage());
        verifyNoInteractions(units,billing);assertTrue(starts.isEmpty());
        assertNull(outlines.get(q.owner(),outline.id()).detailTaskId());
        assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM project_outline_detail_attempt WHERE outline_id=?",Long.class,outline.id()));
    }

    @Test void changedCanvasStillReturnsOldAttemptButRejectsAFreshRetryKeyWithoutReservingOrCallingModel() {
        var q=quick();var outline=saved(q);starts.clear();
        var first=chat.prepareOutlineVideo(q.owner(),outline.id(),"original-key",10L,"high",20L);
        var task=starts.getLast().task();chat.complete(unit(task),task,new UnitResult("detail","failed","","fixture failure","fixture",true));
        when(contexts.canvasRevision(q.owner(),q.project())).thenReturn("canvas-v2");
        clearInvocations(units,billing);starts.clear();
        assertEquals(first.detailTaskId(),chat.prepareOutlineVideo(q.owner(),outline.id(),"original-key",10L,"high",20L).detailTaskId());
        var error=assertThrows(BusinessException.class,()->chat.prepareOutlineVideo(q.owner(),outline.id(),"new-retry-key",10L,"high",20L));
        assertEquals("画布已更新，请重新生成总体方案",error.getMessage());verifyNoInteractions(units,billing);
        assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM project_outline_detail_attempt WHERE outline_id=?",Long.class,outline.id()));
        assertEquals(first.detailTaskId(),outlines.get(q.owner(),outline.id()).detailTaskId());
        var changed=json.createObjectNode();changed.putObject("canvas").put("revision","canvas-v2");
        assertThrows(BusinessException.class,()->outlines.confirmedForTask(task,changed));
    }
}
