package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.common.web.GeneratedId;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** A random private MySQL database; no provider, backend restart or paid call. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches="jdbc:mysql://(127\\.0\\.0\\.1|localhost):.*")
class StudioVideoCapacityGateMysqlTest extends ProjectConversationMysqlFixture {
    @Test @Timeout(20) void realMapperCountsAcrossProjectsIncludingUnknownWithoutProviderIdButIsolatesUsersAndTerminalMedia() {
        long owner=user(),other=user(),a=project(owner).id(),b=project(owner).id(),c=project(other).id();
        long first=task(owner,a,"GENERATE","RUNNING"),second=task(owner,b,"GENERATE","UNKNOWN");
        long closedParent=task(owner,b,"GENERATE","CANCELLED"),foreign=task(other,c,"GENERATE","RUNNING");
        for(int index=1;index<=25;index++)step(first,index,"VIDEO","RUNNING","polling-"+index);
        long unknown=0;for(int index=1;index<=24;index++)unknown=step(second,index,"VIDEO","UNKNOWN",null);
        step(closedParent,1,"VIDEO","UNKNOWN",null);
        for(int index=1;index<=3;index++)step(foreign,index,"VIDEO","RUNNING","foreign-"+index);
        int terminalNumber=30;
        for(String status:new String[]{"QUEUED","SUCCEEDED","FAILED","CANCELLED"})step(second,terminalNumber++,"VIDEO",status,null);
        step(second,50,"IMAGE","RUNNING",null);
        assertEquals(50,tasks.countOwnedActiveVideoSteps(owner));assertEquals(3,tasks.countOwnedActiveVideoSteps(other));
        long targetTask=task(owner,a,"GENERATE","RUNNING"),target=step(targetTask,1,"VIDEO","QUEUED",null);
        var completion=mock(MediaTaskCompletionService.class);var stopped=new AtomicBoolean();
        var restart=new StudioVideoCapacityGate(tasks,completion,millis->{assertEquals(500,millis);stopped.set(true);});
        assertFalse(restart.begin(owner,targetTask,target,stopped::get));verifyNoInteractions(completion);
        tasks.updateStep(unknown,"FAILED",null,"CONFIRMED_FAILURE","confirmed",clock.instant());
        when(completion.begin(targetTask,target)).thenAnswer(call->transaction().execute(tx->{
            tasks.lockTask(targetTask);tasks.lockSteps(targetTask);
            return tasks.updateStep(target,"RUNNING",null,null,null,clock.instant())==1;
        }));
        assertTrue(new StudioVideoCapacityGate(tasks,completion).begin(owner,targetTask,target,()->false));
        assertEquals(50,tasks.countOwnedActiveVideoSteps(owner));assertEquals(3,tasks.countOwnedActiveVideoSteps(other));
    }

    @Test @Timeout(15) void admissionSuspendsCallerRepeatableReadSnapshotAndSeesCommittedCapacityFromAnotherProject() {
        long owner=user(),a=project(owner).id(),b=project(owner).id();
        long oldTask=task(owner,a,"GENERATE","RUNNING"),nextTask=task(owner,b,"GENERATE","RUNNING");
        for(int index=1;index<=49;index++)step(oldTask,index,"VIDEO","UNKNOWN",null);
        long fiftieth=step(oldTask,50,"VIDEO","QUEUED",null),waiting=step(nextTask,1,"VIDEO","QUEUED",null);
        var completion=mock(MediaTaskCompletionService.class);var stopped=new AtomicBoolean();
        var gate=proxy(new StudioVideoCapacityGate(tasks,completion,millis->{assertEquals(500,millis);stopped.set(true);}),StudioVideoCapacityGate.class);
        var outer=new TransactionTemplate(manager);outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        try(var writer=Executors.newSingleThreadExecutor()) {
            outer.executeWithoutResult(tx->{
                assertEquals(49,tasks.countOwnedActiveVideoSteps(owner));
                try { assertEquals(1,writer.submit(()->tasks.updateStep(fiftieth,"RUNNING",null,null,null,clock.instant())).get(5,TimeUnit.SECONDS).intValue()); }
                catch(Exception failure) { throw new AssertionError(failure); }
                assertFalse(gate.begin(owner,nextTask,waiting,stopped::get));
                assertTrue(stopped.get());assertEquals(49,tasks.countOwnedActiveVideoSteps(owner));
            });
        }
        assertEquals(50,tasks.countOwnedActiveVideoSteps(owner));verifyNoInteractions(completion);
    }

    private long step(long task,int number,String type,String status,String providerId) {
        var id=new GeneratedId();tasks.insertStep(id,task,number,type,null,"capacity-fixture");
        if(!"QUEUED".equals(status))tasks.updateStep(id.value(),status,providerId,null,null,clock.instant());
        return id.value();
    }
}
