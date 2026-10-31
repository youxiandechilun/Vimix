package com.vimix.workbench.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.asset.model.StorageRows.*;
import com.vimix.asset.service.StorageService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.*;
import com.vimix.workbench.mapper.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named="VIMIX_SDK_BILLING_TEST_JDBC_URL",matches=".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectRecordStudioImportMysqlTest extends ProjectConversationMysqlFixture {
    ProjectRecordImportService imports;StudioVideoBindingService studioInputs;StudioCompositionMapper bindings;
    final StorageService storage=mock(StorageService.class);final ProjectImportMediaCopier media=mock(ProjectImportMediaCopier.class);
    final AdminAuthService audit=mock(AdminAuthService.class);final AdminPrincipal admin=new AdminPrincipal(1,"test",Set.of("users"));
    @BeforeAll void importer() throws Exception {
        try(var connection=manager.getDataSource().getConnection()){
            var scripts=new ScriptRunner(connection);scripts.setLogWriter(null);scripts.setStopOnError(true);
            for(String name:List.of("048_studio_exact_composition.sql","053_project_record_import.sql"))try(var reader=Files.newBufferedReader(Path.of("../database/upgrade",name))){scripts.runScript(reader);}
        }
        bindings=mapper(StudioCompositionMapper.class);studioInputs=new StudioVideoBindingService(bindings,mapper(CreationStudioMapper.class),json,clock);
        imports=proxy(new ProjectRecordImportService(jdbc,media,storage,audit,json,clock,bindings,studioInputs),ProjectRecordImportService.class);
        when(media.copy(anyLong(),anyLong(),anyLong(),any())).thenAnswer(call->{
            long source=call.getArgument(2),target=call.getArgument(1);Scope scope=call.getArgument(3);var old=object(source);
            jdbc.update("INSERT INTO storage_object(owner_user_id,scope,sha256,size_bytes,mime_type,storage_key,width,height,duration_ms,created_at) VALUES(?,?,?,?,?,?,?,?,?,UTC_TIMESTAMP(3))",target,scope.name(),old.sha256(),old.sizeBytes(),old.mimeType(),scope.name().toLowerCase()+"/"+target+"/"+key(),old.width(),old.height(),old.durationMs());
            return object(jdbc.queryForObject("SELECT MAX(id) FROM storage_object",Long.class));
        });
        when(storage.object(anyLong())).thenAnswer(call->object(call.getArgument(0)));
        when(storage.exists(any())).thenReturn(true);when(storage.signedUrl(anyLong())).thenAnswer(call->"https://owned.invalid/"+call.getArgument(0));
        when(storage.signedUrl(nullable(Long.class))).thenAnswer(call->call.getArgument(0)==null?null:"https://owned.invalid/"+call.getArgument(0));
    }
    ObjectRow object(long id){return jdbc.queryForObject("SELECT id,owner_user_id,scope,sha256,size_bytes,mime_type,storage_key,width,height,duration_ms,created_at FROM storage_object WHERE id=?",(row,index)->new ObjectRow(row.getLong(1),row.getLong(2),row.getString(3),row.getString(4),row.getLong(5),row.getString(6),row.getString(7),(Integer)row.getObject(8),(Integer)row.getObject(9),row.getObject(10)==null?null:row.getLong(10),row.getTimestamp(11).toInstant()),id);}
    long object(long user,String kind){jdbc.update("INSERT INTO storage_object(owner_user_id,scope,sha256,size_bytes,mime_type,storage_key,width,height,duration_ms,created_at) VALUES(?,'PERSISTENT',?,100,?,?,720,1280,3000,UTC_TIMESTAMP(3))",user,key().replace("-","")+"a".repeat(32),"VIDEO".equals(kind)?"video/mp4":"image/png","persistent/"+user+"/"+key());return jdbc.queryForObject("SELECT MAX(id) FROM storage_object",Long.class);}
    long asset(long user,long object){jdbc.update("INSERT INTO asset(user_id,asset_type,name,object_id,source,created_at,updated_at) VALUES(?,'IMAGE','source',?,'UPLOAD',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",user,object);return jdbc.queryForObject("SELECT MAX(id) FROM asset",Long.class);}
    @Test void ownedStudioIncludesExactLocalShotPreviewAssetsAndExistingWorkWithoutInventedTasks(){
        long sourceUser=user(),targetUser=user(),source=project(sourceUser).id();jdbc.update("UPDATE project SET workspace='STUDIO' WHERE id=?",source);
        long picture=asset(sourceUser,object(sourceUser,"IMAGE")),plan=plan(source,1);jdbc.update("UPDATE plan_shot_asset a JOIN plan_shot s ON s.id=a.shot_id SET a.asset_id=? WHERE s.plan_version_id=?",picture,plan);
        plans.markStudio(plan);plans.confirm(plan,clock.instant());long shot=plans.shots(plan).getFirst().id();
        Map<String,Object> doc=Map.of("schemaVersion",1,"script","完整原剧本","analysedScript","完整原剧本","beats",List.of(),"assets",List.of(Map.of("id","local-person","kind","character","assetId",picture,"referenceAssetIds",List.of(picture),"referenceImages",List.of("https://old.invalid/ref"),"imageCandidateId",99999)),
                "shots",List.of(Map.of("id","local-shot","order",1,"title","original","durationSeconds",3,"transition","rebuild","visual","真实动作")),"calibrationRecords",List.of(Map.of("taskId",123,"operation","STORYBOARD")),"settings",Map.of("aspectRatio","9:16"));
        jdbc.update("INSERT INTO project_studio_document(project_id,revision,document_json,updated_at) VALUES(?,2,CAST(? AS JSON),UTC_TIMESTAMP(3))",source,json.writeValueAsString(doc));
        long task=task(sourceUser,source,"GENERATE","SUCCEEDED");jdbc.update("UPDATE business_task SET plan_version_id=? WHERE id=?",plan,task);
        var step=new GeneratedId();tasks.insertStep(step,task,1,"VIDEO",shot,"model:11");tasks.updateStep(step.value(),"SUCCEEDED",null,null,null,clock.instant());
        bindings.bind(new StudioCompositionMapper.VideoBinding(shot,source,"local-shot",studioInputs.fingerprint(doc,"local-shot")),clock.instant());
        long video=object(sourceUser,"VIDEO");jdbc.update("INSERT INTO candidate(user_id,project_id,task_id,step_id,shot_no,kind,title,object_id,status,generated_at,expires_at) VALUES(?,?,?,?,1,'VIDEO','原真实片段',?,'AVAILABLE',UTC_TIMESTAMP(3),DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 1 DAY))",sourceUser,source,task,step.value(),video);
        long candidate=jdbc.queryForObject("SELECT MAX(id) FROM candidate",Long.class);
        jdbc.update("INSERT INTO final_work(user_id,work_type,title,object_id,source_group_key,source_group_name,project_id,candidate_id,saved_at,expires_at,permanent,grace_days,purge_at,status) VALUES(?,'VIDEO','原成片',?,'source','source',?,?,UTC_TIMESTAMP(3),DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 7 DAY),FALSE,7,DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 14 DAY),'ACTIVE')",sourceUser,video,source,candidate);
        var sourceTasks=jdbc.queryForList("SELECT * FROM business_task WHERE project_id=?",source);var sourceWork=jdbc.queryForMap("SELECT * FROM final_work WHERE project_id=?",source);
        var request=new ProjectRecordImportService.Request(sourceUser,targetUser,List.of(source),key(),"用户明确要求完整项目复制");var first=imports.receive(admin,request);long target=first.projects().getFirst().targetProjectId();
        assertEquals(first,imports.receive(admin,request));assertEquals("STUDIO",projectService.get(targetUser,target).workspace());assertEquals(0,count("business_task",target));
        assertEquals(sourceTasks,jdbc.queryForList("SELECT * FROM business_task WHERE project_id=?",source));assertEquals(sourceWork,jdbc.queryForMap("SELECT * FROM final_work WHERE project_id=?",source));
        var imported=json.readTree(jdbc.queryForObject("SELECT document_json FROM project_studio_document WHERE project_id=?",String.class,target));
        assertEquals("local-shot",imported.path("shots").get(0).path("id").asString());long preview=imported.path("shots").get(0).path("videoAssetId").asLong();assertTrue(preview>0);assertFalse(imported.path("shots").get(0).has("videoCandidateId"));
        assertEquals(targetUser,jdbc.queryForObject("SELECT user_id FROM asset WHERE id=?",Long.class,preview));assertTrue(imported.path("shots").get(0).path("videoUrl").asString().startsWith("https://owned.invalid/"));
        var actor=imported.path("assets").get(0);assertFalse(actor.has("imageCandidateId"));assertEquals(1,actor.path("referenceAssetIds").size());assertEquals(1,actor.path("referenceImages").size());assertFalse(actor.path("referenceImages").get(0).asString().contains("old.invalid"));
        assertEquals(0,imported.path("calibrationRecords").size());assertTrue(jdbc.queryForObject("SELECT mapping_json FROM project_import_origin WHERE target_project_id=?",String.class,target).contains("studioCalibrationRecords"));
        var work=jdbc.queryForMap("SELECT * FROM final_work WHERE project_id=?",target);assertEquals(targetUser,((Number)work.get("user_id")).longValue());assertNull(work.get("candidate_id"));assertEquals(sourceWork.get("saved_at"),work.get("saved_at"));assertEquals(sourceWork.get("expires_at"),work.get("expires_at"));
        assertEquals(task,((Number)imports.history(targetUser,target).tasks().getFirst().get("id")).longValue());assertThrows(BusinessException.class,()->imports.history(sourceUser,target));
        assertEquals("DRAFT",plans.allVersions(target).getFirst().status());verify(media,atLeastOnce()).copy(eq(sourceUser),eq(targetUser),anyLong(),eq(Scope.PERSISTENT));
    }
}
