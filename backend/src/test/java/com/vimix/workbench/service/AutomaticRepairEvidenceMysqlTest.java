package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import com.vimix.analysis.service.AnalysisEvidence;
import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.mapper.AutomaticVideoRepairMapper;
import com.vimix.workbench.mapper.AutomaticVideoRepairMapper.*;
import java.nio.file.*;
import java.util.*;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Proves the actual persisted evidence used by bounded rework; no production database or provider requests. */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AutomaticRepairEvidenceMysqlTest extends ProjectConversationMysqlFixture {
    AutomaticVideoRepairMapper repairs;
    @BeforeAll void repairSchema()throws Exception {
        Path root=Files.isDirectory(Path.of("database"))?Path.of("database"):Path.of("..","database");
        for(String migration:List.of("015_agent_transcription_evidence.sql","051_automatic_video_repair.sql"))
            try(var c=jdbc.getDataSource().getConnection();var reader=Files.newBufferedReader(root.resolve("upgrade/"+migration))){
                var runner=new ScriptRunner(c);runner.setLogWriter(null);runner.setStopOnError(true);runner.runScript(reader);
            }
        repairs=mapper(AutomaticVideoRepairMapper.class);
    }
    record Chain(long user,long project,long plan,long task){}
    Chain chain(){long user=user(),project=project(user).id(),plan=plan(project,1),task=task(user,project,"GENERATE","PARTIAL");
        jdbc.update("UPDATE business_task SET plan_version_id=?,error_code='VIDEO_QUALITY_BLOCKED' WHERE id=?",plan,task);
        return new Chain(user,project,plan,task);
    }
    long authorization(Chain c,long cap,long settled,String purpose){
        String key=key();jdbc.update("INSERT INTO billing_authorization(user_id,idempotency_key,purpose,project_id,plan_version_id,model_config_id,price_version_id,max_micro,media_units,media_unit_price_micro,status,settled_text_micro,settled_media_micro,created_at,updated_at) VALUES(?,?,?,?,?,9,4,?,0,0,?,?,0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
            c.user,key,purpose,c.project,c.plan,cap,settled==0?"RELEASED":"SETTLED",settled);
        return jdbc.queryForObject("SELECT id FROM billing_authorization WHERE user_id=? AND idempotency_key=?",Long.class,c.user,key);
    }
    void review(Chain c,long generation,long auth,int number){
        var step=new GeneratedId();tasks.insertStep(step,generation,number,"VIDEO",null,"model:11");
        jdbc.update("INSERT INTO generation_quality_review(step_id,task_id,user_id,authorization_id,model_id,policy_json,state,created_at,updated_at) VALUES(?,?,?,?,9,'{}','CANCELLED',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",step.value(),generation,c.user,auth);
    }
    Root register(Chain c,long max){var now=clock.instant();var root=new Root(c.task,c.user,c.project,c.plan,"SMART",max,0,"WATCHING","canvas","a".repeat(64),"{}",9,4,"high",0,null,now,now);repairs.insert(root);return root;}
    @Test void originalCapIncludesEveryReviewAuthorizationButNeverCountsOneAuthorizationTwice(){
        var c=chain();long image=authorization(c,400_000,200_000,"GENERATION"),video=authorization(c,8_400_000,1_400_000,"GENERATION"),quality=authorization(c,2_000_000,32_386,"VIDEO_REVIEW");
        tasks.insertTaskAuthorization(c.task,"IMAGE",image);tasks.insertTaskAuthorization(c.task,"VIDEO",video);
        review(c,c.task,quality,1);review(c,c.task,quality,2);
        var auths=repairs.sourceAuthorizations(c.task);assertEquals(3,auths.size());assertEquals(10_800_000,auths.stream().mapToLong(a->a.maxMicro()).sum());
        assertEquals(1_632_386,auths.stream().mapToLong(a->a.settledMicro()).sum());
    }
    @Test void chainSpendIncludesNewPlanMediaAndReviewButNewCapsDoNotExpandOriginalMaximum(){
        var c=chain();long original=authorization(c,20_800_000,1_632_386,"GENERATION");tasks.insertTaskAuthorization(c.task,"VIDEO",original);register(c,20_800_000);
        long planTask=task(c.user,c.project,"CHAT","SUCCEEDED"),generation=task(c.user,c.project,"GENERATE","PARTIAL");
        long planAuth=authorization(c,2_000_000,90_000,"CHAT"),mediaAuth=authorization(c,4_600_000,4_600_000,"GENERATION"),reviewAuth=authorization(c,6_000_000,110_000,"VIDEO_REVIEW");
        jdbc.update("UPDATE business_task SET authorization_id=? WHERE id=?",planAuth,planTask);tasks.insertTaskAuthorization(generation,"VIDEO",mediaAuth);review(c,generation,reviewAuth,1);review(c,generation,reviewAuth,2);
        var now=clock.instant();repairs.insertAttempt(new Attempt(c.task,1,"GENERATING",planTask,c.plan,generation,null,"{}",null,now,now));
        var auths=repairs.chainAuthorizations(c.task);assertEquals(4,auths.size());assertEquals(6_432_386,auths.stream().mapToLong(a->a.settledMicro()).sum());
        assertEquals(20_800_000,repairs.find(c.task).orElseThrow().maxMicro());assertTrue(auths.stream().mapToLong(a->a.maxMicro()).sum()>repairs.find(c.task).orElseThrow().maxMicro());
    }
    @Test void closedStatusDoesNotHideUnknownSdkOrIncompleteUsageOrUnknownMedia(){
        var c=chain();long auth=authorization(c,2_000_000,0,"VIDEO_REVIEW");assertEquals(0,repairs.unsafeSdk(auth));assertEquals(0,repairs.unsafeUsage(auth));assertEquals(0,repairs.unsafeMedia(auth));
        jdbc.update("INSERT INTO sdk_billing_call(charge_id,unit_id,authorization_id,user_id,account,purpose,project_id,session_id,run_id,route_id,kind,model,adapter,reserved_micros,reserved_point_micro,context_window,max_output_tokens,status,charge_json,created_at,updated_at) VALUES(?, 'test-unit',?,?,'account','VIDEO_REVIEW',?,'session','run','route','TEXT','model','adapter',1,1,1000,100,'UNKNOWN','{}',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",key(),auth,c.user,Long.toString(c.project));
        jdbc.update("INSERT INTO usage_call(authorization_id,business_request_id,model_code,protocol,mapping_version,price_version_id,integrity,created_at) VALUES(?,?,'model','adapter','sdk-billing-v1',4,'MISSING',UTC_TIMESTAMP(3))",auth,key());
        jdbc.update("INSERT INTO media_delivery_unit(authorization_id,unit_key,model_code,unit_price_micro,status,created_at,updated_at) VALUES(?,?,'model',1,'UNKNOWN',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",auth,key());
        assertEquals(1,repairs.unsafeSdk(auth));assertEquals(1,repairs.unsafeUsage(auth));assertEquals(1,repairs.unsafeMedia(auth));
    }
    @Test void physicalCutsComeFromServerUnitEvidenceRatherThanSemanticReportOrPlanRows(){
        var c=chain();long analysis=task(c.user,c.project,"ANALYSIS","SUCCEEDED");String unit=key();
        String evidence="{\"visualEvidence\":{\"shots\":[{\"startSec\":0,\"endSec\":8.03},{\"startSec\":8.03,\"endSec\":11.6}]}}";
        jdbc.update("INSERT INTO agent_unit(unit_id,user_id,task_id,project_id,purpose,token_hash,status,created_at,transcription_json) VALUES(?,?,?,?,'ANALYSIS',?,'SUCCEEDED',UTC_TIMESTAMP(3),CAST(? AS JSON))",unit,c.user,analysis,c.project,"a".repeat(64),evidence);
        var cuts=AnalysisEvidence.shots(json,repairs.analysisEvidence(c.user,analysis));assertEquals(2,cuts.size());assertEquals(8.03,cuts.getFirst().endSec());assertEquals(11.6,cuts.getLast().endSec());
        assertNull(repairs.analysisEvidence(user(),analysis));
        int jobs=cuts.stream().mapToInt(cut->(int)Math.ceil((cut.endSec()-cut.startSec())/6)).sum();assertEquals(3,jobs);
    }
    @Test void databaseCannotPersistMoreThanTwoRepairAttempts(){
        var c=chain();register(c,20_800_000);var now=clock.instant();
        for(int attempt=1;attempt<=2;attempt++)repairs.insertAttempt(new Attempt(c.task,attempt,"STOPPED",null,null,null,null,"{}",null,now,now));
        assertThrows(RuntimeException.class,()->repairs.insertAttempt(new Attempt(c.task,3,"PLANNING",null,null,null,null,"{}",null,now,now)));
        assertThrows(RuntimeException.class,()->repairs.updateRoot(c.task,"PLANNING",0,3,null,now));assertEquals(0,repairs.find(c.task).orElseThrow().attemptNo());
    }
    @Test void realAudioSnapshotContainsFadesAndDeterministicTimelineOrder(){
        var c=chain();jdbc.update("INSERT INTO project_audio_settings(project_id,revision,original_volume,updated_at) VALUES(?,2,.4,UTC_TIMESTAMP(3))",c.project);
        for(var entry:List.of(Map.entry("a-later",2),Map.entry("z-first",1)))jdbc.update("INSERT INTO project_audio_track(project_id,track_id,kind,object_id,label,source_start_ms,source_end_ms,project_start_ms,project_end_ms,volume,loop_audio,fade_in_ms,fade_out_ms,muted,subtitles,sort_no) VALUES(?,?,'MUSIC',999,'音轨',0,1000,0,1000,.5,0,120,240,0,0,?)",c.project,entry.getKey(),entry.getValue());
        String before=repairs.audioState(c.project);var snapshot=json.readTree(before);assertEquals(.4,snapshot.path("settings").path("volume").asDouble());assertEquals(2,snapshot.path("settings").path("revision").asInt());
        var tracks=snapshot.path("tracks");assertEquals(2,tracks.size());assertEquals("z-first",tracks.get(0).path("id").asString());assertEquals(120,tracks.get(0).path("fadeIn").asInt());assertEquals(240,tracks.get(0).path("fadeOut").asInt());assertEquals(1,tracks.get(0).path("sort").asInt());
        assertEquals(before,repairs.audioState(c.project));jdbc.update("UPDATE project_audio_track SET fade_in_ms=121 WHERE project_id=? AND track_id='z-first'",c.project);assertNotEquals(before,repairs.audioState(c.project));
    }
    @Test void latestUserInputIgnoresAiProgressAndOtherProjectsButCapturesNewUserAttachments(){
        var c=chain();assertNull(repairs.latestUserInput(c.project));var first=new GeneratedId();
        projects.insertMessage(first,c.project,"USER","TEXT","按这些替换生成","{\"assetIds\":[41,42]}","user-first","DONE",clock.instant());
        String before=repairs.latestUserInput(c.project);assertEquals(first.value(),json.readTree(before).path("id").asLong());assertEquals("按这些替换生成",json.readTree(before).path("content").asString());
        message(c.project,"TEXT","AI正在修复方案","{}");message(c.project,"TASK","模型处理中","{}");
        long other=project(c.user).id();projects.insertMessage(new GeneratedId(),other,"USER","TEXT","其他项目消息","{}","other-project","DONE",clock.instant());assertEquals(before,repairs.latestUserInput(c.project));
        projects.insertMessage(new GeneratedId(),c.project,"USER","TEXT","换一张图","{\"assetIds\":[43]}","user-second","DONE",clock.instant());assertNotEquals(before,repairs.latestUserInput(c.project));assertEquals(43,json.readTree(repairs.latestUserInput(c.project)).path("payload").path("assetIds").get(0).asInt());
    }
}
