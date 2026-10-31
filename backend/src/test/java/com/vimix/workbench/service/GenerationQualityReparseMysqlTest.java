package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.vimix.agent.service.AgentUnitService;
import com.vimix.analysis.service.TranscriptService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.*;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.workbench.mapper.GenerationQualityMapper;
import com.vimix.workbench.mapper.GenerationInputMapper.InputRow;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.util.ReflectionTestUtils;

/** Real owned-row locks and JSON CAS; format repair must never perform another generation or financial action. */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GenerationQualityReparseMysqlTest extends ProjectConversationMysqlFixture {
    static final String OLD_ERROR="内容验收没有返回有效结构，结果保留待检查";
    GenerationQualityMapper quality;GenerationQualityService reviews;
    final BillingService billing=mock(BillingService.class);final AgentUnitService units=mock(AgentUnitService.class);
    final GenerationRunner runner=mock(GenerationRunner.class);final StorageService storage=mock(StorageService.class);
    final TranscriptService transcripts=mock(TranscriptService.class);final VideoQualityMedia media=mock(VideoQualityMedia.class);
    final ModelCatalogService models=mock(ModelCatalogService.class);final MediaTaskCompletionService completion=mock(MediaTaskCompletionService.class);
    final TaskCreationService creation=mock(TaskCreationService.class);
    @BeforeAll void reviewer(){
        quality=mapper(GenerationQualityMapper.class);reviews=new GenerationQualityService(quality,generationInputs,tasks,storage,transcripts,media,models,billing,creation,units,projects,completion,transaction(),mock(VimixProperties.class),json,clock);
        ReflectionTestUtils.setField(reviews,"runner",runner);
    }
    @AfterEach void noEffects(){verifyNoInteractions(billing,units,runner,storage,transcripts,media,models,completion,creation);}
    record Sample(long user,long project,long plan,long source,long step,long child,long auth,String raw){}
    String raw(String verdict,boolean framingFail){
        var checks=List.of(new VideoQualityReport.Check("ACTION",framingFail?"UNCERTAIN":"PASS","实际动作证据"),
            new VideoQualityReport.Check("CONTINUITY",framingFail?"UNCERTAIN":"PASS","上一镜与本镜运动证据"),
            new VideoQualityReport.Check("IDENTITY","PASS","与参考素材一致"),
            new VideoQualityReport.Check("FRAMING",framingFail?"FAIL":"PASS","实际头部留白检查"),
            new VideoQualityReport.Check("AUDIO","PASS","冻结最终音轨证据"),
            new VideoQualityReport.Check("LIP_SYNC","NOT_REQUIRED","没有画内对白"));
        return "我先检查真实动作和构图。\n"+json.writeValueAsString(new VideoQualityReport(verdict,"已完成本镜实际内容检查",checks));
    }
    Sample sample(String raw){
        long user=user(),project=project(user).id(),plan=plan(project,1),source=task(user,project,"GENERATE","PARTIAL"),child=task(user,project,"VIDEO_REVIEW","PARTIAL");
        jdbc.update("UPDATE business_task SET plan_version_id=?,error_code='VIDEO_QUALITY_BLOCKED',progress_done=1,progress_total=1 WHERE id=?",plan,source);
        var step=new GeneratedId();tasks.insertStep(step,source,1,"VIDEO",planService.detail(user,plan).shots().getFirst().id(),"model:11");
        tasks.updateStep(step.value(),"SUCCEEDED",null,null,null,clock.instant());
        generationInputs.insert(new InputRow(step.value(),"VIDEOS",11,"冻结视频输入",3000,1,null,null,null,"[]",clock.instant(),null,"DIRECT","9:16"));
        String key=key();jdbc.update("INSERT INTO billing_authorization(user_id,idempotency_key,purpose,project_id,plan_version_id,model_config_id,price_version_id,max_micro,status,settled_text_micro,created_at,updated_at) VALUES(?,?,'VIDEO_REVIEW',?,?,9,4,2000000,'SETTLED',36000,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",user,key,project,plan);
        long auth=jdbc.queryForObject("SELECT id FROM billing_authorization WHERE user_id=? AND idempotency_key=?",Long.class,user,key);
        jdbc.update("UPDATE business_task SET plan_version_id=?,authorization_id=?,model_config_id=9,price_version_id=4,progress_done=1,progress_total=1 WHERE id=?",plan,auth,child);
        jdbc.update("INSERT INTO credit_account(user_id,balance_micro,reserved_micro,version,updated_at) VALUES(?,9964000,0,3,UTC_TIMESTAMP(3))",user);
        jdbc.update("INSERT INTO credit_ledger(event_key,user_id,entry_type,amount_micro,balance_after_micro,available_after_micro,authorization_id,operator,note,created_at) VALUES(?,?,'SETTLE',-36000,9964000,9964000,?,'SYSTEM','已完成真实格式校验的原账目',UTC_TIMESTAMP(3))",key(),user,auth);
        jdbc.update("INSERT INTO usage_call(authorization_id,business_request_id,model_code,protocol,mapping_version,price_version_id,uncached_input_tokens,output_tokens,exact_points,integrity,created_at) VALUES(?,?,'model9','openai-completions','sdk-billing-v1',4,1000,1000,.036,'COMPLETE',UTC_TIMESTAMP(3))",auth,key());
        var old=new LinkedHashMap<String,Object>();old.put("verdict","NEEDS_REVIEW");old.put("summary",OLD_ERROR);old.put("checks",VideoQualityReport.uncertain(OLD_ERROR).checks());old.put("rawModelResponse",raw);
        quality.insert(new GenerationQualityMapper.Row(step.value(),source,user,auth,9,"{}",child,"NEEDS_REVIEW",json.writeValueAsString(old),clock.instant(),clock.instant()));
        return new Sample(user,project,plan,source,step.value(),child,auth,raw);
    }
    Map<String,Object> unaffected(Sample s){
        var all=new LinkedHashMap<String,Object>();all.put("tasks",jdbc.queryForList("SELECT * FROM business_task WHERE project_id=? ORDER BY id",s.project));
        all.put("steps",jdbc.queryForList("SELECT * FROM task_step WHERE task_id IN (?,?) ORDER BY id",s.source,s.child));
        all.put("auth",jdbc.queryForList("SELECT * FROM billing_authorization WHERE id=?",s.auth));
        all.put("usage",jdbc.queryForList("SELECT * FROM usage_call WHERE authorization_id=? ORDER BY id",s.auth));
        all.put("ledger",jdbc.queryForList("SELECT * FROM credit_ledger WHERE user_id=? ORDER BY id",s.user));
        all.put("account",jdbc.queryForList("SELECT * FROM credit_account WHERE user_id=?",s.user));
        all.put("sdk",jdbc.queryForList("SELECT * FROM sdk_billing_call WHERE authorization_id=? ORDER BY charge_id",s.auth));
        return all;
    }
    void metadata(Sample s,String field,Object value){
        var stored=(tools.jackson.databind.node.ObjectNode)json.readTree(quality.find(s.step).orElseThrow().reportJson());stored.set(field,json.valueToTree(value));
        jdbc.update("UPDATE generation_quality_review SET report_json=CAST(? AS JSON) WHERE step_id=?",json.writeValueAsString(stored),s.step);
    }
    @Test void actual136PresentationShapeBecomesReworkWithRawAndAuditRetainedAndNoOtherEffects(){
        var s=sample(raw("REWORK",true));var before=unaffected(s);
        var first=reviews.reparseStored(s.user,s.source,s.step);assertTrue(first.changed());assertEquals("NEEDS_REVIEW",first.previousState());assertEquals("REWORK",first.state());assertEquals(6,first.report().checks().size());
        assertEquals(2,first.report().checks().stream().filter(c->"UNCERTAIN".equals(c.result())).count());assertTrue(first.report().checks().stream().anyMatch(c->"FRAMING".equals(c.name())&&"FAIL".equals(c.result())));
        var saved=quality.find(s.step).orElseThrow();var data=json.readTree(saved.reportJson());assertEquals(s.raw,data.path("rawModelResponse").asString());assertEquals(OLD_ERROR,data.path("previousParse").path("summary").asString());assertEquals(2,data.path("parserVersion").asInt());assertFalse(data.path("parseFailure").asBoolean());assertFalse(data.path("rawModelResponseTruncated").asBoolean());assertEquals(com.vimix.common.auth.Tokens.sha256(s.raw),data.path("rawModelResponseSha256").asString());
        var second=reviews.reparseStored(s.user,s.source,s.step);assertFalse(second.changed());assertEquals("REWORK",second.state());assertEquals(first.report(),second.report());assertEquals(saved,quality.find(s.step).orElseThrow());assertEquals(before,unaffected(s));
    }
    @Test void aValidOriginalPassCanBeInterpretedButStillCannotResumeTasksOrTouchMoney(){
        var s=sample(raw("PASS",false));var before=unaffected(s);var result=reviews.reparseStored(s.user,s.source,s.step);
        assertTrue(result.changed());assertEquals("PASS",result.state());assertEquals("PARTIAL",tasks.find(s.source).orElseThrow().status());assertEquals("PARTIAL",tasks.find(s.child).orElseThrow().status());assertEquals(before,unaffected(s));
    }
    @Test void anotherOwnerOrIncorrectChildCrossLinksCannotReparseTheSavedReport(){
        var s=sample(raw("REWORK",true));var before=quality.find(s.step).orElseThrow();
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->reviews.reparseStored(user(),s.source,s.step)).code());
        assertEquals(ErrorCode.NOT_FOUND,assertThrows(BusinessException.class,()->reviews.reparseStored(s.user,s.child,s.step)).code());
        jdbc.update("UPDATE business_task SET model_config_id=10 WHERE id=?",s.child);assertThrows(BusinessException.class,()->reviews.reparseStored(s.user,s.source,s.step));
        assertEquals(before,quality.find(s.step).orElseThrow());
    }
    @Test void truncatedOrHashMismatchedEvidenceIsNeverReinterpreted(){
        var truncated=sample(raw("PASS",false));metadata(truncated,"rawModelResponseTruncated",true);var first=quality.find(truncated.step).orElseThrow();
        assertThrows(BusinessException.class,()->reviews.reparseStored(truncated.user,truncated.source,truncated.step));assertEquals(first,quality.find(truncated.step).orElseThrow());
        var wrong=sample(raw("PASS",false));metadata(wrong,"rawModelResponseSha256","a".repeat(64));var second=quality.find(wrong.step).orElseThrow();
        assertThrows(BusinessException.class,()->reviews.reparseStored(wrong.user,wrong.source,wrong.step));assertEquals(second,quality.find(wrong.step).orElseThrow());
    }
    @Test void validExistingJudgmentsAndAcceptedResultsCannotUseFormatRepairAsAcceptance(){
        for(String state:List.of("REWORK","PASS","ACCEPTED")){
            var s=sample(raw("PASS",false));jdbc.update("UPDATE generation_quality_review SET state=? WHERE step_id=?",state,s.step);var before=quality.find(s.step).orElseThrow();
            assertThrows(BusinessException.class,()->reviews.reparseStored(s.user,s.source,s.step));assertEquals(before,quality.find(s.step).orElseThrow());
        }
        var effective=sample(raw("PASS",false));metadata(effective,"summary","已有实际验收结论");metadata(effective,"parseFailure",false);var before=quality.find(effective.step).orElseThrow();assertThrows(BusinessException.class,()->reviews.reparseStored(effective.user,effective.source,effective.step));assertEquals(before,quality.find(effective.step).orElseThrow());
    }
    @Test void unknownOrUnfinishedSourceAndReviewTasksAndMissingInputsAreHardBlocks(){
        var source=sample(raw("PASS",false));tasks.updateStatus(source.source,"UNKNOWN",null,null,clock.instant());assertThrows(BusinessException.class,()->reviews.reparseStored(source.user,source.source,source.step));
        var child=sample(raw("PASS",false));tasks.updateStatus(child.child,"UNKNOWN",null,null,clock.instant());assertThrows(BusinessException.class,()->reviews.reparseStored(child.user,child.source,child.step));
        var step=sample(raw("PASS",false));tasks.updateStep(step.step,"UNKNOWN",null,null,null,clock.instant());assertThrows(BusinessException.class,()->reviews.reparseStored(step.user,step.source,step.step));
        var missing=sample(raw("PASS",false));jdbc.update("DELETE FROM task_media_input WHERE step_id=?",missing.step);assertThrows(BusinessException.class,()->reviews.reparseStored(missing.user,missing.source,missing.step));
    }
    @Test void incompleteReportCannotBeWrittenBackAsACompleteReview(){
        var s=sample("{\"verdict\":\"PASS\",\"summary\":\"缺项\",\"checks\":[{\"name\":\"ACTION\",\"result\":\"PASS\",\"detail\":\"只有一项\"}]}");var before=quality.find(s.step).orElseThrow();var financial=unaffected(s);
        var result=reviews.reparseStored(s.user,s.source,s.step);assertFalse(result.changed());assertEquals("NEEDS_REVIEW",result.state());assertEquals(before,quality.find(s.step).orElseThrow());assertEquals(financial,unaffected(s));
    }
    @Test void realJsonCasRejectsWrongOwnerStaleOriginalAndNonReviewStates(){
        var s=sample(raw("REWORK",true));var old=quality.find(s.step).orElseThrow();String replacement=json.writeValueAsString(VideoQualityReport.uncertain("新解析"));
        transaction().executeWithoutResult(status->{assertTrue(quality.lockOwned(s.user,s.source,s.step).isPresent());assertTrue(quality.lockOwned(user(),s.source,s.step).isEmpty());
            assertEquals(0,quality.reparse(s.user,s.source,s.step,"{}","REWORK",replacement,clock.instant()));
            assertEquals(0,quality.reparse(s.user+100,s.source,s.step,old.reportJson(),"REWORK",replacement,clock.instant()));});
        assertEquals(old,quality.find(s.step).orElseThrow());jdbc.update("UPDATE generation_quality_review SET state='ACCEPTED' WHERE step_id=?",s.step);
        assertEquals(0,quality.reparse(s.user,s.source,s.step,old.reportJson(),"REWORK",replacement,clock.instant()));assertEquals("ACCEPTED",quality.find(s.step).orElseThrow().state());
    }
}
