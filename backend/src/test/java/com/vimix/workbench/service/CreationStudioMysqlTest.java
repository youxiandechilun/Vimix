package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.asset.service.AssetService;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.mapper.CreationStudioMapper;
import com.vimix.workbench.model.CreationStudioModels.*;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 在随机私有库验证事务竞争和完整中文剧本，不接触用户业务数据。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches="jdbc:mysql://(127\\.0\\.0\\.1|localhost):.*")
class CreationStudioMysqlTest extends ProjectConversationMysqlFixture {
    private CreationStudioService studio;

    @BeforeAll void studioFixture() throws Exception {
        studio=proxy(new CreationStudioService(mapper(CreationStudioMapper.class),projects,projectService,planService,
                mock(AssetService.class),json,clock),CreationStudioService.class);
    }

    @Test void originalLongSupplementaryPlanePromptIsStoredExactlyWithoutTextByteOverflow() {
        long user=user(),project=project(user).id();
        String prompt=" \n"+"😀".repeat(9990)+"结尾 \n";
        var plan=studio.mediaPlan(user,project,new MediaPlan("VIDEO",prompt,"完整提示词","9:16",List.of(),1,5));
        assertEquals(prompt,plan.shots().getFirst().prompt());
        assertEquals(prompt,jdbc.queryForObject("SELECT prompt FROM plan_shot WHERE id=?",String.class,plan.shots().getFirst().id()));
        assertEquals(0,count("business_task",project));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM billing_authorization WHERE user_id=?",Long.class,user));
    }

    @Test void concurrentEditorsCannotOverwriteEachOthersOriginal() throws Exception {
        long user=user(), project=project(user).id();
        try(var pool=Executors.newFixedThreadPool(2)) {
            Callable<String> one=()->saveOutcome(user,project,"编辑甲");
            Callable<String> two=()->saveOutcome(user,project,"编辑乙");
            var results=pool.invokeAll(List.of(one,two)).stream().map(f->{try{return f.get();}catch(Exception e){throw new RuntimeException(e);}}).toList();
            assertEquals(1,results.stream().filter("saved"::equals).count());
            assertEquals(1,results.stream().filter("conflict"::equals).count());
        }
        assertEquals(1,studio.get(user,project).revision());
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->studio.get(user+1,project)).code());
    }

    @Test void publishKeepsFiftyThousandChineseCharactersAndOnlyCreatesReviewablePlan() {
        long user=user(),project=project(user).id();
        String script="原".repeat(50000);
        var saved=studio.save(user,project,new SaveDocument(0,doc(script)));
        var draft=new PlanService.PlanDraft("原文保护",null,script,null,null,null,null,
                List.of(new PlanService.ShotDraft(5000,"画面","台词",null,null,"TEXT_TO_VIDEO","保持原文",null,List.of())),"9:16");
        assertThrows(BusinessException.class,()->studio.publish(user,project,new PublishPlan(0,draft)));
        var plan=studio.publish(user,project,new PublishPlan(saved.revision(),draft));
        assertEquals(script,plan.plan().scriptText()); assertEquals("DRAFT",plan.plan().status());
        assertNull(plan.plan().confirmedAt()); assertEquals(0,count("business_task",project));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM billing_authorization WHERE user_id=?",Long.class,user));
        var image=studio.mediaPlan(user,project,new MediaPlan("IMAGE","写实森林","森林","1:1",List.of(),2,null));
        assertEquals("IMAGE",image.plan().outputKind()); assertEquals("1:1",image.plan().aspectRatio());
        assertEquals(2,image.shots().size()); assertEquals("DRAFT",plans.find(plan.plan().id()).orElseThrow().status());
    }

    @Test void studioPlansStayOutOfWorkbenchAndDoNotSupersedeWorkbenchDrafts() {
        long user=user(), project=project(user).id();
        var draft=new PlanService.PlanDraft("工作台方案",null,"工作台剧本",null,null,null,null,
                List.of(new PlanService.ShotDraft(5000,"画面",null,null,null,"TEXT_TO_VIDEO","提示词",null,List.of())),"9:16");
        var workbench=planService.save(user,project,draft,"USER",null,false);
        var image=studio.mediaPlan(user,project,new MediaPlan("IMAGE","工坊图片","工坊图","1:1",List.of(),1,null));
        var video=studio.mediaPlan(user,project,new MediaPlan("VIDEO","工坊视频","工坊视频","9:16",List.of(),1,5));
        assertTrue(plans.isStudio(image.plan().id())); assertTrue(plans.isStudio(video.plan().id()));
        assertEquals(workbench.plan().id(),plans.latest(project).orElseThrow().id());
        assertEquals(List.of(workbench.plan().id()),plans.versions(project).stream().map(p->p.id()).toList());
        assertEquals("DRAFT",plans.find(workbench.plan().id()).orElseThrow().status());
        var next=planService.save(user,project,draft,"USER",null,false);
        assertEquals("DRAFT",plans.find(video.plan().id()).orElseThrow().status());
        assertEquals(next.plan().id(),plans.latest(project).orElseThrow().id());
    }

    @Test void studioTasksAndCandidatesAreHiddenFromWorkbenchButRemainInStudioHistory() {
        long user=user(), project=project(user).id();
        var plan=studio.mediaPlan(user,project,new MediaPlan("IMAGE","工坊图",null,"1:1",List.of(),1,null));
        jdbc.update("INSERT INTO project_message(project_id,role,kind,content,status,created_at) VALUES(?,'AGENT','TASK','工坊任务','DONE',NOW(3))",project);
        long message=jdbc.queryForObject("SELECT MAX(id) FROM project_message WHERE project_id=?",Long.class,project);
        jdbc.update("INSERT INTO business_task(user_id,project_id,message_id,task_type,status,idempotency_key,plan_version_id,created_at,updated_at) VALUES(?,?,?,'GENERATE','SUCCEEDED',?,?,NOW(3),NOW(3))",user,project,message,key(),plan.plan().id());
        long task=jdbc.queryForObject("SELECT MAX(id) FROM business_task WHERE project_id=?",Long.class,project);
        jdbc.update("INSERT INTO candidate(user_id,project_id,task_id,kind,title,status,generated_at,expires_at) VALUES(?,?,?,'IMAGE','工坊图','AVAILABLE',NOW(3),DATE_ADD(NOW(3),INTERVAL 1 DAY))",user,project,task);
        var history=mapper(com.vimix.workbench.mapper.CreativeStateMapper.class);
        assertEquals(0,history.candidateCount(user,project)); assertEquals(1,history.studioCandidateCount(user,project));
        assertTrue(history.candidates(user,project,10,0).isEmpty()); assertEquals(1,history.studioCandidates(user,project,10,0).size());
        assertTrue(projects.recentMessages(project,10).isEmpty()); assertEquals(1,projects.recentStudioMessages(project,10).size());
    }

    @Test void taskListShowsConversationOnlyWhenItsActualMessageIsVisible() {
        long owner=user(), project=project(owner).id();
        var studioPlan=studio.mediaPlan(owner,project,new MediaPlan("VIDEO","工坊视频",null,"9:16",List.of(),1,5));
        long studioTask=task(owner,project,"GENERATE","SUCCEEDED"), studioMessage=message(project,"TASK","工坊任务",null);
        jdbc.update("UPDATE business_task SET message_id=?,plan_version_id=? WHERE id=?",studioMessage,studioPlan.plan().id(),studioTask);
        long ordinary=task(owner,project,"GENERATE","SUCCEEDED"), ordinaryMessage=message(project,"TASK","普通任务",null);
        jdbc.update("UPDATE business_task SET message_id=? WHERE id=?",ordinaryMessage,ordinary);
        long withoutMessage=task(owner,project,"SPEECH","SUCCEEDED");
        long review=task(owner,project,"VIDEO_REVIEW","SUCCEEDED");
        jdbc.update("INSERT INTO task_step(task_id,step_no,step_type,status) VALUES (?,1,'VIDEO','SUCCEEDED')",ordinary);
        long step=jdbc.queryForObject("SELECT id FROM task_step WHERE task_id=?",Long.class,ordinary);
        jdbc.update("INSERT INTO generation_quality_review(step_id,task_id,user_id,authorization_id,model_id,policy_json,review_task_id,state,created_at,updated_at) VALUES(?,?,?,1,1,'{}',?,'RUNNING',NOW(3),NOW(3))",step,ordinary,owner,review);
        for(long id:List.of(studioTask,ordinary,withoutMessage,review)) userTasks.insertEntry(owner,id);
        var service=new UserTaskService(userTasks);
        assertFalse(service.activity(owner,studioTask).task().hasConversation());
        assertTrue(service.activity(owner,ordinary).task().hasConversation());
        assertFalse(service.activity(owner,withoutMessage).task().hasConversation());
        assertTrue(service.activity(owner,review).task().hasConversation());
        projectService.delete(owner,project);
        assertNull(service.activity(owner,ordinary).task().projectId());
        assertFalse(service.activity(owner,ordinary).task().hasConversation());
        assertFalse(service.activity(owner,review).task().hasConversation());
    }

    @Test void mediaPlanKeepsUserReferenceOrderAndDeduplicatesAtFirstOccurrence() {
        long user=user(),project=project(user).id();
        var images=mock(AssetService.class);
        for(long id:List.of(91L,12L,58L)) when(images.get(user,id)).thenReturn(new AssetRow(id,user,"IMAGE","参考图",null,null,null,"UPLOAD",null,clock.instant(),clock.instant()));
        var mediaStudio=proxy(new CreationStudioService(mapper(CreationStudioMapper.class),projects,projectService,planService,
                images,json,clock),CreationStudioService.class);
        var image=mediaStudio.mediaPlan(user,project,new MediaPlan("IMAGE","图1是人物，图2是场景，图3是道具","图序保护","1:1",List.of(91L,12L,91L,58L),1,null));
        long shot=image.shots().getFirst().id();
        assertEquals(List.of(91L,12L,58L),image.shotAssets().get(shot));
        assertEquals(List.of(91L,12L,58L),planService.detail(user,image.plan().id()).shotAssets().get(shot));
        assertEquals(List.of(0,1,2),jdbc.queryForList("SELECT reference_order FROM plan_shot_asset WHERE shot_id=? ORDER BY reference_order",Integer.class,shot));
    }

    @Test void videoPlanEditAndForkPreserveReferenceNumbersWhileLegacyRowsHaveStableFallback() {
        long user=user(),project=project(user).id();
        var draft=new PlanService.PlanDraft("多图顺序",null,"剧本",null,null,null,null,
                List.of(new PlanService.ShotDraft(5000,"画面",null,null,null,"IMAGE_TO_VIDEO","提示词",null,List.of(91L,12L,58L))),"9:16");
        var source=planService.saveStudio(user,project,draft,"VIDEO");
        var edited=planService.save(user,project,draft,"USER",source.plan().id(),false);
        assertEquals(List.of(91L,12L,58L),edited.shotAssets().get(edited.shots().getFirst().id()));
        var fork=service.fork(user,project,key());
        var copied=planService.detail(user,plans.latest(fork.id()).orElseThrow().id());
        assertEquals(List.of(91L,12L,58L),copied.shotAssets().get(copied.shots().getFirst().id()));
        long shot=source.shots().getFirst().id();
        jdbc.update("DELETE FROM plan_shot_asset WHERE shot_id=?",shot);
        for(long id:List.of(72L,17L,41L)) plans.insertShotAsset(shot,id,"INPUT");
        assertEquals(List.of(17L,41L,72L),plans.shotAssets(List.of(shot)).stream().map(a->a.assetId()).toList());
    }

    @Test void explicitFirstFrameRoleSurvivesReadbackEditAndForkWithoutBecomingReference() {
        long user=user(),project=project(user).id();
        var images=mock(AssetService.class);
        for(long id:List.of(91L,12L,58L))when(images.get(user,id)).thenReturn(new AssetRow(id,user,"IMAGE","图片",null,null,null,"UPLOAD",null,clock.instant(),clock.instant()));
        var separatedPlans=proxy(new PlanService(plans,projectService,images,clock,projects),PlanService.class);
        var separatedStudio=proxy(new CreationStudioService(mapper(CreationStudioMapper.class),projects,projectService,separatedPlans,images,json,clock),CreationStudioService.class);
        var source=separatedStudio.mediaPlan(user,project,new MediaPlan("VIDEO","首帧人物转身，参考场景","独立输入","16:9",List.of(12L,58L),1,5,91L));
        long shot=source.shots().getFirst().id();
        assertEquals(List.of(12L,58L),source.shotAssets().get(shot));assertEquals(91L,source.firstFrameAssets().get(shot));
        assertEquals("FIRST_FRAME",jdbc.queryForObject("SELECT role FROM plan_shot_asset WHERE shot_id=? AND asset_id=91",String.class,shot));
        var draft=new PlanService.PlanDraft("独立输入编辑",null,"原文",null,null,null,null,
                List.of(new PlanService.ShotDraft(5000,"画面",null,null,null,"IMAGE_TO_VIDEO","提示词",null,List.of(12L,58L),null,91L)),"16:9");
        var edited=separatedPlans.save(user,project,draft,"USER",source.plan().id(),false);
        assertEquals(91L,edited.firstFrameAssets().get(edited.shots().getFirst().id()));
        assertEquals(List.of(12L,58L),edited.shotAssets().get(edited.shots().getFirst().id()));
        var fork=service.fork(user,project,key());
        for(var copied:plans.allVersions(fork.id())) {
            var detail=separatedPlans.detail(user,copied.id());long copiedShot=detail.shots().getFirst().id();
            assertEquals(91L,detail.firstFrameAssets().get(copiedShot));assertEquals(List.of(12L,58L),detail.shotAssets().get(copiedShot));
        }
    }

    @Test void assetBatchSavesOrderedStaticImageShotsWithoutBillingOrMutatingStudioDocument() {
        long user=user(),project=project(user).id();
        var images=mock(AssetService.class);
        for(long id:List.of(91L,12L,58L))when(images.get(user,id)).thenReturn(new AssetRow(id,user,"IMAGE","参考图",null,null,null,"UPLOAD",null,clock.instant(),clock.instant()));
        var batchStudio=proxy(new CreationStudioService(mapper(CreationStudioMapper.class),projects,projectService,planService,images,json,clock),CreationStudioService.class);
        var document=new java.util.LinkedHashMap<String,Object>(doc("林夏：你好。"));
        document.put("assets",List.of(Map.of("id","character-1","kind","character","name","林夏","description","第一位角色"),
                Map.of("id","character-2","kind","character","name","小满","description","第二位角色")));
        var saved=batchStudio.save(user,project,new SaveDocument(0,document));
        var items=List.of(new AssetPlanItem("character-1","头肩特写和正侧背全身",List.of(91L,12L,91L,58L)),
                new AssetPlanItem("character-2","独立人物三视图",List.<Long>of()));
        var plan=batchStudio.assetPlans(user,project,new AssetPlans(saved.revision(),"角色批量设定图","16:9",items));
        assertEquals("IMAGE",plan.plan().outputKind());assertEquals("DRAFT",plan.plan().status());assertEquals("16:9",plan.plan().aspectRatio());
        assertEquals(2,plan.shots().size());assertEquals("头肩特写和正侧背全身",plan.shots().getFirst().prompt());
        assertEquals(List.of(91L,12L,58L),plan.shotAssets().get(plan.shots().getFirst().id()));
        assertEquals("IMAGE_EDIT",plan.shots().getFirst().generationMethod());assertEquals("TEXT_TO_IMAGE",plan.shots().getLast().generationMethod());
        assertEquals(saved.document(),batchStudio.get(user,project).document());assertEquals(saved.revision(),batchStudio.get(user,project).revision());
        assertEquals(0,count("business_task",project));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM billing_authorization WHERE user_id=?",Integer.class,user));
        assertEquals(ErrorCode.VERSION_CONFLICT,assertThrows(BusinessException.class,()->batchStudio.assetPlans(user,project,new AssetPlans(0,null,"16:9",items))).code());
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->batchStudio.assetPlans(user+1,project,new AssetPlans(saved.revision(),null,"16:9",items))).code());
    }

    private String saveOutcome(long user,long project,String text) {
        try {studio.save(user,project,new SaveDocument(0,doc(text)));return "saved";}
        catch(BusinessException conflict) {assertEquals(ErrorCode.VERSION_CONFLICT,conflict.code());return "conflict";}
    }
    private static Map<String,Object> doc(String script) {
        return Map.of("schemaVersion",1,"script",script,"assets",List.of(),"shots",List.of(),"settings",Map.of());
    }
}
