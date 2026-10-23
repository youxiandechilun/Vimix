package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.service.AgentHostClient;
import com.vimix.agent.service.AgentUnitService.StartRequest;
import com.vimix.common.web.BusinessException;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
}
