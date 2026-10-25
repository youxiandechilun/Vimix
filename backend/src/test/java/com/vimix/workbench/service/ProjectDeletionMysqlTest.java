package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.workbench.mapper.ProjectMapper;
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
    @ParameterizedTest @ValueSource(strings = {"QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"})
    void everyTaskTypeBlocksDeletionWhileExecutionOrReconciliationIsUnfinished(String state) {
        long owner=user();
        for(String type:List.of("CHAT","ANALYSIS","DISTILL","GENERATE","REDO_SHOT","COMPOSE")) {
            var project=project(owner); service.archive(owner,project.id(),true);
            long task=task(owner,project.id(),type,state); var before=tasks.find(task).orElseThrow();
            var error=assertThrows(BusinessException.class,() -> projectService.delete(owner,project.id()));
            assertEquals(ErrorCode.CONFLICT,error.code(),type+":"+state);
            assertEquals("聊天中仍有进行中或结果待核实的任务，请等待任务结束或完成核实后再删除",error.getMessage());
            assertTrue(projects.find(owner,project.id()).isPresent());
            assertTrue(conversations.archive(owner,project.id()).isPresent());
            assertEquals(before,tasks.find(task).orElseThrow());
        }
    }

    @Test void unfinishedStepOrAgentUnitStillBlocksDeletionWhenParentStatusIsAlreadyTerminal() {
        long owner=user(); var stepProject=project(owner); var unitProject=project(owner);
        long stepTask=task(owner,stepProject.id(),"GENERATE","PARTIAL");
        jdbc.update("INSERT INTO task_step(task_id,step_no,step_type,status) VALUES (?,1,'VIDEO','UNKNOWN')",stepTask);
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
        var deleting=proxy(new ProjectService(deleteRows,mock(CreatorService.class),mock(ReferenceService.class),clock),ProjectService.class);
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
        var deleting=proxy(new ProjectService(deleteRows,mock(CreatorService.class),mock(ReferenceService.class),clock),ProjectService.class);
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
        var deleting=proxy(new ProjectService(deleteRows,mock(CreatorService.class),mock(ReferenceService.class),clock),ProjectService.class);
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
