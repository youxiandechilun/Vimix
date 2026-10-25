package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.ProjectMapper;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.AdditionalAnswers;

/** 随机私有MySQL库，验证聊天删除的执行依赖、保留记录与项目锁并发顺序。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectDeletionMysqlTest extends ProjectConversationMysqlFixture {
    @ParameterizedTest @ValueSource(strings = {"QUEUED", "RUNNING", "CANCEL_REQUESTED"})
    void everyTaskTypeBlocksDeletionWhileExecutionIsUnfinished(String state) {
        long owner=user();
        for(String type:List.of("CHAT","ANALYSIS","DISTILL","GENERATE","REDO_SHOT","COMPOSE")) {
            var project=project(owner); service.archive(owner,project.id(),true);
            long task=task(owner,project.id(),type,state); var before=tasks.find(task).orElseThrow();
            var error=assertThrows(BusinessException.class,() -> projectService.delete(owner,project.id()));
            assertEquals(ErrorCode.CONFLICT,error.code(),type+":"+state);
            assertEquals("聊天中仍有进行中的任务，请等待任务结束后再删除",error.getMessage());
            assertTrue(projects.find(owner,project.id()).isPresent());
            assertTrue(conversations.archive(owner,project.id()).isPresent());
            assertEquals(before,tasks.find(task).orElseThrow());
        }
    }

    @Test void unfinishedStepOrAgentUnitStillBlocksDeletionWhenParentStatusIsAlreadyTerminal() {
        long owner=user(); var stepProject=project(owner); var unitProject=project(owner);
        long stepTask=task(owner,stepProject.id(),"GENERATE","PARTIAL");
        jdbc.update("INSERT INTO task_step(task_id,step_no,step_type,status) VALUES (?,1,'VIDEO','RUNNING')",stepTask);
        long unitTask=task(owner,unitProject.id(),"CHAT","SUCCEEDED");
        jdbc.update("INSERT INTO agent_unit(unit_id,user_id,task_id,project_id,purpose,token_hash,status,created_at)"
                + " VALUES (?,?,?,?,'CHAT','fixture-only','STARTING',UTC_TIMESTAMP(3))",key(),owner,unitTask,unitProject.id());
        for(long project:List.of(stepProject.id(),unitProject.id())) {
            service.archive(owner,project,true);
            assertEquals(ErrorCode.CONFLICT,assertThrows(BusinessException.class,() -> projectService.delete(owner,project)).code());
            assertTrue(conversations.archive(owner,project).isPresent());
        }
    }

    @Test void unfinishedAgentMessageWithoutTaskCannotBeCascadedAway() {
        long owner=user(); var project=project(owner); long message=message(project.id(),"TEXT","尚未结束",null);
        projects.updateMessage(message,"尚未结束","RUNNING",null); service.archive(owner,project.id(),true);
        assertEquals(ErrorCode.CONFLICT,assertThrows(BusinessException.class,
                () -> projectService.delete(owner,project.id())).code());
        assertEquals(1,count("project_message",project.id()));
        assertTrue(conversations.archive(owner,project.id()).isPresent());
    }

    @Test void staleAgentResultStillBlocksDeletionBecauseItsLateCompletionCanPublishIntoTheChat() {
        long owner=user(); var project=project(owner); long task=task(owner,project.id(),"CHAT","UNKNOWN");
        tasks.updateStatus(task,"UNKNOWN","UNIT_STALE","等待原单元结果",clock.instant());
        jdbc.update("INSERT INTO agent_unit(unit_id,user_id,task_id,project_id,purpose,token_hash,status,cleaned,created_at)"
                + " VALUES (?,?,?,?,'CHAT','fixture-only','FAILED',0,UTC_TIMESTAMP(3))",key(),owner,task,project.id());
        service.archive(owner,project.id(),true);
        assertEquals(ErrorCode.CONFLICT,assertThrows(BusinessException.class,
                () -> projectService.delete(owner,project.id())).code());
        assertTrue(projects.find(owner,project.id()).isPresent());
        assertTrue(conversations.archive(owner,project.id()).isPresent());
        assertEquals("UNKNOWN",tasks.find(task).orElseThrow().status());
    }

    @Test void unknownResultsWithoutProviderIdsCanBeDeletedWithoutChangingTasksBillingOrReservations() {
        long owner=user(); var project=project(owner); long task=task(owner,project.id(),"GENERATE","UNKNOWN");
        long authorization=pendingAuthorization(owner,project.id(),task,"VIDEO");
        jdbc.update("INSERT INTO task_step(task_id,step_no,step_type,status,finished_at)"
                + " VALUES (?,1,'VIDEO','UNKNOWN',UTC_TIMESTAMP(3))",task);
        userTasks.insertEntry(owner,task);
        long step=tasks.steps(task).getFirst().id();
        jdbc.update("INSERT INTO media_delivery_unit(authorization_id,unit_key,task_step_id,model_code,unit_price_micro,"
                + "status,created_at,updated_at) VALUES (?,?,?,'fixture-model',100,'UNKNOWN',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                authorization,key(),step);
        jdbc.update("INSERT INTO credit_account(user_id,balance_micro,reserved_micro,updated_at)"
                + " VALUES (?,1000,100,UTC_TIMESTAMP(3))",owner);
        jdbc.update("INSERT INTO credit_ledger(event_key,user_id,entry_type,amount_micro,balance_after_micro,available_after_micro,"
                + " authorization_id,operator,created_at) VALUES (?,?,'RESERVE',100,1000,900,?,'TEST',UTC_TIMESTAMP(3))",
                key(),owner,authorization);
        service.archive(owner,project.id(),true);
        var taskBefore=tasks.find(task).orElseThrow(); var stepsBefore=tasks.steps(task);
        var authorizationBefore=jdbc.queryForList("SELECT * FROM billing_authorization WHERE id=?",authorization);
        var mediaBefore=jdbc.queryForList("SELECT * FROM media_delivery_unit WHERE authorization_id=?",authorization);
        var accountBefore=jdbc.queryForList("SELECT * FROM credit_account WHERE user_id=?",owner);
        var ledgerBefore=jdbc.queryForList("SELECT * FROM credit_ledger WHERE user_id=?",owner);
        projectService.delete(owner,project.id());
        assertTrue(projects.find(owner,project.id()).isEmpty());
        assertTrue(conversations.archive(owner,project.id()).isEmpty());
        assertEquals(taskBefore,tasks.find(task).orElseThrow()); assertEquals(stepsBefore,tasks.steps(task));
        assertEquals(authorizationBefore,jdbc.queryForList("SELECT * FROM billing_authorization WHERE id=?",authorization));
        assertEquals(mediaBefore,jdbc.queryForList("SELECT * FROM media_delivery_unit WHERE authorization_id=?",authorization));
        assertEquals(accountBefore,jdbc.queryForList("SELECT * FROM credit_account WHERE user_id=?",owner));
        assertEquals(ledgerBefore,jdbc.queryForList("SELECT * FROM credit_ledger WHERE user_id=?",owner));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM task_media_input WHERE step_id=?",Integer.class,stepsBefore.getFirst().id()));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM user_task_entry WHERE task_id=?",Integer.class,task));
    }

    @ParameterizedTest @ValueSource(strings = {"IMAGE","VIDEO"})
    void legacyUnknownProviderTaskRetainsItsPollingInputAfterTheChatAndPlanAreRemoved(String kind) {
        long owner=user(); var project=project(owner); long plan=plan(project.id(),1);
        long task=task(owner,project.id(),"GENERATE","UNKNOWN");
        jdbc.update("UPDATE business_task SET plan_version_id=? WHERE id=?",plan,task);
        long authorization=pendingAuthorization(owner,project.id(),task,kind);
        long shot=plans.shots(plan).getFirst().id(); long step=unknownProviderStep(task,shot,1,kind);
        var taskBefore=tasks.find(task).orElseThrow(); var stepBefore=tasks.steps(task);
        var authorizationBefore=jdbc.queryForList("SELECT * FROM billing_authorization WHERE id=?",authorization);
        projectService.delete(owner,project.id());
        assertTrue(projects.find(owner,project.id()).isEmpty()); assertTrue(plans.find(plan).isEmpty());
        InputRow input=generationInputs.find(step).orElseThrow();
        assertEquals("IMAGE".equals(kind)?"IMAGES":"VIDEOS",input.stage());
        assertEquals(1,input.modelId()); assertEquals("图片提示词",input.prompt());
        assertEquals(3000,input.durationMs()); assertEquals(1,input.shotNo());
        assertNull(input.inputObjectId()); assertNull(input.inputKind()); assertNull(input.sourceCandidateId());
        assertEquals(0,json.readTree(input.referenceObjectIds()).size());
        assertEquals(taskBefore,tasks.find(task).orElseThrow()); assertEquals(stepBefore,tasks.steps(task));
        assertEquals(authorizationBefore,jdbc.queryForList("SELECT * FROM billing_authorization WHERE id=?",authorization));
    }

    @Test void existingFrozenInputIsKeptExactlyAsSubmittedInsteadOfBeingReplacedFromThePlan() {
        long owner=user(); var project=project(owner); long plan=plan(project.id(),1);
        long task=task(owner,project.id(),"REDO_SHOT","UNKNOWN");
        jdbc.update("UPDATE business_task SET plan_version_id=? WHERE id=?",plan,task);
        pendingAuthorization(owner,project.id(),task,"VIDEO");
        long step=unknownProviderStep(task,plans.shots(plan).getFirst().id(),1);
        generationInputs.insert(new InputRow(step,"VIDEOS",1,"提交时的原始提示词",8000,9,null,null,null,"[]",clock.instant()));
        var before=generationInputs.find(step).orElseThrow();
        projectService.delete(owner,project.id());
        assertEquals(before,generationInputs.find(step).orElseThrow());
        assertTrue(plans.find(plan).isEmpty());
    }

    @Test void missingLegacyPollingInputRejectsDeletionAndRollsBackEarlierSnapshotCopies() {
        long owner=user(); var project=project(owner); long plan=plan(project.id(),1);
        long task=task(owner,project.id(),"GENERATE","UNKNOWN");
        jdbc.update("UPDATE business_task SET plan_version_id=? WHERE id=?",plan,task);
        pendingAuthorization(owner,project.id(),task,"VIDEO");
        long valid=unknownProviderStep(task,plans.shots(plan).getFirst().id(),1);
        unknownProviderStep(task,null,2); service.archive(owner,project.id(),true);
        var error=assertThrows(BusinessException.class,() -> projectService.delete(owner,project.id()));
        assertEquals(ErrorCode.CONFLICT,error.code());
        assertEquals("待核实媒体任务的原始输入不完整，暂时无法删除聊天，请先在后台完成结果核实",error.getMessage());
        assertTrue(generationInputs.find(valid).isEmpty()); assertTrue(plans.find(plan).isPresent());
        assertTrue(projects.find(owner,project.id()).isPresent()); assertTrue(conversations.archive(owner,project.id()).isPresent());
        assertEquals(2,tasks.steps(task).size());
    }

    @Test void completedChatDeletionCascadesOnlyChatContentAndPreservesExecutionBillingAndSavedWork() {
        long owner=user(); var project=project(owner); long plan=plan(project.id(),1);
        message(project.id(),"TEXT","已完成回复",null); projects.addSelection(project.id(),"ASSET",501,clock.instant());
        service.archive(owner,project.id(),true);
        long firstTask=0;
        for(String state:List.of("SUCCEEDED","FAILED","PARTIAL","CANCELLED")) {
            long task=task(owner,project.id(),"GENERATE",state); if(firstTask==0) firstTask=task;
            userTasks.insertEntry(owner,task);
            jdbc.update("INSERT INTO task_step(task_id,step_no,step_type,status) VALUES (?,1,'IMAGE',?)",task,state);
        }
        jdbc.update("INSERT INTO candidate(user_id,project_id,task_id,kind,title,text_content,status,generated_at,expires_at)"
                + " VALUES (?,?,?,'TEXT','保留候选','保留文本','AVAILABLE',UTC_TIMESTAMP(3),DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 1 HOUR))",
                owner,project.id(),firstTask);
        long candidate=jdbc.queryForObject("SELECT id FROM candidate WHERE project_id=?",Long.class,project.id());
        jdbc.update("INSERT INTO final_work(user_id,work_type,title,text_content,source_group_key,source_group_name,project_id,"
                + " candidate_id,saved_at,permanent,grace_days,status) VALUES (?,'TEXT','已保存作品','保存文本',?,?,?,? ,UTC_TIMESTAMP(3),1,0,'AVAILABLE')",
                owner,key(),"来源聊天",project.id(),candidate);
        jdbc.update("INSERT INTO billing_authorization(user_id,idempotency_key,purpose,project_id,model_config_id,price_version_id,"
                + " max_micro,status,settled_text_micro,created_at,updated_at) VALUES (?,?,'CHAT',?,1,1,100,'SETTLED',10,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                owner,key(),project.id());
        long authorization=jdbc.queryForObject("SELECT id FROM billing_authorization WHERE project_id=?",Long.class,project.id());
        jdbc.update("INSERT INTO credit_account(user_id,balance_micro,reserved_micro,updated_at) VALUES (?,990,0,UTC_TIMESTAMP(3))",owner);
        jdbc.update("INSERT INTO credit_ledger(event_key,user_id,entry_type,amount_micro,balance_after_micro,available_after_micro,"
                + " authorization_id,operator,created_at) VALUES (?,?,'SETTLE',10,990,990,?,'TEST',UTC_TIMESTAMP(3))",key(),owner,authorization);
        var taskRows=jdbc.queryForList("SELECT * FROM business_task WHERE project_id=? ORDER BY id",project.id());
        var candidates=jdbc.queryForList("SELECT * FROM candidate WHERE project_id=?",project.id());
        var works=jdbc.queryForList("SELECT * FROM final_work WHERE project_id=?",project.id());
        var bills=jdbc.queryForList("SELECT * FROM billing_authorization WHERE project_id=?",project.id());
        var ledger=jdbc.queryForList("SELECT * FROM credit_ledger WHERE user_id=?",owner);
        var account=jdbc.queryForList("SELECT * FROM credit_account WHERE user_id=?",owner);
        projectService.delete(owner,project.id());
        assertTrue(projects.find(owner,project.id()).isEmpty()); assertTrue(plans.find(plan).isEmpty());
        for(String table:List.of("project_archive","project_message","project_selection","plan_version"))
            assertEquals(0,count(table,project.id()),table);
        assertEquals(taskRows,jdbc.queryForList("SELECT * FROM business_task WHERE project_id=? ORDER BY id",project.id()));
        assertEquals(candidates,jdbc.queryForList("SELECT * FROM candidate WHERE project_id=?",project.id()));
        assertEquals(works,jdbc.queryForList("SELECT * FROM final_work WHERE project_id=?",project.id()));
        assertEquals(bills,jdbc.queryForList("SELECT * FROM billing_authorization WHERE project_id=?",project.id()));
        assertEquals(ledger,jdbc.queryForList("SELECT * FROM credit_ledger WHERE user_id=?",owner));
        assertEquals(account,jdbc.queryForList("SELECT * FROM credit_account WHERE user_id=?",owner));
        assertEquals(4,jdbc.queryForObject("SELECT COUNT(*) FROM user_task_entry WHERE user_id=?",Integer.class,owner));
        assertEquals(4,jdbc.queryForObject("SELECT COUNT(*) FROM task_step s JOIN business_task t ON t.id=s.task_id WHERE t.project_id=?",Integer.class,project.id()));
    }

    @Test void taskCreationRejectsMissingOrForeignProjectsButKeepsProjectlessAnalysisSupported() {
        long owner=user(), other=user(); var foreign=project(other); var creation=creation(projects);
        for(long project:List.of(foreign.id(),999999999L)) {
            String key=key();
            assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,
                    () -> creation.create(new GeneratedId(),draft(owner,project,key),clock.instant())).code());
            assertTrue(tasks.findByKey(owner,key).isEmpty());
        }
        var id=new GeneratedId(); String key=key();
        creation.create(id,draft(owner,null,key),clock.instant());
        assertNull(tasks.find(id.value()).orElseThrow().projectId());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM user_task_entry WHERE task_id=?",Integer.class,id.value()));
    }

    @Test void deletionThatLocksFirstPreventsLaterTaskCreationFromLeavingAnOrphan() throws Exception {
        long owner=user(); var project=project(owner); service.archive(owner,project.id(),true);
        var locked=new CountDownLatch(1); var release=new CountDownLatch(1); var attempted=new CountDownLatch(1);
        var deleteRows=mock(ProjectMapper.class,AdditionalAnswers.delegatesTo(projects));
        doAnswer(call -> { var row=projects.lock(project.id()); locked.countDown(); await(release); return row; })
                .when(deleteRows).lock(project.id());
        var deleting=proxy(new ProjectService(deleteRows,mock(CreatorService.class),mock(ReferenceService.class),clock,generationInputs),ProjectService.class);
        var createRows=mock(ProjectMapper.class,AdditionalAnswers.delegatesTo(projects));
        doAnswer(call -> { attempted.countDown(); return projects.lock(project.id()); }).when(createRows).lock(project.id());
        var creating=creation(createRows); String key=key();
        try(var pool=Executors.newFixedThreadPool(2)) {
            var deletion=pool.submit(() -> deleting.delete(owner,project.id()));
            try {
                assertTrue(locked.await(5,TimeUnit.SECONDS));
                var creation=pool.submit(() -> assertThrows(BusinessException.class,
                        () -> creating.create(new GeneratedId(),draft(owner,project.id(),key),clock.instant())).code());
                assertTrue(attempted.await(5,TimeUnit.SECONDS));
                assertThrows(TimeoutException.class,() -> creation.get(150,TimeUnit.MILLISECONDS));
                release.countDown(); deletion.get(10,TimeUnit.SECONDS);
                assertEquals(ErrorCode.NOT_FOUND,creation.get(10,TimeUnit.SECONDS));
            } finally { release.countDown(); }
        }
        assertTrue(tasks.findByKey(owner,key).isEmpty()); assertTrue(projects.find(owner,project.id()).isEmpty());
        assertEquals(0,count("project_archive",project.id())); assertEquals(0,count("business_task",project.id()));
    }

    @Test void creationThatLocksFirstMakesDeletionObserveTheCommittedActiveTaskAndReturnConflict() throws Exception {
        long owner=user(); var project=project(owner); service.archive(owner,project.id(),true);
        var locked=new CountDownLatch(1); var release=new CountDownLatch(1); var attempted=new CountDownLatch(1);
        var createRows=mock(ProjectMapper.class,AdditionalAnswers.delegatesTo(projects));
        doAnswer(call -> { var row=projects.lock(project.id()); locked.countDown(); await(release); return row; })
                .when(createRows).lock(project.id());
        var creating=creation(createRows); String key=key();
        var deleteRows=mock(ProjectMapper.class,AdditionalAnswers.delegatesTo(projects));
        doAnswer(call -> { attempted.countDown(); return projects.lock(project.id()); }).when(deleteRows).lock(project.id());
        var deleting=proxy(new ProjectService(deleteRows,mock(CreatorService.class),mock(ReferenceService.class),clock,generationInputs),ProjectService.class);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var creation=pool.submit(() -> creating.create(new GeneratedId(),draft(owner,project.id(),key),clock.instant()));
            try {
                assertTrue(locked.await(5,TimeUnit.SECONDS));
                var deletion=pool.submit(() -> assertThrows(BusinessException.class,() -> deleting.delete(owner,project.id())).code());
                assertTrue(attempted.await(5,TimeUnit.SECONDS));
                assertThrows(TimeoutException.class,() -> deletion.get(150,TimeUnit.MILLISECONDS));
                release.countDown(); creation.get(10,TimeUnit.SECONDS);
                assertEquals(ErrorCode.CONFLICT,deletion.get(10,TimeUnit.SECONDS));
            } finally { release.countDown(); }
        }
        assertEquals("RUNNING",tasks.findByKey(owner,key).orElseThrow().status());
        assertTrue(projects.find(owner,project.id()).isPresent()); assertTrue(conversations.archive(owner,project.id()).isPresent());
    }

    @Test void deletionDoesNotDeadlockWithACompletionThatUpdatesTaskThenMessageAndProject() throws Exception {
        long owner=user(); var project=project(owner); long task=task(owner,project.id(),"CHAT","RUNNING");
        long message=message(project.id(),"TEXT","处理中",null); projects.updateMessage(message,"处理中","RUNNING",null);
        var taskLocked=new CountDownLatch(1); var projectLocked=new CountDownLatch(1);
        var deleteRows=mock(ProjectMapper.class,AdditionalAnswers.delegatesTo(projects));
        doAnswer(call -> { var row=projects.lock(project.id()); projectLocked.countDown(); return row; })
                .when(deleteRows).lock(project.id());
        var deleting=proxy(new ProjectService(deleteRows,mock(CreatorService.class),mock(ReferenceService.class),clock,generationInputs),ProjectService.class);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var completing=pool.submit(() -> transaction().executeWithoutResult(ignored -> {
                tasks.updateStatus(task,"SUCCEEDED",null,null,clock.instant()); taskLocked.countDown(); await(projectLocked);
                projects.updateMessage(message,"已完成","DONE",null); projects.touch(project.id(),clock.instant());
            }));
            assertTrue(taskLocked.await(5,TimeUnit.SECONDS));
            var deletion=pool.submit(() -> assertThrows(BusinessException.class,() -> deleting.delete(owner,project.id())).code());
            assertEquals(ErrorCode.CONFLICT,deletion.get(15,TimeUnit.SECONDS));
            completing.get(15,TimeUnit.SECONDS);
        }
        assertTrue(projects.find(owner,project.id()).isPresent());
        assertEquals("SUCCEEDED",tasks.find(task).orElseThrow().status());
        assertEquals("DONE",projects.message(message).orElseThrow().status());
    }

    private TaskCreationService creation(ProjectMapper rows) {
        return new TaskCreationService(tasks,userTasks,rows,transaction());
    }

    private long pendingAuthorization(long user,long project,long task,String kind) {
        String key=key();
        jdbc.update("INSERT INTO billing_authorization(user_id,idempotency_key,purpose,project_id,model_config_id,price_version_id,"
                + "max_micro,status,created_at,updated_at) VALUES (?,?,?,?,1,1,100,'RECONCILING',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                user,key,kind,project);
        long id=jdbc.queryForObject("SELECT id FROM billing_authorization WHERE user_id=? AND idempotency_key=?",Long.class,user,key);
        tasks.insertTaskAuthorization(task,kind,id); return id;
    }

    private long unknownProviderStep(long task,Long shot,int number) {
        return unknownProviderStep(task,shot,number,"VIDEO");
    }

    private long unknownProviderStep(long task,Long shot,int number,String kind) {
        jdbc.update("INSERT INTO task_step(task_id,step_no,step_type,shot_id,status,provider_task_id,finished_at)"
                + " VALUES (?,?,?,?,'UNKNOWN',?,UTC_TIMESTAMP(3))",task,number,kind,shot,"fixture-provider-"+number);
        return jdbc.queryForObject("SELECT id FROM task_step WHERE task_id=? AND step_no=?",Long.class,task,number);
    }

    private TaskRow draft(long user,Long project,String key) {
        var now=clock.instant();
        return new TaskRow(0,user,project,null,project==null?"ANALYSIS":"COMPOSE","RUNNING",key,null,null,null,null,null,
                null,null,null,null,null,null,false,now,now);
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(10,TimeUnit.SECONDS)); }
        catch(InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
    }
}
