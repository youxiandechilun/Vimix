package com.vimix.workbench.service;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.asset.model.StorageRows.Scope;
import com.vimix.asset.service.StorageService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.auth.Tokens;
import com.vimix.common.web.*;
import com.vimix.workbench.mapper.StudioCompositionMapper;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Explicit administrator import of existing local authoring records. Source executions and money are immutable. */
@Service
public class ProjectRecordImportService {
    public record Request(long sourceUserId,long targetUserId,List<Long> projectIds,String requestKey,String reason) { }
    public record Imported(long sourceProjectId,long targetProjectId,String workspace) { }
    public record Result(long importId,List<Imported> projects) { }
    public record History(long sourceProjectId,long sourceUserId,Instant importedAt,List<Map<String,Object>> tasks) { }
    private static final TypeReference<Map<String,Object>> OBJECT=new TypeReference<>(){};
    private static final Set<String> ASSET_KEYS=Set.of("assetId","firstFrameAssetId","mainReferenceAssetId","imageAssetId","videoAssetId");
    private static final Set<String> ASSET_ARRAYS=Set.of("assetIds","referenceAssetIds");
    private static final Set<String> OUTPUT_KEYS=Set.of("imageCandidateId","videoCandidateId","firstFrameSourceCandidateId","firstFrameSignature","firstFrameSignatureVersion");
    private final JdbcTemplate db;private final ProjectImportMediaCopier media;private final StorageService storage;
    private final AdminAuthService audit;private final JsonMapper json;private final Clock clock;private final StudioCompositionMapper studioBindings;private final StudioVideoBindingService studioInputs;
    public ProjectRecordImportService(JdbcTemplate db,ProjectImportMediaCopier media,StorageService storage,AdminAuthService audit,JsonMapper json,Clock clock,StudioCompositionMapper studioBindings,StudioVideoBindingService studioInputs){
        this.db=db;this.media=media;this.storage=storage;this.audit=audit;this.json=json;this.clock=clock;this.studioBindings=studioBindings;this.studioInputs=studioInputs;
    }
    @Transactional
    public Result receive(AdminPrincipal admin,Request request){
        admin.require("users");
        return receiveInternal(admin.adminId(),admin.operator(),request);
    }
    /** Package-local offline maintenance entry. No HTTP route or fabricated administrator identity. */
    @Transactional
    Result receiveLocal(Request request){
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("本地导入需要已开启的数据库事务");
        return receiveInternal(null,"local-operator",request);
    }
    private Result receiveInternal(Long adminId,String actor,Request request){
        if(request==null||request.sourceUserId()<1||request.targetUserId()<1||request.sourceUserId()==request.targetUserId()
                ||request.projectIds()==null||request.projectIds().isEmpty()||request.projectIds().size()>20
                ||request.projectIds().stream().anyMatch(id->id==null||id<1)||new HashSet<>(request.projectIds()).size()!=request.projectIds().size()
                ||request.requestKey()==null||!request.requestKey().matches("[A-Za-z0-9_-]{16,64}")
                ||request.reason()==null||request.reason().isBlank()||request.reason().length()>500)throw bad("导入需要明确的来源、目标、项目、幂等标识和原因");
        var ids=request.projectIds().stream().sorted().toList();
        String fingerprint=Tokens.sha256(json.writeValueAsString(List.of(request.sourceUserId(),request.targetUserId(),ids)));
        var user=one("SELECT id,status FROM user_account WHERE id=? FOR UPDATE",request.targetUserId());
        if(!"ACTIVE".equals(user.get("status")))throw bad("目标账号不可接收项目");
        var previous=list("SELECT * FROM project_import_request WHERE target_user_id=? AND request_key=? FOR UPDATE",request.targetUserId(),request.requestKey());
        if(!previous.isEmpty()){
            var row=previous.getFirst();if(!fingerprint.equals(row.get("input_sha256")))throw conflict("同一导入标识不能用于不同来源");
            if(row.get("result_json")==null)throw conflict("导入尚未完成");return json.readValue(text(row.get("result_json")),Result.class);
        }
        long requestId=insert("project_import_request",map("admin_id",adminId,"source_user_id",request.sourceUserId(),"target_user_id",request.targetUserId(),
                "request_key",request.requestKey(),"input_sha256",fingerprint,"reason",request.reason(),"created_at",stamp()));
        var results=new ArrayList<Imported>();
        for(long projectId:ids){
            var source=one("SELECT * FROM project WHERE id=? AND user_id=? FOR UPDATE",projectId,request.sourceUserId());
            if(number(db.queryForObject("SELECT COUNT(*) FROM business_task WHERE project_id=? AND status IN ('QUEUED','RUNNING','CANCEL_REQUESTED')",Long.class,projectId))>0
                    ||number(db.queryForObject("SELECT COUNT(*) FROM agent_unit WHERE project_id=? AND status IN ('STARTING','RUNNING')",Long.class,projectId))>0)
                throw conflict("来源项目仍在执行，未导入运行中的工作");
            var ctx=new Copy(request.sourceUserId(),request.targetUserId(),projectId,requestId);
            long reference=nullable(source.get("reference_video_id"))==null?0:ctx.reference(number(source.get("reference_video_id")));
            var target=new LinkedHashMap<>(source);target.remove("id");target.put("user_id",request.targetUserId());target.put("creator_id",null);target.put("rule_version_id",null);
            target.put("reference_video_id",reference==0?null:reference);target.put("status","PLAN_READY");target.put("created_at",stamp());target.put("updated_at",stamp());
            long targetId=insert("project",target);ctx.targetProject=targetId;
            ctx.copyPlans();ctx.copyProjectInputs();ctx.copyDocument();ctx.copyWorksAndMedia();ctx.copyMessages();
            var taskIds=list("SELECT id FROM business_task WHERE project_id=? AND user_id=? ORDER BY id",projectId,request.sourceUserId()).stream().map(r->number(r.get("id"))).toList();
            insert("project_import_origin",map("target_project_id",targetId,"request_id",requestId,"source_project_id",projectId,"source_user_id",request.sourceUserId(),
                    "target_user_id",request.targetUserId(),"mapping_json",json.writeValueAsString(ctx.mapping()),"task_ids_json",json.writeValueAsString(taskIds),"created_at",stamp()));
            results.add(new Imported(projectId,targetId,text(source.get("workspace"))));
        }
        var result=new Result(requestId,List.copyOf(results));db.update("UPDATE project_import_request SET result_json=CAST(? AS JSON) WHERE id=?",json.writeValueAsString(result),requestId);
        audit.audit(adminId,"PROJECT_IMPORT","project_import",String.valueOf(requestId),request.reason(),json.writeValueAsString(map("actor",actor,"result",result)));return result;
    }
    private final class Copy {
        final long sourceUser,targetUser,sourceProject,requestId;long targetProject;
        final Map<Long,Long> assets=new LinkedHashMap<>(),profiles=new LinkedHashMap<>(),references=new LinkedHashMap<>(),analyses=new LinkedHashMap<>(),plans=new LinkedHashMap<>(),shots=new LinkedHashMap<>(),works=new LinkedHashMap<>(),candidateAssets=new LinkedHashMap<>();final Map<String,Long> objects=new LinkedHashMap<>();final Map<String,Object> sourceArtifacts=new LinkedHashMap<>();
        Copy(long sourceUser,long targetUser,long sourceProject,long requestId){this.sourceUser=sourceUser;this.targetUser=targetUser;this.sourceProject=sourceProject;this.requestId=requestId;}
        Map<String,Object> mapping(){return map("assets",assets,"objects",objects,"profiles",profiles,"references",references,"analyses",analyses,"plans",plans,"shots",shots,"works",works,"candidateAssets",candidateAssets,"sourceArtifacts",sourceArtifacts);}
        long object(long id,Scope scope){return objects.computeIfAbsent(scope.name()+":"+id,unused->media.copy(sourceUser,targetUser,id,scope).id());}
        long asset(long id){
            if(assets.containsKey(id))return assets.get(id);var row=one("SELECT * FROM asset WHERE id=? AND user_id=?",id,sourceUser);var copy=new LinkedHashMap<>(row);copy.remove("id");copy.put("user_id",targetUser);
            if(row.get("object_id")!=null)copy.put("object_id",object(number(row.get("object_id")),Scope.PERSISTENT));copy.put("source","IMPORT");copy.put("source_work_id",null);
            long target=insert("asset",copy);assets.put(id,target);return target;
        }
        long profile(long id){
            if(profiles.containsKey(id))return profiles.get(id);var row=one("SELECT * FROM asset_profile WHERE id=? AND user_id=?",id,sourceUser);var copy=new LinkedHashMap<>(row);copy.remove("id");copy.put("user_id",targetUser);
            long target=insert("asset_profile",copy);profiles.put(id,target);
            for(var item:list("SELECT * FROM asset_profile_item WHERE profile_id=? ORDER BY sort_no,asset_id",id)){item.put("profile_id",target);item.put("asset_id",asset(number(item.get("asset_id"))));insert("asset_profile_item",item);}return target;
        }
        long reference(long id){
            if(references.containsKey(id))return references.get(id);var row=one("SELECT * FROM reference_video WHERE id=? AND user_id=?",id,sourceUser);var copy=new LinkedHashMap<>(row);copy.remove("id");copy.put("user_id",targetUser);copy.put("creator_id",null);
            copy.put("source_video_id","import-"+requestId+"-"+id);if(row.get("media_object_id")!=null)copy.put("media_object_id",object(number(row.get("media_object_id")),Scope.REFERENCE));
            if(row.get("cover_object_id")!=null)copy.put("cover_object_id",object(number(row.get("cover_object_id")),Scope.REFERENCE));
            long target=insert("reference_video",copy);references.put(id,target);
            for(var analysis:list("SELECT * FROM video_analysis WHERE reference_video_id=? AND user_id=? ORDER BY version_no",id,sourceUser))analysis(analysis,target);return target;
        }
        long analysis(Map<String,Object> row,long reference){
            long id=number(row.get("id"));if(analyses.containsKey(id))return analyses.get(id);var copy=new LinkedHashMap<>(row);copy.remove("id");copy.put("user_id",targetUser);copy.put("reference_video_id",reference);copy.put("task_id",null);
            long target=insert("video_analysis",copy);analyses.put(id,target);
            if(row.get("task_id")!=null){var evidence=list("SELECT u.transcription_json FROM agent_unit u JOIN business_task t ON t.id=u.task_id WHERE u.task_id=? AND u.user_id=? AND u.purpose='ANALYSIS' AND t.user_id=? AND t.reference_video_id=? AND u.saved_analysis_id=?",row.get("task_id"),sourceUser,sourceUser,row.get("reference_video_id"),id);
                if(!evidence.isEmpty()&&evidence.getFirst().get("transcription_json")!=null){String stored=text(evidence.getFirst().get("transcription_json"));
                    db.update("INSERT INTO project_import_analysis_evidence(analysis_id,user_id,reference_video_id,source_analysis_id,evidence_json,evidence_sha256,created_at) VALUES(?,?,?,?,CAST(? AS JSON),SHA2(CAST(? AS JSON),256),?)",target,targetUser,reference,id,stored,stored,stamp());}}
            return target;
        }
        void copyPlans(){
            for(var row:list("SELECT * FROM plan_version WHERE project_id=? ORDER BY version_no",sourceProject)){
                long id=number(row.get("id"));var copy=new LinkedHashMap<>(row);copy.remove("id");copy.put("project_id",targetProject);copy.put("status","DRAFT");copy.put("confirmed_at",null);
                long target=insert("plan_version",copy);plans.put(id,target);
                for(var studio:list("SELECT * FROM project_studio_plan WHERE plan_id=?",id)){studio.put("plan_id",target);insert("project_studio_plan",studio);}
                for(var shot:list("SELECT * FROM plan_shot WHERE plan_version_id=? ORDER BY shot_no",id)){
                    long shotId=number(shot.get("id"));shot.remove("id");shot.put("plan_version_id",target);if(shot.get("execution_json")!=null)shot.put("execution_json",json.writeValueAsString(remap(json.readValue(text(shot.get("execution_json")),OBJECT))));
                    long newShot=insert("plan_shot",shot);shots.put(shotId,newShot);
                    for(var link:list("SELECT * FROM plan_shot_asset WHERE shot_id=? ORDER BY reference_order,asset_id",shotId)){link.put("shot_id",newShot);link.put("asset_id",asset(number(link.get("asset_id"))));insert("plan_shot_asset",link);}
                }
            }
            for(var row:list("SELECT i.* FROM project_studio_asset_plan_item i JOIN plan_shot s ON s.id=i.shot_id JOIN plan_version p ON p.id=s.plan_version_id WHERE p.project_id=?",sourceProject)){
                row.put("shot_id",required(shots,row.get("shot_id"),"设定镜头"));if(row.get("identity_source_shot_id")!=null)row.put("identity_source_shot_id",required(shots,row.get("identity_source_shot_id"),"身份镜头"));insert("project_studio_asset_plan_item",row);}
            db.update("UPDATE plan_version p SET status='SUPERSEDED' WHERE p.project_id=? AND p.output_kind='VIDEO' AND NOT EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=p.id) AND p.version_no < (SELECT latest FROM (SELECT MAX(version_no) latest FROM plan_version v WHERE v.project_id=? AND v.output_kind='VIDEO' AND NOT EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=v.id)) n)",targetProject,targetProject);
        }
        void copyProjectInputs(){
            for(var row:list("SELECT * FROM project_selection WHERE project_id=?",sourceProject)){
                String type=text(row.get("item_type"));long id=number(row.get("item_id"));row.put("item_id",switch(type){case "ASSET"->asset(id);case "PROFILE"->profile(id);case "REFERENCE"->reference(id);case "ANALYSIS"->{var a=one("SELECT * FROM video_analysis WHERE id=? AND user_id=?",id,sourceUser);yield analysis(a,reference(number(a.get("reference_video_id"))));}default->throw bad("暂不支持此项目选用类型的跨账号导入："+type);});row.put("project_id",targetProject);insert("project_selection",row);}
            for(var row:list("SELECT * FROM project_element_binding WHERE project_id=?",sourceProject)){row.put("project_id",targetProject);row.put("analysis_id",required(analyses,row.get("analysis_id"),"分析"));if(row.get("asset_id")!=null)row.put("asset_id",asset(number(row.get("asset_id"))));if(row.get("profile_id")!=null)row.put("profile_id",profile(number(row.get("profile_id"))));insert("project_element_binding",row);}
            for(var row:list("SELECT * FROM project_canvas_element WHERE project_id=?",sourceProject)){row.put("project_id",targetProject);if(row.get("plan_version_id")!=null)row.put("plan_version_id",required(plans,row.get("plan_version_id"),"画布方案"));row.put("asset_ids_json",json.writeValueAsString(Arrays.stream(json.readValue(text(row.get("asset_ids_json")),Long[].class)).map(this::asset).toList()));insert("project_canvas_element",row);}
            for(var row:list("SELECT * FROM project_audio_settings WHERE project_id=?",sourceProject)){row.put("project_id",targetProject);insert("project_audio_settings",row);}
            for(var row:list("SELECT * FROM project_audio_track WHERE project_id=? ORDER BY sort_no",sourceProject)){row.put("project_id",targetProject);Long aid=nullable(row.get("asset_id"));if(aid==null&&row.get("candidate_id")!=null)aid=candidateAsset(number(row.get("candidate_id")));else if(aid!=null)aid=asset(aid);row.put("asset_id",aid);row.put("candidate_id",null);row.put("object_id",object(number(row.get("object_id")),Scope.PERSISTENT));insert("project_audio_track",row);}
        }
        void copyDocument(){for(var row:list("SELECT * FROM project_studio_document WHERE project_id=?",sourceProject)){
            var source=json.readValue(text(row.get("document_json")),OBJECT);
            if(source.get("calibrationRecords")!=null)sourceArtifacts.put("studioCalibrationRecords",source.get("calibrationRecords"));
            @SuppressWarnings("unchecked") var document=(Map<String,Object>)remap(source);
            if(document.containsKey("calibrationRecords"))document.put("calibrationRecords",List.of());
            if(document.get("shots") instanceof List<?> targets)for(Object value:targets)if(value instanceof Map<?,?> raw){
                @SuppressWarnings("unchecked") var shot=(Map<String,Object>)raw;String localId=text(shot.get("id"));
                for(var candidate:list("SELECT c.id FROM candidate c JOIN task_step s ON s.id=c.step_id JOIN project_studio_video_binding b ON b.shot_id=s.shot_id WHERE c.project_id=? AND c.user_id=? AND b.project_id=? AND b.studio_shot_id=? AND c.kind='VIDEO' ORDER BY c.id DESC",sourceProject,sourceUser,sourceProject,localId)){
                    long id=number(candidate.get("id"));var binding=studioBindings.deliveredBinding(sourceUser,sourceProject,id).orElse(null);
                    if(binding==null||!binding.sourceFingerprint().equals(studioInputs.fingerprint(source,localId)))continue;
                    long targetAsset=candidateAsset(id);shot.put("videoAssetId",targetAsset);shot.put("videoUrl",assetUrl(targetAsset));break;
                }
                if(source.get("shots") instanceof List<?> originals)for(Object original:originals)if(original instanceof Map<?,?> old&&localId.equals(old.get("id"))&&old.get("imageCandidateId")!=null){
                    long aid=candidateAsset(number(old.get("imageCandidateId")));shot.put("imageAssetId",aid);shot.put("imageUrl",assetUrl(aid));
                }
            }
            row.put("project_id",targetProject);row.put("revision",1);row.put("document_json",json.writeValueAsString(document));row.put("updated_at",stamp());insert("project_studio_document",row);
        }}
        String assetUrl(long asset){var row=one("SELECT object_id FROM asset WHERE id=? AND user_id=?",asset,targetUser);return storage.signedUrl(nullable(row.get("object_id")));}
        Object remap(Object value){
            if(value instanceof Map<?,?> raw){var out=new LinkedHashMap<String,Object>();for(var entry:raw.entrySet()){
                String key=entry.getKey().toString();Object item=entry.getValue();if(OUTPUT_KEYS.contains(key))continue;
                if(ASSET_KEYS.contains(key)&&item!=null){out.put(key,asset(number(item)));continue;}
                if(ASSET_ARRAYS.contains(key)&&item instanceof List<?> ids){out.put(key,ids.stream().map(v->asset(number(v))).toList());continue;}
                if(Set.of("imageUrl","mainReferenceImageUrl","firstFrameUrl","videoUrl").contains(key))continue;
                if("referenceImages".equals(key)){out.put(key,List.of());continue;}
                out.put(key,remap(item));
            }if(out.get("referenceAssetIds") instanceof List<?> ids)out.put("referenceImages",ids.stream().map(id->assetUrl(number(id))).toList());
                if(out.get("assetId") instanceof Number a){var asset=one("SELECT object_id FROM asset WHERE id=? AND user_id=?",a.longValue(),targetUser);out.put("imageUrl",storage.signedUrl(nullable(asset.get("object_id"))));}
                if(out.get("mainReferenceAssetId") instanceof Number a){var asset=one("SELECT object_id FROM asset WHERE id=? AND user_id=?",a.longValue(),targetUser);out.put("mainReferenceImageUrl",storage.signedUrl(nullable(asset.get("object_id"))));}
                return out;
            }if(value instanceof List<?> values)return values.stream().map(this::remap).toList();return value;
        }
        void copyWorksAndMedia(){
            for(var row:list("SELECT * FROM final_work WHERE project_id=? AND user_id=? AND status IN ('ACTIVE','PERMANENT','RECOVERABLE') ORDER BY id",sourceProject,sourceUser)){
                long old=number(row.get("id"));var copy=new LinkedHashMap<>(row);copy.remove("id");copy.put("user_id",targetUser);copy.put("project_id",targetProject);copy.put("candidate_id",null);copy.put("source_creator_id",null);if(row.get("source_reference_video_id")!=null)copy.put("source_reference_video_id",reference(number(row.get("source_reference_video_id"))));
                if(row.get("object_id")!=null)copy.put("object_id",object(number(row.get("object_id")),Scope.PERSISTENT));copy.put("source_group_key","import:"+requestId+":"+sourceProject);if(copy.get("moved_asset_id")!=null)copy.put("moved_asset_id",asset(number(copy.get("moved_asset_id"))));
                long target=insert("final_work",copy);works.put(old,target);insert("work_event",map("work_id",target,"event_type","IMPORT","operator","import:"+requestId,"created_at",stamp()));
            }
            for(var row:list("SELECT id FROM candidate WHERE project_id=? AND user_id=? AND status IN ('AVAILABLE','SAVED') ORDER BY id",sourceProject,sourceUser)){
                long id=number(row.get("id"));try{candidateAsset(id);}catch(BusinessException ex){if(ex.code()!=ErrorCode.CANDIDATE_EXPIRED&&ex.code()!=ErrorCode.NOT_FOUND)throw ex;}
            }
        }
        long candidateAsset(long id){
            if(candidateAssets.containsKey(id))return candidateAssets.get(id);var row=one("SELECT * FROM candidate WHERE id=? AND project_id=? AND user_id=?",id,sourceProject,sourceUser);
            Long objectId=nullable(row.get("object_id"));if("SAVED".equals(row.get("status"))){var saved=list("SELECT object_id,text_content FROM final_work WHERE candidate_id=? AND user_id=? AND project_id=? AND status IN ('ACTIVE','PERMANENT','RECOVERABLE') ORDER BY id",id,sourceUser,sourceProject);if(saved.isEmpty())throw new BusinessException(ErrorCode.CANDIDATE_EXPIRED);objectId=nullable(saved.getFirst().get("object_id"));}
            else if(!"AVAILABLE".equals(row.get("status"))||instant(row.get("expires_at")).isBefore(clock.instant()))throw new BusinessException(ErrorCode.CANDIDATE_EXPIRED);
            long copied=objectId==null?0:object(objectId,Scope.PERSISTENT);
            long target=insert("asset",map("user_id",targetUser,"asset_type",row.get("kind"),"name",row.get("title"),"description","已存在生成记录的导入副本；来源候选 "+id,
                    "object_id",copied==0?null:copied,"text_content",row.get("text_content"),"source","IMPORT","created_at",stamp(),"updated_at",stamp()));candidateAssets.put(id,target);return target;
        }
        void copyMessages(){
            for(var row:list("SELECT * FROM project_message WHERE project_id=? ORDER BY id",sourceProject)){row.remove("id");row.put("project_id",targetProject);row.put("client_message_id",null);String kind=text(row.get("kind"));
                if("PLAN".equals(kind)&&row.get("payload_json")!=null){var payload=json.readTree(text(row.get("payload_json")));row.put("payload_json",json.writeValueAsString(map("planVersionId",required(plans,payload.path("planVersionId").asLong(),"消息方案"))));}
                else if("OUTLINE".equals(kind)&&row.get("payload_json")!=null){long outlineId=json.readTree(text(row.get("payload_json"))).path("outlineId").asLong();var outline=one("SELECT source_script,body_json FROM project_outline WHERE id=? AND project_id=? AND user_id=?",outlineId,sourceProject,sourceUser);row.put("kind","TEXT");row.put("content","已导入的总体文字方案（原历史记录）：\n"+text(outline.get("body_json")));row.put("payload_json",null);sourceArtifacts.put("outline:"+outlineId,outline);}
                else if("TASK".equals(kind)){row.put("kind","NOTICE");row.put("content","已导入原项目创作记录；真实任务及失败历史见本页导入历史。后续生成使用当前账号的新确认。");row.put("payload_json",null);}
                else if(row.get("payload_json")!=null)row.put("payload_json",json.writeValueAsString(remap(json.readValue(text(row.get("payload_json")),OBJECT))));
                if("RUNNING".equals(row.get("status")))throw conflict("来源回复仍在运行");insert("project_message",row);
            }
        }
    }
    @Transactional(readOnly=true)
    public History history(long userId,long projectId){
        one("SELECT id FROM project WHERE id=? AND user_id=?",projectId,userId);var records=list("SELECT * FROM project_import_origin WHERE target_project_id=? AND target_user_id=?",projectId,userId);if(records.isEmpty())return null;
        var record=records.getFirst();long source=number(record.get("source_project_id")),sourceUser=number(record.get("source_user_id"));var mapping=json.readTree(text(record.get("mapping_json")));var result=new ArrayList<Map<String,Object>>();
        for(long taskId:json.readValue(text(record.get("task_ids_json")),Long[].class)){
            var taskRows=list("SELECT id,task_type taskType,status,progress_done progressDone,progress_total progressTotal,error_message errorMessage,created_at createdAt FROM business_task WHERE id=? AND project_id=? AND user_id=?",taskId,source,sourceUser);if(taskRows.isEmpty())continue;var task=taskRows.getFirst();task.put("createdAt",instant(task.get("createdAt")));var reviews=new ArrayList<Map<String,Object>>();
            for(var review:list("SELECT step_id,state,report_json FROM generation_quality_review WHERE task_id=? AND user_id=?",taskId,sourceUser)){var report=review.get("report_json")==null?json.createObjectNode():json.readTree(text(review.get("report_json")));reviews.add(map("stepId",review.get("step_id"),"state",review.get("state"),"summary",report.path("summary").asString(""),"checks",report.has("checks")?json.readValue(json.writeValueAsString(report.path("checks")),List.class):List.of()));}task.put("qualityReviews",reviews);
            var candidates=new ArrayList<Map<String,Object>>();for(var candidate:list("SELECT id,kind,title,status FROM candidate WHERE task_id=? AND user_id=? AND project_id=? ORDER BY id",taskId,sourceUser,source)){
                long id=number(candidate.remove("id"));candidate.put("sourceCandidateId",id);Long assetId=mapping.path("candidateAssets").has(String.valueOf(id))?mapping.path("candidateAssets").path(String.valueOf(id)).asLong():null;
                candidate.put("assetId",assetId);candidate.put("workId",null);candidate.put("url",null);candidate.put("unavailableReason","原历史文件当前不可用，记录仍保留");
                for(var saved:list("SELECT id FROM final_work WHERE candidate_id=? AND project_id=? AND user_id=? ORDER BY id",id,source,sourceUser)){
                    String old=String.valueOf(number(saved.get("id")));if(mapping.path("works").has(old)){candidate.put("workId",mapping.path("works").path(old).asLong());break;}}
                if(assetId!=null){var owned=list("SELECT object_id FROM asset WHERE id=? AND user_id=?",assetId,userId);if(!owned.isEmpty()&&owned.getFirst().get("object_id")!=null){long object=number(owned.getFirst().get("object_id"));var file=storage.object(object);if(file.ownerUserId()==userId&&storage.exists(file)){candidate.put("url",storage.signedUrl(object));candidate.put("unavailableReason",null);}}}candidates.add(candidate);
            }task.put("candidates",candidates);result.add(task);
        }return new History(source,sourceUser,instant(record.get("created_at")),List.copyOf(result));
    }
    private List<Map<String,Object>> list(String sql,Object...args){return db.queryForList(sql,args).stream().map(LinkedHashMap<String,Object>::new).map(m->(Map<String,Object>)m).toList();}
    private Map<String,Object> one(String sql,Object...args){var rows=list(sql,args);if(rows.size()!=1)throw BusinessException.notFound();return rows.getFirst();}
    private long insert(String table,Map<String,Object> row){
        var columns=new ArrayList<>(row.keySet());var keys=new GeneratedKeyHolder();db.update(connection->{var statement=connection.prepareStatement("INSERT INTO "+table+" ("+String.join(",",columns)+") VALUES ("+String.join(",",Collections.nCopies(columns.size(),"?"))+")",Statement.RETURN_GENERATED_KEYS);for(int i=0;i<columns.size();i++)statement.setObject(i+1,row.get(columns.get(i)));return statement;},keys);return keys.getKey()==null?0:keys.getKey().longValue();
    }
    private static long required(Map<Long,Long> map,Object value,String label){Long result=map.get(number(value));if(result==null)throw bad(label+"引用未完整导入");return result;}
    private static LinkedHashMap<String,Object> map(Object...values){var result=new LinkedHashMap<String,Object>();for(int i=0;i<values.length;i+=2)result.put((String)values[i],values[i+1]);return result;}
    private Timestamp stamp(){return Timestamp.from(clock.instant());}
    private static long number(Object value){if(value instanceof Number n)return n.longValue();if(value instanceof String s)return Long.parseLong(s);throw bad("导入记录ID无效");}
    private static Long nullable(Object value){return value==null?null:number(value);}
    private static String text(Object value){return value instanceof byte[] b?new String(b,java.nio.charset.StandardCharsets.UTF_8):Objects.toString(value,"");}
    private static Instant instant(Object value){if(value instanceof Timestamp t)return t.toInstant();if(value instanceof LocalDateTime t)return t.toInstant(ZoneOffset.UTC);if(value instanceof Instant t)return t;throw bad("导入时间记录无效");}
    private static BusinessException bad(String message){return new BusinessException(ErrorCode.BAD_REQUEST,message);}
    private static BusinessException conflict(String message){return new BusinessException(ErrorCode.CONFLICT,message);}
}
