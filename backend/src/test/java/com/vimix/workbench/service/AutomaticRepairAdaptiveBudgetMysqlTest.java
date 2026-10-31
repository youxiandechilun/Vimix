package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.workbench.mapper.AutomaticVideoRepairMapper;
import com.vimix.workbench.mapper.AutomaticVideoRepairMapper.*;
import java.nio.file.*;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Actual private MySQL transaction boundaries for the frozen adaptive review ceiling. */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AutomaticRepairAdaptiveBudgetMysqlTest extends ProjectConversationMysqlFixture {
    AutomaticVideoRepairMapper repairs;
    final String initial="{\"maxShots\":3,\"targetDurationMs\":11600,\"planningMaxPoints\":1}";
    final String narrowed="{\"maxShots\":3,\"targetDurationMs\":11600,\"planningMaxPoints\":1,\"reviewUnitBudgetMicro\":1250000}";
    @BeforeAll void repairSchema()throws Exception{
        Path root=Files.isDirectory(Path.of("database"))?Path.of("database"):Path.of("..","database");
        try(var c=jdbc.getDataSource().getConnection();var reader=Files.newBufferedReader(root.resolve("upgrade/051_automatic_video_repair.sql"))){
            var runner=new ScriptRunner(c);runner.setLogWriter(null);runner.setStopOnError(true);runner.runScript(reader);
        }
        repairs=mapper(AutomaticVideoRepairMapper.class);
    }
    record Sample(long rootTaskId,long user,long project,long originalPlan,long correctedPlan,Root original){}
    Sample sample(){
        long user=user(),project=project(user).id(),originalPlan=plan(project,1),correctedPlan=plan(project,2),task=task(user,project,"GENERATE","PARTIAL");var now=clock.instant();
        repairs.insert(new Root(task,user,project,originalPlan,"SMART",10_600_000,1_636_362,"PLANNING","same-canvas","a".repeat(64),"{}",9,4,"high",1,null,now,now));
        repairs.insertAttempt(new Attempt(task,1,"PLANNING",null,null,null,null,initial,null,now,now));
        return new Sample(task,user,project,originalPlan,correctedPlan,repairs.find(task).orElseThrow());
    }
    @Test void contextAndCorrectedPlanCommitTogetherWithoutRefreshingTheRootMaximumSpentOrAttempt(){
        var s=sample();assertNull(repairs.contextForCorrectedPlan(s.correctedPlan));
        transaction().executeWithoutResult(status->{
            projects.lock(s.project).orElseThrow();repairs.lock(s.rootTaskId).orElseThrow();
            assertEquals(1,repairs.updateAttemptContext(s.rootTaskId,1,narrowed,clock.instant()));
            assertEquals(1,repairs.attachCorrectedPlan(s.rootTaskId,1,s.correctedPlan,clock.instant()));
            assertEquals(1,repairs.updateAttempt(s.rootTaskId,1,"SUBMITTING",null,clock.instant()));
            assertEquals(1,repairs.updateRoot(s.rootTaskId,"SUBMITTING",s.original.spentMicro(),s.original.attemptNo(),null,clock.instant()));
        });
        var context=json.readTree(repairs.contextForCorrectedPlan(s.correctedPlan));assertEquals(1_250_000,context.path("reviewUnitBudgetMicro").asLong());
        var attempt=repairs.byCorrectedPlan(s.correctedPlan).orElseThrow();assertEquals(s.rootTaskId,attempt.rootTaskId());assertEquals(1,attempt.attemptNo());assertEquals("SUBMITTING",attempt.state());assertEquals(context,json.readTree(attempt.contextJson()));
        var persisted=repairs.find(s.rootTaskId).orElseThrow();assertEquals("SUBMITTING",persisted.state());assertEquals(10_600_000,persisted.maxMicro());assertEquals(1_636_362,persisted.spentMicro());assertEquals(1,persisted.attemptNo());assertEquals(s.original.rootTaskId(),persisted.rootTaskId());assertEquals(s.original.modelsJson(),persisted.modelsJson());
        assertEquals(0,repairs.updateAttemptContext(s.rootTaskId,1,initial,clock.instant()));assertEquals(context,json.readTree(repairs.contextForCorrectedPlan(s.correctedPlan)));
    }
    @Test void aRollbackCannotExposeACorrectedPlanWithUncommittedOrLostBudget(){
        var s=sample();assertThrows(IllegalStateException.class,()->transaction().executeWithoutResult(status->{
            projects.lock(s.project).orElseThrow();repairs.lock(s.rootTaskId).orElseThrow();
            assertEquals(1,repairs.updateAttemptContext(s.rootTaskId,1,narrowed,clock.instant()));
            assertEquals(1,repairs.attachCorrectedPlan(s.rootTaskId,1,s.correctedPlan,clock.instant()));
            assertEquals(1,repairs.updateAttempt(s.rootTaskId,1,"SUBMITTING",null,clock.instant()));
            assertEquals(1,repairs.updateRoot(s.rootTaskId,"SUBMITTING",s.original.spentMicro(),s.original.attemptNo(),null,clock.instant()));
            throw new IllegalStateException("只回滚私库验收事务");
        }));
        var after=repairs.attempt(s.rootTaskId,1).orElseThrow();assertNull(after.correctedPlanId());assertEquals("PLANNING",after.state());assertEquals(json.readTree(initial),json.readTree(after.contextJson()));assertNull(repairs.contextForCorrectedPlan(s.correctedPlan));
        assertEquals(s.original,repairs.find(s.rootTaskId).orElseThrow());
    }
    @Test void submittingOrGeneratedAttemptsCannotChangeTheirFrozenReviewCeiling(){
        var submitting=sample();repairs.updateAttempt(submitting.rootTaskId,1,"SUBMITTING",null,clock.instant());assertEquals(0,repairs.updateAttemptContext(submitting.rootTaskId,1,narrowed,clock.instant()));
        var generated=sample();long child=task(generated.user,generated.project,"GENERATE","QUEUED");repairs.attachGeneration(generated.rootTaskId,1,child,clock.instant());assertEquals(0,repairs.updateAttemptContext(generated.rootTaskId,1,narrowed,clock.instant()));
        // A stale PLANNING label cannot bypass an already persisted child-task link.
        repairs.updateAttempt(generated.rootTaskId,1,"PLANNING",null,clock.instant());assertEquals(0,repairs.updateAttemptContext(generated.rootTaskId,1,narrowed,clock.instant()));
        assertEquals(json.readTree(initial),json.readTree(repairs.attempt(generated.rootTaskId,1).orElseThrow().contextJson()));assertEquals(generated.original,repairs.find(generated.rootTaskId).orElseThrow());
    }
    @Test void bindingAPlanAlreadyFreezesItsContextEvenBeforeTheStateLabelMoves(){
        var s=sample();assertEquals(1,repairs.attachCorrectedPlan(s.rootTaskId,1,s.correctedPlan,clock.instant()));assertEquals(0,repairs.updateAttemptContext(s.rootTaskId,1,narrowed,clock.instant()));
        assertEquals(json.readTree(initial),json.readTree(repairs.contextForCorrectedPlan(s.correctedPlan)));assertNull(repairs.contextForCorrectedPlan(plan(s.project,3)));
        assertEquals(s.original,repairs.find(s.rootTaskId).orElseThrow());
    }
}
