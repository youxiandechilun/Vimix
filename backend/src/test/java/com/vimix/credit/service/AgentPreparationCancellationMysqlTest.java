package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.service.AgentHostClient;
import com.vimix.agent.service.AgentUnitService.StartRequest;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.workbench.service.ChatService;
import com.vimix.workbench.service.TaskRecoveryService;
import com.vimix.workbench.service.TaskWaitingStopService;
import com.vimix.agent.service.AgentUnitService.CompletionHandler;
import com.vimix.agent.model.AgentModels.UnitResult;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.time.Clock;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 真实事务验证：准备取消与单元登记串行，宿主启动间隙的取消不会丢失。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentPreparationCancellationMysqlTest extends SdkBillingMysqlFixture {
    private TaskRow preparing() {
        var unit = unit(500);
        long id = unit.taskId();
        sql("DELETE FROM agent_unit WHERE unit_id = '" + unit.unitId() + "'");
        sql("INSERT INTO project (id,user_id,mode,title,status,created_at,updated_at) VALUES ("
                + id + "," + unit.userId() + ",'REFERENCE','取消测试','DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO project_message (id,project_id,role,kind,content,status,created_at) VALUES ("
                + id + "," + id + ",'AGENT','TEXT','正在转写','RUNNING',UTC_TIMESTAMP(3))");
        sql("UPDATE business_task SET project_id = " + id + ", message_id = " + id + " WHERE id = " + id);
        return tasks.find(id).orElseThrow();
    }

    private StartRequest request(TaskRow task) {
        return new StartRequest(task.userId(), task, task.projectId(), "CHAT", null, null, task.messageId(),
                SdkBillingPolicyTest.model(), null, "测试", "测试", List.of(), List.of(), List.of(), 1);
    }

    @Test
    void preparationCancellationReleasesOnlyTextBudgetAndCannotRestartOrOverwriteCompletedMessage() {
        var task = preparing(); var host = mock(AgentHostClient.class); var units = units(host);
        assertTrue(units.cancel(task.userId(), task.id()));
        assertEquals("CANCELLED", tasks.find(task.id()).orElseThrow().status());
        assertEquals("RELEASED", billing.authorization(task.authorizationId()).status());
        assertEquals(0L, credits.account(task.userId()).orElseThrow().reservedMicro());
        assertEquals("CANCELLED", projects.message(task.messageId()).orElseThrow().status());
        assertThrows(BusinessException.class, () -> units.start(request(task)));
        assertTrue(tasks.unitByTask(task.id()).isEmpty());
        verify(host, never()).start(any());
        sql("UPDATE project_message SET status = 'DONE', content = '已经完成的内容' WHERE id = " + task.messageId());
        assertTrue(units.cancel(task.userId(), task.id()));
        assertEquals("已经完成的内容", projects.message(task.messageId()).orElseThrow().content());
    }

    @Test
    void cancellationDuringHostDispatchIsRepeatedAfterHostAcceptsTheUnit() throws Exception {
        var task = preparing(); var host = mock(AgentHostClient.class); var units = units(host);
        when(host.devSimulatorBaseUrl()).thenReturn("http://127.0.0.1:18090/dev-sim/v1");
        var dispatching = new CountDownLatch(1); var allowResponse = new CountDownLatch(1);
        doAnswer(ignored -> {
            dispatching.countDown(); assertTrue(allowResponse.await(5, TimeUnit.SECONDS)); return null;
        }).when(host).start(any());
        try (var executor = Executors.newSingleThreadExecutor()) {
            var started = executor.submit(() -> units.start(request(task)));
            assertTrue(dispatching.await(5, TimeUnit.SECONDS));
            assertNotNull(tasks.find(task.id()).orElseThrow().sdkUnitId());
            assertTrue(units.cancel(task.userId(), task.id()));
            assertEquals("CANCEL_REQUESTED", tasks.find(task.id()).orElseThrow().status());
            assertEquals("RESERVED", billing.authorization(task.authorizationId()).status());
            allowResponse.countDown();
            String unitId = started.get(5, TimeUnit.SECONDS);
            verify(host, times(2)).cancel(unitId);
            verify(host, times(1)).start(any());
        } finally { allowResponse.countDown(); }
    }

    @Test
    void anotherUserCannotCancelAQueuedAudioPreparation() {
        var task = preparing(); var host = mock(AgentHostClient.class);
        assertThrows(BusinessException.class, () -> units(host).cancel(task.userId() + 1000, task.id()));
        assertEquals("RUNNING", tasks.find(task.id()).orElseThrow().status());
        assertEquals("RESERVED", billing.authorization(task.authorizationId()).status());
        verifyNoInteractions(host);
    }

    @Test void lostStartAcknowledgementKeepsUnknownChargeAndTheOriginalAuthorizationOpen() {
        var task=preparing();var host=mock(AgentHostClient.class);var units=units(host);
        when(host.devSimulatorBaseUrl()).thenReturn("http://127.0.0.1:18090/dev-sim/v1");
        doThrow(new BusinessException(ErrorCode.AGENT_UNAVAILABLE)).when(host).start(any());
        assertThrows(BusinessException.class,()->units.start(request(task)));
        var original=tasks.unitByTask(task.id()).orElseThrow();
        var charge=charge(original,"lost-ack");assertTrue(service.authorize(original,charge).allowed());
        record(original,charge,"unknown",1,null);
        var chat=new ChatService(null,null,projects,tasks,null,billing,null,null,null,new TransactionTemplate(manager),
                null,null,Clock.systemUTC(),null,null,null,chatStreams,null,null,null);
        ReflectionTestUtils.invokeMethod(chat,"failed",task,task.messageId(),new BusinessException(ErrorCode.AGENT_UNAVAILABLE));
        assertEquals("UNKNOWN",tasks.find(task.id()).orElseThrow().status());
        assertEquals("UNIT_START_UNKNOWN",tasks.find(task.id()).orElseThrow().errorCode());
        assertEquals("RUNNING",billing.authorization(task.authorizationId()).status());
        assertEquals("UNKNOWN",calls.find(charge.id()).orElseThrow().status());
        assertEquals("RUNNING",projects.message(task.messageId()).orElseThrow().status());
        assertEquals("正在转写",projects.message(task.messageId()).orElseThrow().content());
    }

    @Test void receiptRecoveryFindsTheOwnedUnitEvenWhenTheTaskLinkWasNotSaved() {
        var original=unit(500);var host=mock(AgentHostClient.class);
        sql("UPDATE business_task SET status='UNKNOWN',error_code='UNIT_STALE' WHERE id="+original.taskId());
        when(host.recovery(original.unitId(),false)).thenReturn(new AgentHostClient.Recovery(original.unitId(),"DELIVERY_PENDING",true,false));
        var recovery=new TaskRecoveryService(tasks,host,billing);
        assertTrue(recovery.get(original.userId(),original.taskId()).canRecover());
        when(host.recovery(original.unitId(),true)).thenAnswer(ignored->{
            tasks.updateStatus(original.taskId(),"SUCCEEDED",null,null,Clock.systemUTC().instant());
            return new AgentHostClient.Recovery(original.unitId(),"DELIVERED",true,true);
        });
        assertEquals("COMPLETED",recovery.recover(original.userId(),original.taskId()).state());
        assertEquals("RESERVED",billing.authorization(original.taskId()).status(),"核实入口不自行修改计费");
        verify(host).recovery(original.unitId(),true);
    }

    @Test void explicitlyStoppingStaleWaitingPreservesUnknownBillingAndIgnoresLateBusinessPublication() {
        var preparing=preparing();var host=mock(AgentHostClient.class);
        when(host.devSimulatorBaseUrl()).thenReturn("http://127.0.0.1:18090/dev-sim/v1");
        units(host).start(request(preparing));
        var original=tasks.unitByTask(preparing.id()).orElseThrow();var charge=charge(original,"stopped-wait");
        assertTrue(service.authorize(original,charge).allowed());record(original,charge,"unknown",1,null);
        billing.finalizeAuthorization(original.taskId());
        sql("UPDATE business_task SET status='UNKNOWN',error_code='UNIT_STALE' WHERE id="+original.taskId());
        sql("UPDATE agent_unit SET status='FAILED' WHERE unit_id='"+original.unitId()+"'");
        var completed=new com.vimix.common.web.GeneratedId();var pending=new com.vimix.common.web.GeneratedId();
        tasks.insertStep(completed,original.taskId(),1,"MODEL_START",null,null);
        tasks.insertStep(pending,original.taskId(),2,"ANALYSIS",null,null);
        tasks.updateStep(completed.value(),"SUCCEEDED",null,null,null,Clock.systemUTC().instant());
        tasks.updateStep(pending.value(),"UNKNOWN",null,"UNIT_STALE","等待",Clock.systemUTC().instant());
        when(host.recovery(original.unitId(),false)).thenReturn(new AgentHostClient.Recovery(original.unitId(),"UNAVAILABLE",false,false));
        when(host.stopWaiting(original.unitId())).thenReturn(true);
        var recovery=new TaskRecoveryService(tasks,host,billing);
        var waiting=new TaskWaitingStopService(recovery,tasks,projects,host,billing,chatStreams,Clock.systemUTC(),manager);
        assertTrue(recovery.get(original.userId(),original.taskId()).canStopWaiting());
        assertTrue(waiting.stop(original.userId(),original.taskId()).canRetry());
        assertEquals("WAITING_STOPPED",tasks.find(original.taskId()).orElseThrow().errorCode());
        assertEquals("CANCELLED",tasks.unit(original.unitId()).orElseThrow().status());
        assertEquals("RECONCILING",billing.authorization(original.taskId()).status());
        assertEquals("UNKNOWN",calls.find(charge.id()).orElseThrow().status());
        assertEquals("SUCCEEDED",tasks.steps(original.taskId()).getFirst().status());
        assertEquals("CANCELLED",tasks.steps(original.taskId()).getLast().status());
        assertEquals("FAILED",projects.message(preparing.messageId()).orElseThrow().status());
        assertEquals("正在转写",projects.message(preparing.messageId()).orElseThrow().content());
        assertTrue(waiting.stop(original.userId(),original.taskId()).canRetry());
        verify(host,times(1)).stopWaiting(original.unitId());
        var handler=mock(CompletionHandler.class);when(handler.supports("CHAT")).thenReturn(true);
        units(handler).complete(original,new UnitResult(original.unitId(),"completed","迟到文本",null,"late-run",false));
        verify(handler,never()).complete(any(),any(),any());verify(handler,never()).afterComplete(any(),any());
        assertEquals("WAITING_STOPPED",tasks.find(original.taskId()).orElseThrow().errorCode());
        record(original,charge,"settled",2,new com.vimix.credit.model.SdkBillingModels.Tokens(10L,1L,0L,0L));
        assertEquals("SETTLED",calls.find(charge.id()).orElseThrow().status());
        assertEquals("SETTLED",billing.authorization(original.taskId()).status());
    }

    @Test void aStillRunningHostOrMissingStopAcknowledgementCannotUnlockStaleWaiting() {
        var original=unit(500);
        sql("UPDATE business_task SET status='UNKNOWN',error_code='UNIT_STALE' WHERE id="+original.taskId());
        sql("UPDATE agent_unit SET status='FAILED' WHERE unit_id='"+original.unitId()+"'");
        var host=mock(AgentHostClient.class);var recovery=new TaskRecoveryService(tasks,host,billing);
        var waiting=new TaskWaitingStopService(recovery,tasks,projects,host,billing,chatStreams,Clock.systemUTC(),manager);
        when(host.recovery(original.unitId(),false)).thenReturn(new AgentHostClient.Recovery(original.unitId(),"RUNNING",false,false));
        assertThrows(BusinessException.class,()->waiting.stop(original.userId(),original.taskId()));
        verify(host,never()).stopWaiting(anyString());
        when(host.recovery(original.unitId(),false)).thenReturn(new AgentHostClient.Recovery(original.unitId(),"UNAVAILABLE",false,false));
        when(host.stopWaiting(original.unitId())).thenReturn(false);
        assertThrows(BusinessException.class,()->waiting.stop(original.userId(),original.taskId()));
        assertEquals("UNKNOWN",tasks.find(original.taskId()).orElseThrow().status());
        assertEquals("RESERVED",billing.authorization(original.taskId()).status());
    }
}
