package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.mapper.GenerationQualityMapper.Row;
import java.time.Instant;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.util.concurrent.*;

/** 真实私有库验证验收状态CAS、所有权、未用预算及迁移级联；无外部模型调用。 */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class VideoQualityMysqlTest extends SdkBillingMysqlFixture {
    @Test void reviewClaimIsUniqueAndUncertainCannotBeAcceptedByAnotherUser() throws Exception {
        var unit=unit(10000); var id=new GeneratedId(); var now=Instant.now();
        tasks.insertStep(id,unit.taskId(),1,"VIDEO",null,"model:99");
        generationQuality.insert(new Row(id.value(),unit.taskId(),unit.userId(),unit.taskId(),99,"{}",null,"PENDING",null,now,now));
        var pool=Executors.newFixedThreadPool(2);
        try {
            var a=pool.submit(()->generationQuality.start(id.value(),500001,now));
            var b=pool.submit(()->generationQuality.start(id.value(),500002,now));
            assertEquals(1,a.get(5,TimeUnit.SECONDS)+b.get(5,TimeUnit.SECONDS));
        } finally { pool.shutdownNow(); }
        assertEquals("RUNNING",generationQuality.find(id.value()).orElseThrow().state());
        assertEquals(1,generationQuality.finish(id.value(),"NEEDS_REVIEW","{\"summary\":\"证据不足\"}",now));
        assertEquals(0,generationQuality.finish(id.value(),"PASS","{}",now),"迟到的结果不能覆盖已暂停的验收决定");
        assertEquals(0,generationQuality.accept(unit.userId()+100,id.value(),now));
        assertEquals(1,generationQuality.accept(unit.userId(),id.value(),now));
        assertTrue(generationQuality.find(id.value()).orElseThrow().reportJson().contains("证据不足"),"接受不抹除原验收报告");
        assertEquals("ACCEPTED",generationQuality.find(id.value()).orElseThrow().state());
    }
    @Test void pendingReviewOfEndedTaskIsFindableForBudgetCleanupAndStepDeletionCascades() {
        var unit=unit(10000); var id=new GeneratedId(); var now=Instant.now();
        tasks.insertStep(id,unit.taskId(),1,"VIDEO",null,"model:99");
        generationQuality.insert(new Row(id.value(),unit.taskId(),unit.userId(),unit.taskId(),99,"{}",null,"PENDING",null,now,now));
        assertTrue(generationQuality.closedPending().stream().noneMatch(r->r.stepId()==id.value()));
        tasks.updateStatus(unit.taskId(),"PARTIAL","fixture",null,now);
        assertTrue(generationQuality.closedPending().stream().anyMatch(r->r.stepId()==id.value()));
        assertEquals(1,generationQuality.finish(id.value(),"CANCELLED",null,now));
        billing.releaseUnused(unit.taskId());
        assertEquals(0,credits.account(unit.userId()).orElseThrow().reservedMicro());
        assertEquals(1_000_000,credits.account(unit.userId()).orElseThrow().balanceMicro());
        sql("DELETE FROM task_step WHERE id="+id.value()); assertTrue(generationQuality.find(id.value()).isEmpty());
    }
}
