package com.vimix.workbench.mapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import org.apache.ibatis.annotations.*;

@Mapper
public interface AutomaticVideoRepairMapper {
    record Root(long rootTaskId,long userId,long projectId,long rootPlanId,String stage,long maxMicro,long spentMicro,String state,
            String canvasRevision,String audioFingerprint,String modelsJson,long textModelId,long textPriceVersionId,String reasoningEffort,
            int attemptNo,String errorMessage,Instant createdAt,Instant updatedAt) { }
    record Attempt(long rootTaskId,int attemptNo,String state,Long planTaskId,Long correctedPlanId,Long generationTaskId,Long composeTaskId,
            String contextJson,String errorMessage,Instant createdAt,Instant updatedAt) { }
    @Select("SELECT * FROM automatic_video_repair WHERE root_task_id=#{id}") Optional<Root> find(long id);
    @Select("SELECT * FROM automatic_video_repair WHERE root_task_id=#{id} FOR UPDATE") Optional<Root> lock(long id);
    @Select("SELECT * FROM automatic_video_repair WHERE state IN ('WATCHING','PLANNING','SUBMITTING','GENERATING') ORDER BY updated_at LIMIT 20") List<Root> pending();
    @Insert("INSERT INTO automatic_video_repair VALUES(#{r.rootTaskId},#{r.userId},#{r.projectId},#{r.rootPlanId},#{r.stage},#{r.maxMicro},#{r.spentMicro},#{r.state},#{r.canvasRevision},#{r.audioFingerprint},#{r.modelsJson},#{r.textModelId},#{r.textPriceVersionId},#{r.reasoningEffort},#{r.attemptNo},#{r.errorMessage},#{r.createdAt},#{r.updatedAt})") int insert(@Param("r") Root root);
    @Update("UPDATE automatic_video_repair SET state=#{state},spent_micro=#{spent},attempt_no=#{attempt},error_message=#{error},updated_at=#{now} WHERE root_task_id=#{root}")
    int updateRoot(@Param("root")long root,@Param("state")String state,@Param("spent")long spent,@Param("attempt")int attempt,@Param("error")String error,@Param("now")Instant now);
    @Select("SELECT * FROM automatic_video_repair_attempt WHERE root_task_id=#{root} AND attempt_no=#{attempt}") Optional<Attempt> attempt(@Param("root")long root,@Param("attempt")int attempt);
    @Select("SELECT * FROM automatic_video_repair_attempt WHERE plan_task_id=#{id}") Optional<Attempt> byPlanTask(long id);
    @Select("SELECT * FROM automatic_video_repair_attempt WHERE corrected_plan_id=#{id}") Optional<Attempt> byCorrectedPlan(long id);
    @Select("SELECT * FROM automatic_video_repair_attempt WHERE generation_task_id=#{id}") Optional<Attempt> byGeneration(long id);
    @Select("SELECT context_json FROM automatic_video_repair_attempt WHERE plan_task_id=#{id}") String contextForPlanTask(long id);
    @Select("SELECT context_json FROM automatic_video_repair_attempt WHERE corrected_plan_id=#{id}") String contextForCorrectedPlan(long id);
    default boolean isRepairPlanTask(long id){return contextForPlanTask(id)!=null;}
    @Insert("INSERT INTO automatic_video_repair_attempt VALUES(#{a.rootTaskId},#{a.attemptNo},#{a.state},#{a.planTaskId},#{a.correctedPlanId},#{a.generationTaskId},#{a.composeTaskId},#{a.contextJson},#{a.errorMessage},#{a.createdAt},#{a.updatedAt})") int insertAttempt(@Param("a")Attempt attempt);
    @Update("UPDATE automatic_video_repair_attempt SET plan_task_id=#{task},updated_at=#{now} WHERE root_task_id=#{root} AND attempt_no=#{attempt} AND (plan_task_id IS NULL OR plan_task_id=#{task})")
    int attachPlanTask(@Param("root")long root,@Param("attempt")int attempt,@Param("task")long task,@Param("now")Instant now);
    @Update("UPDATE automatic_video_repair_attempt SET corrected_plan_id=#{plan},updated_at=#{now} WHERE root_task_id=#{root} AND attempt_no=#{attempt} AND (corrected_plan_id IS NULL OR corrected_plan_id=#{plan})")
    int attachCorrectedPlan(@Param("root")long root,@Param("attempt")int attempt,@Param("plan")long plan,@Param("now")Instant now);
    @Update("UPDATE automatic_video_repair_attempt SET context_json=#{context},updated_at=#{now} WHERE root_task_id=#{root} AND attempt_no=#{attempt} AND state='PLANNING' AND corrected_plan_id IS NULL AND generation_task_id IS NULL")
    int updateAttemptContext(@Param("root")long root,@Param("attempt")int attempt,@Param("context")String context,@Param("now")Instant now);
    @Update("UPDATE automatic_video_repair_attempt SET generation_task_id=#{task},state='GENERATING',updated_at=#{now} WHERE root_task_id=#{root} AND attempt_no=#{attempt} AND (generation_task_id IS NULL OR generation_task_id=#{task})")
    int attachGeneration(@Param("root")long root,@Param("attempt")int attempt,@Param("task")long task,@Param("now")Instant now);
    @Update("UPDATE automatic_video_repair_attempt SET compose_task_id=#{task},updated_at=#{now} WHERE root_task_id=#{root} AND attempt_no=#{attempt}") int attachCompose(@Param("root")long root,@Param("attempt")int attempt,@Param("task")long task,@Param("now")Instant now);
    @Update("UPDATE automatic_video_repair_attempt SET state=#{state},error_message=#{error},updated_at=#{now} WHERE root_task_id=#{root} AND attempt_no=#{attempt}") int updateAttempt(@Param("root")long root,@Param("attempt")int attempt,@Param("state")String state,@Param("error")String error,@Param("now")Instant now);
    String SOURCE_AUTHS="SELECT authorization_id FROM task_authorization WHERE task_id=#{task} UNION SELECT authorization_id FROM generation_quality_review WHERE task_id=#{task}";
    @Select("SELECT "+com.vimix.credit.mapper.BillingMapper.AUTH_COLUMNS+" FROM billing_authorization WHERE id IN ("+SOURCE_AUTHS+") ORDER BY id") List<AuthorizationRow> sourceAuthorizations(@Param("task")long task);
    @Select("SELECT DISTINCT a.* FROM billing_authorization a WHERE a.id IN (SELECT authorization_id FROM task_authorization WHERE task_id=#{root} OR task_id IN(SELECT generation_task_id FROM automatic_video_repair_attempt WHERE root_task_id=#{root}))"
            +" OR a.id IN(SELECT authorization_id FROM generation_quality_review WHERE task_id=#{root} OR task_id IN(SELECT generation_task_id FROM automatic_video_repair_attempt WHERE root_task_id=#{root}))"
            +" OR a.id IN(SELECT t.authorization_id FROM business_task t JOIN automatic_video_repair_attempt r ON r.plan_task_id=t.id WHERE r.root_task_id=#{root}) ORDER BY a.id") List<AuthorizationRow> chainAuthorizations(@Param("root")long root);
    @Select("SELECT t.* FROM business_task t JOIN agent_unit u ON u.task_id=t.id WHERE u.saved_plan_id=#{plan} AND u.user_id=#{user} AND t.user_id=#{user} AND t.task_type='CHAT' AND t.status='SUCCEEDED' ORDER BY t.id DESC LIMIT 1") Optional<TaskRow> sourceText(@Param("user")long user,@Param("plan")long plan);
    @Select("SELECT transcription_json FROM agent_unit WHERE task_id=#{task} AND user_id=#{user} ORDER BY created_at DESC LIMIT 1") String analysisEvidence(@Param("user")long user,@Param("task")long task);
    @Select("SELECT policy_json FROM generation_quality_review WHERE task_id=#{task} ORDER BY step_id LIMIT 1") String reviewPolicy(long task);
    @Select("SELECT saved_plan_id FROM agent_unit WHERE user_id=#{user} AND task_id=#{task} AND saved_plan_id IS NOT NULL ORDER BY created_at DESC LIMIT 1") Long savedPlanTask(@Param("user")long user,@Param("task")long task);
    @Select("SELECT COUNT(*) FROM project_element_binding b JOIN business_task t ON t.id=#{task} AND t.project_id=b.project_id WHERE b.updated_at>t.created_at") long changedLegacyBindings(long task);
    @Select("SELECT JSON_OBJECT('id',id,'content',content,'payload',CAST(payload_json AS JSON)) FROM project_message WHERE project_id=#{project} AND role='USER' ORDER BY id DESC LIMIT 1") String latestUserInput(long project);
    @Select("SELECT COUNT(*) FROM sdk_billing_call WHERE authorization_id=#{auth} AND status IN ('RESERVED','UNKNOWN')") long unsafeSdk(long auth);
    @Select("SELECT COUNT(*) FROM usage_call WHERE authorization_id=#{auth} AND integrity NOT IN ('COMPLETE','WAIVED')") long unsafeUsage(long auth);
    @Select("SELECT COUNT(*) FROM media_delivery_unit WHERE authorization_id=#{auth} AND status='UNKNOWN'") long unsafeMedia(long auth);
    @Select("SELECT JSON_OBJECT('settings',(SELECT JSON_OBJECT('revision',revision,'volume',original_volume) FROM project_audio_settings WHERE project_id=#{project}),"
            +"'tracks',(SELECT JSON_ARRAYAGG(JSON_OBJECT('id',track_id,'object',object_id,'sourceStart',source_start_ms,'sourceEnd',source_end_ms,'start',project_start_ms,'end',project_end_ms,'volume',volume,'loop',loop_audio,'muted',muted,'subtitles',subtitles,'fadeIn',fade_in_ms,'fadeOut',fade_out_ms,'sort',sort_no)) FROM (SELECT * FROM project_audio_track WHERE project_id=#{project} ORDER BY sort_no,track_id LIMIT 18446744073709551615) ordered_tracks),"
            +"'reference',(SELECT JSON_OBJECT('id',r.id,'object',o.id,'sha',o.sha256,'duration',o.duration_ms) FROM project p JOIN reference_video r ON r.id=p.reference_video_id AND r.user_id=p.user_id LEFT JOIN storage_object o ON o.id=r.media_object_id WHERE p.id=#{project}))") String audioState(long project);
    @Select("SELECT CONCAT(c.id,':',c.updated_at,':',c.base_url) FROM model_config m JOIN model_connection c ON c.id=m.connection_id WHERE m.id=#{model}") String connectionVersion(long model);
}
