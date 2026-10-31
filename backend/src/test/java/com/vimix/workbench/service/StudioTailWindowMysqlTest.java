package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.mapper.CreationStudioTailFrameMapper;
import com.vimix.workbench.mapper.GenerationLateRecoveryMapper;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import java.nio.file.*;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StudioTailWindowMysqlTest extends ProjectConversationMysqlFixture {
    @BeforeAll void windowSchema()throws Exception {
        Path root=Files.isDirectory(Path.of("database"))?Path.of("database"):Path.of("..","database");
        try(var connection=jdbc.getDataSource().getConnection();var reader=Files.newBufferedReader(root.resolve("upgrade/050_studio_tail_frame_window.sql"))) {
            var runner=new ScriptRunner(connection);runner.setLogWriter(null);runner.setStopOnError(true);runner.runScript(reader);
        }
    }
    @Test void actualFrozenSourceWindowIsOwnedAndOldUnstampedCacheCannotBeReused() {
        long user=user(),project=project(user).id(),task=task(user,project,"GENERATE","SUCCEEDED");var now=clock.instant();
        var step=new GeneratedId();tasks.insertStep(step,task,1,"VIDEO",null,"test");tasks.updateStep(step.value(),"SUCCEEDED",null,null,null,now);
        generationInputs.insert(new InputRow(step.value(),"VIDEOS",99,"冻结可见前两秒",2000,1,null,null,null,"[]",now));
        var candidate=new GeneratedId();tasks.insertCandidate(candidate,new CandidateRow(0,user,project,task,step.value(),1,"VIDEO","原视频",null,null,"AVAILABLE",false,false,now,now.plusSeconds(3600)));
        jdbc.update("INSERT INTO asset(user_id,asset_type,name,source,created_at,updated_at) VALUES(?,'IMAGE','旧EOF尾帧','UPLOAD',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",user);
        long asset=jdbc.queryForObject("SELECT MAX(id) FROM asset WHERE user_id=?",Long.class,user);
        jdbc.update("INSERT INTO project_studio_tail_frame(user_id,project_id,candidate_id,aspect_ratio,asset_id,created_at,updated_at) VALUES(?,?,?,'9:16',?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",user,project,candidate.value(),asset);
        var windows=mapper(CreationStudioTailFrameMapper.class);
        assertEquals(2000,windows.visibleDuration(user,project,candidate.value()).orElseThrow());
        assertTrue(windows.visibleDuration(user+1,project,candidate.value()).isEmpty());
        assertTrue(windows.visibleDuration(user,project+1,candidate.value()).isEmpty());
        assertTrue(windows.cachedAsset(user,project,candidate.value(),"9:16",2000).isEmpty());
        assertTrue(windows.cache(user,project,candidate.value(),"9:16",2000,asset,now)>0);
        assertEquals(asset,windows.cachedAsset(user,project,candidate.value(),"9:16",2000).orElseThrow());
        assertTrue(windows.cachedAsset(user,project,candidate.value(),"9:16",4000).isEmpty());
        assertTrue(windows.cachedAsset(user+1,project,candidate.value(),"9:16",2000).isEmpty());
    }
    @Test void recoveredPreviousClipUsesItsOriginalFrozenWindowOnlyWithExactCompletedReceipt() {
        long user=user(),project=project(user).id(),task=task(user,project,"GENERATE","PARTIAL");var now=clock.instant();
        var step=new GeneratedId();tasks.insertStep(step,task,1,"VIDEO",null,"test");
        tasks.updateStep(step.value(),"FAILED","original-provider-id","MEDIA_RECONCILIATION_EXPIRED","原超时记录不重新打开",now);
        generationInputs.insert(new InputRow(step.value(),"VIDEOS",99,"冻结前两秒",2000,1,null,null,null,"[]",now));
        var candidate=new GeneratedId();tasks.insertCandidate(candidate,new CandidateRow(0,user,project,task,step.value(),1,"VIDEO","找回视频",null,null,"AVAILABLE",false,false,now,now.plusSeconds(3600)));
        var windows=mapper(CreationStudioTailFrameMapper.class);var receipts=mapper(GenerationLateRecoveryMapper.class);
        assertTrue(windows.visibleDuration(user,project,candidate.value()).isEmpty());
        receipts.claim(user,task,step.value(),"tail-recovery-claim",now.plusSeconds(600),now);
        assertTrue(windows.visibleDuration(user,project,candidate.value()).isEmpty(),"An in-flight recovery is not a delivered clip");
        receipts.finish(step.value(),"tail-recovery-claim","RECOVERED",candidate.value(),now,now,"找回原视频");
        assertEquals(2000,windows.visibleDuration(user,project,candidate.value()).orElseThrow());
        assertEquals("FAILED",tasks.steps(task).getFirst().status());assertTrue(windows.visibleDuration(user+1,project,candidate.value()).isEmpty());
        for(String mutation:java.util.List.of("state='CHECKING'","retrieved_at=NULL","user_id=user_id+100000","task_id=task_id+100000","candidate_id=candidate_id+100000")){
            jdbc.update("UPDATE generation_late_recovery SET "+mutation+" WHERE step_id=?",step.value());
            assertTrue(windows.visibleDuration(user,project,candidate.value()).isEmpty(),mutation);
            jdbc.update("UPDATE generation_late_recovery SET state='RECOVERED',retrieved_at=UTC_TIMESTAMP(3),user_id=?,task_id=?,candidate_id=? WHERE step_id=?",user,task,candidate.value(),step.value());
        }
        jdbc.update("UPDATE task_step SET error_code='PROVIDER_FAILED' WHERE id=?",step.value());
        assertTrue(windows.visibleDuration(user,project,candidate.value()).isEmpty(),"Unrelated failures cannot impersonate a recovered timeout");
    }
}
