package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.asset.mapper.StorageMapper;
import com.vimix.asset.model.StorageRows.*;
import com.vimix.asset.service.StorageService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.auth.Tokens;
import com.vimix.common.web.*;
import com.vimix.workbench.mapper.StudioCompositionMapper;
import com.vimix.workbench.mapper.ProjectImportEvidenceMapper;
import com.vimix.workbench.model.WorkbenchRows.*;
import java.nio.file.*;
import java.util.*;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Full import SQL/transaction/ownership contract; no business database, provider or new execution records. */
@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectRecordImportMysqlTest extends ProjectConversationMysqlFixture {
    ProjectRecordImportService imports;
    ProjectRecordImportService core;
    ProjectImportMediaCopier media;
    StorageService storage;
    AdminAuthService audit;
    final AdminPrincipal admin=new AdminPrincipal(9,"本机导入测试管理员",Set.of("users"));
    @BeforeAll void schema()throws Exception {
        Path root=Files.isDirectory(Path.of("database"))?Path.of("database"):Path.of("..","database");
        for(String file:List.of("015_agent_transcription_evidence.sql","047_project_outline.sql","048_studio_exact_composition.sql",
                "049_generation_method_capacity.sql","051_automatic_video_repair.sql","052_generation_source_audio.sql","053_project_record_import.sql"))
            try(var c=jdbc.getDataSource().getConnection();var reader=Files.newBufferedReader(root.resolve("upgrade/"+file))){var runner=new ScriptRunner(c);runner.setLogWriter(null);runner.setStopOnError(true);runner.runScript(reader);}
    }
    @BeforeEach void importer() {
        media=mock(ProjectImportMediaCopier.class);storage=mock(StorageService.class);audit=mock(AdminAuthService.class);
        var objects=mapper(StorageMapper.class);
        when(storage.object(anyLong())).thenAnswer(i->objects.find(i.getArgument(0,Long.class)).orElseThrow(BusinessException::notFound));
        when(storage.exists(any())).thenReturn(true);
        when(storage.signedUrl(any(Long.class))).thenAnswer(i->"owned-file:"+i.getArgument(0));
        when(media.copy(anyLong(),anyLong(),anyLong(),any())).thenAnswer(i->{
            long owner=i.getArgument(0),target=i.getArgument(1),id=i.getArgument(2);Scope scope=i.getArgument(3);
            var source=objects.find(id).orElseThrow(BusinessException::notFound);if(source.ownerUserId()!=owner)throw BusinessException.notFound();
            var existing=objects.findByHash(target,scope.name(),source.sha256());if(existing.isPresent())return existing.get();
            var key=new GeneratedId();objects.insert(key,new ObjectRow(0,target,scope.name(),source.sha256(),source.sizeBytes(),source.mimeType(),
                    scope.name().toLowerCase()+"/"+target+"/"+source.sha256()+".png",source.width(),source.height(),source.durationMs(),clock.instant()),clock.instant());return objects.find(key.value()).orElseThrow();
        });
        core=new ProjectRecordImportService(jdbc,media,storage,audit,json,clock,mapper(StudioCompositionMapper.class),mock(StudioVideoBindingService.class));
        var factory=new org.springframework.aop.framework.ProxyFactory(core);factory.setProxyTargetClass(true);
        factory.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(manager,
                new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource(false)));
        imports=(ProjectRecordImportService)factory.getProxy();
    }
    record Sample(long owner,long target,long project,long reference,long analysis,long plan,List<Long> assets,long analysisTask,long failedTask,long auth) { }
    long object(long owner,String scope,String mime) {
        String hash=Tokens.sha256(key());jdbc.update("INSERT INTO storage_object(owner_user_id,scope,sha256,size_bytes,mime_type,storage_key,width,height,duration_ms,created_at) VALUES(?,?,?,100,?,?,720,1280,12000,UTC_TIMESTAMP(3))",
                owner,scope,hash,mime,scope.toLowerCase()+"/"+owner+"/"+hash+".png");
        return jdbc.queryForObject("SELECT id FROM storage_object WHERE owner_user_id=? AND sha256=?",Long.class,owner,hash);
    }
    long asset(long owner,long object) {
        jdbc.update("INSERT INTO asset(user_id,asset_type,name,object_id,source,created_at,updated_at) VALUES(?,'IMAGE','用户已替换素材',?,'UPLOAD',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",owner,object);
        return jdbc.queryForObject("SELECT id FROM asset WHERE user_id=? AND object_id=?",Long.class,owner,object);
    }
    Sample sample() {
        long owner=user(),target=user(),project=project(owner).id(),video=object(owner,"REFERENCE","video/mp4"),cover=object(owner,"REFERENCE","image/png");
        String source=key();jdbc.update("INSERT INTO reference_video(user_id,platform,source_video_id,title,share_url,cover_object_id,media_object_id,media_status,duration_ms,analysis_status,is_dev,created_at) VALUES(?,'test',?,'原参考','https://fixture.invalid',?,?,'FETCHED',12000,'DONE',0,UTC_TIMESTAMP(3))",owner,source,cover,video);
        long reference=jdbc.queryForObject("SELECT id FROM reference_video WHERE user_id=? AND source_video_id=?",Long.class,owner,source);
        jdbc.update("UPDATE project SET mode='REFERENCE',replace_mode='BOTH',reference_video_id=? WHERE id=?",reference,project);
        long analysisTask=task(owner,project,"ANALYSIS","SUCCEEDED");jdbc.update("UPDATE business_task SET reference_video_id=? WHERE id=?",reference,analysisTask);
        jdbc.update("INSERT INTO video_analysis(reference_video_id,user_id,version_no,status,summary,report_json,task_id,is_dev,created_at) VALUES(?,?,1,'PARTIAL','原始分析，保持实际状态','{\"shots\":[],\"uncertainties\":[\"未声称完整\"]}',?,0,UTC_TIMESTAMP(3))",reference,owner,analysisTask);
        long analysis=jdbc.queryForObject("SELECT id FROM video_analysis WHERE reference_video_id=?",Long.class,reference);
        jdbc.update("INSERT INTO agent_unit(unit_id,user_id,task_id,project_id,purpose,token_hash,status,reference_video_id,saved_analysis_id,transcription_json,created_at,finished_at) VALUES(?,?,?,?,'ANALYSIS',?,'COMPLETED',?,?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                key(),owner,analysisTask,project,"a".repeat(64),reference,analysis,"{\"mediaEvidence\":{\"sourceObjectId\":"+video+",\"durationSec\":12,\"cuts\":[{\"startSec\":0,\"endSec\":12}]}}");
        var assets=List.of(asset(owner,object(owner,"PERSISTENT","image/png")),asset(owner,object(owner,"PERSISTENT","image/png")));
        // An unrelated same-owner asset is not part of the project closure.
        asset(owner,object(owner,"PERSISTENT","image/png"));
        var planKey=new GeneratedId();plans.insert(planKey,new PlanRow(0,project,1,"CONFIRMED","完整三镜","主题","原剧本","保留原声","关闭字幕","保持动作","替换人物场景","AGENT",false,clock.instant(),clock.instant()),clock.instant());
        long plan=planKey.value();jdbc.update("UPDATE plan_version SET output_kind='VIDEO',aspect_ratio='9:16' WHERE id=?",plan);
        for(int n=1;n<=3;n++){var shot=new GeneratedId();plans.insertShot(shot,new ShotRow(0,plan,n,4000,"第"+n+"镜动作","","","保留原声","IMAGE_TO_VIDEO","原始动作提示","0-4",true));for(long a:assets)plans.insertShotAsset(shot.value(),a,"INPUT");}
        jdbc.update("INSERT INTO project_element_binding(project_id,element_id,analysis_id,element_type,action,asset_id,updated_at) VALUES(?,'P1',?,'CHARACTER','REPLACE',?,UTC_TIMESTAMP(3)),(?,'S1',?,'SCENE','REPLACE',?,UTC_TIMESTAMP(3))",project,analysis,assets.get(0),project,analysis,assets.get(1));
        long failed=task(owner,project,"CHAT","FAILED");String k=key();
        jdbc.update("INSERT INTO billing_authorization(user_id,idempotency_key,purpose,project_id,plan_version_id,model_config_id,price_version_id,max_micro,media_units,media_unit_price_micro,status,settled_text_micro,settled_media_micro,created_at,updated_at) VALUES(?,?,'CHAT',?,?,9,4,2000000,0,0,'RECONCILING',0,0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",owner,k,project,plan);
        long auth=jdbc.queryForObject("SELECT id FROM billing_authorization WHERE user_id=? AND idempotency_key=?",Long.class,owner,k);
        jdbc.update("UPDATE business_task SET authorization_id=?,error_code='PLAN_NOT_SAVED',error_message='上游结果未知，原记录保留' WHERE id=?",auth,failed);
        jdbc.update("INSERT INTO sdk_billing_call(charge_id,unit_id,authorization_id,user_id,account,purpose,project_id,session_id,run_id,route_id,kind,model,adapter,reserved_micros,reserved_point_micro,context_window,max_output_tokens,status,charge_json,created_at,updated_at) VALUES(?,?,?,?,'original-account','CHAT',?,'session','run','route','TEXT','model9','sdk',1,1,262144,32768,'UNKNOWN','{\"originalUnknown\":true}',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",key(),key(),auth,owner,Long.toString(project));
        message(project,"PLAN","原方案",json.writeValueAsString(Map.of("planVersionId",plan)));
        message(project,"TASK","原失败任务",json.writeValueAsString(Map.of("taskId",failed)));
        return new Sample(owner,target,project,reference,analysis,plan,assets,analysisTask,failed,auth);
    }
    ProjectRecordImportService.Request request(Sample s,String key){return new ProjectRecordImportService.Request(s.owner,s.target,List.of(s.project),key,"用户明确导入可编辑项目");}
    Map<String,Object> immutable(Sample s) {
        return Map.of("tasks",jdbc.queryForList("SELECT * FROM business_task WHERE user_id=? ORDER BY id",s.owner),"steps",jdbc.queryForList("SELECT * FROM task_step ORDER BY id"),
                "sdk",jdbc.queryForList("SELECT * FROM sdk_billing_call ORDER BY charge_id"),"auth",jdbc.queryForList("SELECT * FROM billing_authorization ORDER BY id"),
                "usage",jdbc.queryForList("SELECT * FROM usage_call ORDER BY id"),"ledger",jdbc.queryForList("SELECT * FROM credit_ledger ORDER BY id"),
                "units",jdbc.queryForList("SELECT * FROM agent_unit ORDER BY unit_id"),"source",jdbc.queryForMap("SELECT * FROM project WHERE id=?",s.project));
    }
    long targetCount(Sample s){return jdbc.queryForObject("SELECT COUNT(*) FROM project WHERE user_id=?",Long.class,s.target);}
    @Test void referenceAssetsAnalysisThreeShotsAndBindingsBecomeOwnedEditableRecordsWithoutNewExecutions() {
        var s=sample();var before=immutable(s);var result=imports.receive(admin,request(s,key()));long target=result.projects().getFirst().targetProjectId();
        assertEquals(s.project,result.projects().getFirst().sourceProjectId());assertEquals(s.target,projectService.get(s.target,target).userId());
        long ref=projectService.get(s.target,target).referenceVideoId();assertNotEquals(s.reference,ref);
        assertEquals(s.target,jdbc.queryForObject("SELECT user_id FROM reference_video WHERE id=?",Long.class,ref));assertNull(jdbc.queryForObject("SELECT creator_id FROM reference_video WHERE id=?",Long.class,ref));
        var analysis=jdbc.queryForMap("SELECT * FROM video_analysis WHERE reference_video_id=?",ref);long aid=((Number)analysis.get("id")).longValue();
        assertNotEquals(s.analysis,aid);assertEquals(s.target,((Number)analysis.get("user_id")).longValue());assertNull(analysis.get("task_id"));assertEquals("PARTIAL",analysis.get("status"));
        var versions=planService.versions(s.target,target);assertEquals(1,versions.size());var detail=planService.detail(s.target,versions.getFirst().id());
        assertEquals("DRAFT",detail.plan().status());assertNull(detail.plan().confirmedAt());assertEquals(3,detail.shots().size());assertEquals(12000,detail.totalDurationMs());assertEquals("9:16",detail.plan().aspectRatio());
        var importedAssets=jdbc.queryForList("SELECT id,user_id,object_id FROM asset WHERE user_id=?",s.target);assertEquals(2,importedAssets.size());
        Set<Long> ids=new HashSet<>();for(var a:importedAssets){long id=((Number)a.get("id")).longValue();ids.add(id);assertFalse(s.assets.contains(id));assertEquals(s.target,storage.object(((Number)a.get("object_id")).longValue()).ownerUserId());}
        for(var shot:detail.shots())assertEquals(ids,new HashSet<>(detail.shotAssets().get(shot.id())));
        var bindings=elementBindings.list(target);assertEquals(2,bindings.size());for(var b:bindings){assertEquals(aid,b.analysisId());assertTrue(ids.contains(b.assetId()));assertEquals("REPLACE",b.action());}
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM project_import_analysis_evidence WHERE analysis_id=? AND user_id=? AND reference_video_id=?",Integer.class,aid,s.target,ref));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM business_task WHERE user_id=?",Integer.class,s.target));assertEquals(before,immutable(s));
        assertThrows(BusinessException.class,()->planService.detail(s.owner,detail.plan().id()));
        var history=imports.history(s.target,target);assertEquals(s.project,history.sourceProjectId());assertEquals(s.owner,history.sourceUserId());
        assertTrue(history.tasks().stream().anyMatch(t->((Number)t.get("id")).longValue()==s.failedTask&&"FAILED".equals(t.get("status"))));
        assertThrows(BusinessException.class,()->imports.history(s.owner,target));assertThrows(BusinessException.class,()->imports.history(user(),target));
    }
    @Test void sameTargetAndKeyReplayReturnsOriginalImportAndChangedPayloadCannotReuseIt() {
        var s=sample();String key=key();var first=imports.receive(admin,request(s,key));var before=immutable(s);
        assertEquals(first,imports.receive(admin,request(s,key)));assertEquals(1,targetCount(s));assertEquals(before,immutable(s));
        long other=project(s.owner).id();var changed=new ProjectRecordImportService.Request(s.owner,s.target,List.of(other),key,"不同输入");
        assertEquals(ErrorCode.CONFLICT,assertThrows(BusinessException.class,()->imports.receive(admin,changed)).code());assertEquals(1,targetCount(s));
        verify(audit,times(1)).audit(anyLong(),eq("PROJECT_IMPORT"),anyString(),anyString(),anyString(),anyString());
    }
    @Test void theSameKeyForAnotherTargetCannotReadOrReturnTheFirstUsersResult() {
        var s=sample();String key=key();var one=imports.receive(admin,request(s,key));long target2=user();
        var two=imports.receive(admin,new ProjectRecordImportService.Request(s.owner,target2,List.of(s.project),key,"另一个明确目标"));
        assertNotEquals(one.importId(),two.importId());long a=one.projects().getFirst().targetProjectId(),b=two.projects().getFirst().targetProjectId();assertNotEquals(a,b);
        assertThrows(BusinessException.class,()->imports.history(s.target,b));assertThrows(BusinessException.class,()->imports.history(target2,a));assertNotNull(imports.history(target2,b));
    }
    @Test void wrongSourceOwnerOrActiveBusinessOrAgentTaskRollsBackEveryTargetRow() {
        var s=sample();var before=immutable(s);long wrong=user();
        assertThrows(BusinessException.class,()->imports.receive(admin,new ProjectRecordImportService.Request(wrong,s.target,List.of(s.project),key(),"错误来源")));
        assertEquals(0,targetCount(s));assertEquals(before,immutable(s));
        tasks.updateStatus(s.failedTask,"RUNNING",null,null,clock.instant());assertThrows(BusinessException.class,()->imports.receive(admin,request(s,key())));assertEquals(0,targetCount(s));
        tasks.updateStatus(s.failedTask,"FAILED",null,null,clock.instant());jdbc.update("UPDATE agent_unit SET status='RUNNING' WHERE task_id=?",s.analysisTask);
        assertThrows(BusinessException.class,()->imports.receive(admin,request(s,key())));assertEquals(0,targetCount(s));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM project_import_request WHERE target_user_id=?",Integer.class,s.target));verifyNoInteractions(audit);
    }
    @Test void missingRequiredOrForeignOwnedAssetAbortsRatherThanSilentlyDroppingBindings() {
        var s=sample();long required=s.assets.getFirst();jdbc.update("DELETE FROM plan_shot_asset WHERE asset_id=?",required);jdbc.update("DELETE FROM asset WHERE id=?",required);
        var before=immutable(s);assertThrows(BusinessException.class,()->imports.receive(admin,request(s,key())));
        assertEquals(before,immutable(s));assertEquals(0,targetCount(s));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM asset WHERE user_id=?",Integer.class,s.target));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM reference_video WHERE user_id=?",Integer.class,s.target));verifyNoInteractions(audit);
        var foreign=sample();long other=user();jdbc.update("UPDATE asset SET user_id=? WHERE id=?",other,foreign.assets.getFirst());
        assertThrows(BusinessException.class,()->imports.receive(admin,request(foreign,key())));assertEquals(0,targetCount(foreign));
    }
    @Test void studioReferenceArraysStayAlignedAndOldCalibrationTaskIdsRemainOnlyInAuditProvenance() {
        var s=sample();jdbc.update("UPDATE project SET workspace='STUDIO' WHERE id=?",s.project);
        var setting=new LinkedHashMap<String,Object>();setting.put("id","character-local");setting.put("kind","character");setting.put("name","人物");setting.put("description","原设定");
        setting.put("assetId",s.assets.getFirst());setting.put("mainReferenceAssetId",s.assets.get(1));setting.put("referenceAssetIds",s.assets);
        setting.put("referenceImages",List.of("old-owner-url-1","old-owner-url-2"));setting.put("imageCandidateId",9999);setting.put("imageUrl","old-owner-url");
        var sourceDoc=Map.of("schemaVersion",1,"assets",List.of(setting),"shots",List.of(),"settings",Map.of("aspectRatio","9:16"),
                "calibrationRecords",List.of(Map.of("taskId",s.failedTask,"operation","ORIGINAL_STORYBOARD_CALIBRATION")));
        jdbc.update("INSERT INTO project_studio_document(project_id,revision,document_json,updated_at) VALUES(?,7,CAST(? AS JSON),UTC_TIMESTAMP(3))",s.project,json.writeValueAsString(sourceDoc));
        var result=imports.receive(admin,request(s,key()));long target=result.projects().getFirst().targetProjectId();
        var document=json.readTree(jdbc.queryForObject("SELECT document_json FROM project_studio_document WHERE project_id=?",String.class,target));
        var item=document.path("assets").get(0);assertFalse(item.has("imageCandidateId"));assertTrue(item.path("imageUrl").asString().startsWith("owned-file:"));assertTrue(item.path("mainReferenceImageUrl").asString().startsWith("owned-file:"));
        assertEquals(2,item.path("referenceAssetIds").size());assertEquals(2,item.path("referenceImages").size());
        for(int n=0;n<2;n++){long id=item.path("referenceAssetIds").get(n).asLong();assertFalse(s.assets.contains(id));assertTrue(item.path("referenceImages").get(n).asString().startsWith("owned-file:"));assertEquals(s.target,jdbc.queryForObject("SELECT user_id FROM asset WHERE id=?",Long.class,id));}
        assertTrue(!document.has("calibrationRecords")||document.path("calibrationRecords").isEmpty());
        var origin=json.readTree(jdbc.queryForObject("SELECT mapping_json FROM project_import_origin WHERE target_project_id=?",String.class,target));
        assertEquals(s.failedTask,origin.path("sourceArtifacts").path("studioCalibrationRecords").get(0).path("taskId").asLong());
    }
    @Test void importedEvidenceRequiresExactOwnerReferenceCompletedAuditMappingAndUnchangedStoredHash() {
        var s=sample();var before=immutable(s);long target=imports.receive(admin,request(s,key())).projects().getFirst().targetProjectId();
        long ref=projectService.get(s.target,target).referenceVideoId(),analysis=jdbc.queryForObject("SELECT id FROM video_analysis WHERE reference_video_id=?",Long.class,ref);
        var evidence=mapper(ProjectImportEvidenceMapper.class);String trusted=evidence.find(s.target,analysis,ref);assertNotNull(trusted);
        assertNull(evidence.find(s.owner,analysis,ref));assertNull(evidence.find(user(),analysis,ref));assertNull(evidence.find(s.target,analysis,s.reference));assertNull(evidence.find(s.target,s.analysis,ref));
        jdbc.update("UPDATE video_analysis SET report_json='{\"shots\":[{\"startSec\":0,\"endSec\":2}],\"summary\":\"只改叙事不能改切镜证据\"}' WHERE id=?",analysis);
        assertEquals(trusted,evidence.find(s.target,analysis,ref));
        jdbc.update("UPDATE project_import_analysis_evidence SET evidence_sha256=? WHERE analysis_id=?","b".repeat(64),analysis);assertNull(evidence.find(s.target,analysis,ref));
        jdbc.update("UPDATE project_import_analysis_evidence SET evidence_sha256=SHA2(evidence_json,256) WHERE analysis_id=?",analysis);assertEquals(trusted,evidence.find(s.target,analysis,ref));
        jdbc.update("UPDATE video_analysis SET task_id=? WHERE id=?",s.analysisTask,analysis);assertNull(evidence.find(s.target,analysis,ref));jdbc.update("UPDATE video_analysis SET task_id=NULL WHERE id=?",analysis);
        String mapping=jdbc.queryForObject("SELECT mapping_json FROM project_import_origin WHERE target_project_id=?",String.class,target);
        jdbc.update("UPDATE project_import_origin SET mapping_json=JSON_OBJECT() WHERE target_project_id=?",target);assertNull(evidence.find(s.target,analysis,ref));jdbc.update("UPDATE project_import_origin SET mapping_json=CAST(? AS JSON) WHERE target_project_id=?",mapping,target);
        Long requestId=jdbc.queryForObject("SELECT request_id FROM project_import_origin WHERE target_project_id=?",Long.class,target);String result=jdbc.queryForObject("SELECT result_json FROM project_import_request WHERE id=?",String.class,requestId);
        jdbc.update("UPDATE project_import_request SET result_json=NULL WHERE id=?",requestId);assertNull(evidence.find(s.target,analysis,ref));jdbc.update("UPDATE project_import_request SET result_json=CAST(? AS JSON) WHERE id=?",result,requestId);
        assertEquals(trusted,evidence.find(s.target,analysis,ref));assertEquals(before,immutable(s));
    }
    @Test void localMaintenanceEntryUsesARealTransactionAndNeverClaimsAnAdministratorIdentity() {
        var s=sample();var before=immutable(s);var result=imports.receiveLocal(request(s,key()));
        assertNull(jdbc.queryForObject("SELECT admin_id FROM project_import_request WHERE id=?",Long.class,result.importId()));
        assertEquals(s.target,projectService.get(s.target,result.projects().getFirst().targetProjectId()).userId());assertEquals(before,immutable(s));
        verify(audit).audit(isNull(),eq("PROJECT_IMPORT"),eq("project_import"),eq(Long.toString(result.importId())),anyString(),
                argThat(value->"local-operator".equals(json.readTree(value).path("actor").asString())));
    }
    @Test void anUnproxiedLocalCallCannotBeginAnImportWithoutAnActualTransaction() {
        var s=sample();var before=immutable(s);assertThrows(IllegalStateException.class,()->core.receiveLocal(request(s,key())));
        assertEquals(0,targetCount(s));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM project_import_request WHERE target_user_id=?",Integer.class,s.target));
        assertEquals(before,immutable(s));verifyNoInteractions(media,audit);
    }
}
