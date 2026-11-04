package com.vimix.workbench.mapper;

import java.time.Instant;
import java.util.Optional;
import java.util.List;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.AutomapConstructor;

/** 提交时冻结的媒体输入；供应商执行与复查均使用该快照。 */
@Mapper
public interface GenerationInputMapper {
    record InputRow(long stepId, String stage, long modelId, String prompt, int durationMs, int shotNo,
            Long inputObjectId, String inputKind, Long sourceCandidateId, String referenceObjectIds, Instant createdAt,
            Long sourceStepId, String inputMode, String aspectRatio, String executionJson) {
        @AutomapConstructor
        public InputRow { }
        public InputRow(long stepId,String stage,long modelId,String prompt,int durationMs,int shotNo,
                Long inputObjectId,String inputKind,Long sourceCandidateId,String referenceObjectIds,Instant createdAt,
                Long sourceStepId,String inputMode,String aspectRatio) {
            this(stepId,stage,modelId,prompt,durationMs,shotNo,inputObjectId,inputKind,sourceCandidateId,referenceObjectIds,
                    createdAt,sourceStepId,inputMode,aspectRatio,null);
        }
        public InputRow(long stepId, String stage, long modelId, String prompt, int durationMs, int shotNo,
                Long inputObjectId, String inputKind, Long sourceCandidateId, String referenceObjectIds, Instant createdAt,
                Long sourceStepId, String inputMode) {
            this(stepId,stage,modelId,prompt,durationMs,shotNo,inputObjectId,inputKind,sourceCandidateId,
                    referenceObjectIds,createdAt,sourceStepId,inputMode,"9:16");
        }
        public InputRow(long stepId, String stage, long modelId, String prompt, int durationMs, int shotNo,
                Long inputObjectId, String inputKind, Long sourceCandidateId, String referenceObjectIds, Instant createdAt) {
            this(stepId,stage,modelId,prompt,durationMs,shotNo,inputObjectId,inputKind,sourceCandidateId,
                    referenceObjectIds,createdAt,null,"DIRECT","9:16");
        }
    }

    @Insert("INSERT INTO task_media_input (step_id, stage, model_id, prompt, duration_ms, shot_no, input_object_id,"
            + " input_kind, source_candidate_id, reference_object_ids, created_at, source_step_id, input_mode, aspect_ratio, execution_json) VALUES (#{r.stepId}, #{r.stage},"
            + " #{r.modelId}, #{r.prompt}, #{r.durationMs}, #{r.shotNo}, #{r.inputObjectId}, #{r.inputKind},"
            + " #{r.sourceCandidateId}, #{r.referenceObjectIds}, #{r.createdAt}, #{r.sourceStepId}, #{r.inputMode}, #{r.aspectRatio}, #{r.executionJson})")
    int insert(@Param("r") InputRow row);

    @Select("SELECT step_id, stage, model_id, prompt, duration_ms, shot_no, input_object_id, input_kind,"
            + " source_candidate_id, reference_object_ids, created_at, source_step_id, input_mode, aspect_ratio, execution_json FROM task_media_input WHERE step_id = #{stepId}")
    Optional<InputRow> find(@Param("stepId") long stepId);

    @Select("SELECT EXISTS(SELECT 1 FROM task_step s JOIN project_studio_video_binding b ON b.shot_id=s.shot_id"
            + " WHERE s.id=#{stepId} AND s.step_type='VIDEO')")
    boolean studioVideoShot(@Param("stepId") long stepId);

    record DependencyRow(long sourceStepId, String status, Long candidateId, Long objectId, String kind) {}

    /** 只允许同一任务、同一用户的较早步骤；绑定原步骤交付，绝不回退到别轮镜头候选。 */
    @Select("SELECT source.id AS source_step_id, source.status, c.id AS candidate_id, c.object_id, source.step_type AS kind"
            + " FROM task_media_input i JOIN task_step target ON target.id=i.step_id"
            + " JOIN business_task t ON t.id=target.task_id"
            + " JOIN task_step source ON source.id=i.source_step_id AND source.task_id=target.task_id AND source.step_no<target.step_no"
            + " LEFT JOIN candidate c ON c.step_id=source.id AND c.task_id=t.id AND c.user_id=t.user_id"
            + " AND c.kind=source.step_type WHERE i.step_id=#{stepId} AND t.user_id=#{userId} ORDER BY c.id LIMIT 1")
    Optional<DependencyRow> dependency(@Param("userId") long userId,@Param("stepId") long stepId);

    @Update("UPDATE task_media_input SET input_object_id=#{objectId}, input_kind='IMAGE', source_candidate_id=#{candidateId}"
            + " WHERE step_id=#{stepId} AND source_step_id=#{sourceStepId} AND input_object_id IS NULL")
    int bindDependency(@Param("stepId") long stepId,@Param("sourceStepId") long sourceStepId,
            @Param("candidateId") long candidateId,@Param("objectId") long objectId);

    @Select("SELECT c.object_id FROM task_media_input i JOIN task_step s ON s.id=i.step_id"
            + " JOIN business_task t ON t.id=s.task_id JOIN candidate c ON c.step_id=i.source_step_id"
            + " AND c.task_id=t.id AND c.user_id=t.user_id WHERE i.step_id=#{stepId} AND c.object_id IS NOT NULL")
    List<Long> dependencyObjectIds(@Param("stepId") long stepId);

    @Select("SELECT EXISTS(SELECT 1 FROM task_media_input i JOIN task_step s ON s.id=i.step_id"
            + " WHERE s.task_id=#{taskId} AND i.source_step_id IS NOT NULL)")
    boolean hasDependencies(@Param("taskId") long taskId);

    /** 没有前置依赖的直传任务在重启后也要恢复尚未提交的原步骤。 */
    @Select("SELECT t.id FROM business_task t WHERE t.task_type='GENERATE' AND t.idempotency_key LIKE 'generate:%:direct-video:%'"
            + " AND t.status IN ('QUEUED','RUNNING') AND EXISTS(SELECT 1 FROM task_step s WHERE s.task_id=t.id AND s.status='QUEUED')"
            + " AND NOT EXISTS(SELECT 1 FROM task_step s WHERE s.task_id=t.id AND s.status IN ('RUNNING','UNKNOWN')) ORDER BY t.id LIMIT #{limit}")
    List<Long> resumableDirectVideos(@Param("limit") int limit);

    /** 设定图只阻塞其身份后代；其他原批次未提交项允许在重启后继续，不受较早未知兄弟项阻塞。 */
    @Select("SELECT DISTINCT t.id FROM business_task t JOIN project_studio_plan p ON p.plan_id=t.plan_version_id"
            + " JOIN task_step s ON s.task_id=t.id JOIN task_media_input i ON i.step_id=s.id"
            + " LEFT JOIN task_step source ON source.id=i.source_step_id"
            + " WHERE t.task_type='GENERATE' AND t.status IN ('QUEUED','RUNNING','UNKNOWN') AND s.status='QUEUED'"
            + " AND (i.source_step_id IS NULL OR source.status IN ('SUCCEEDED','FAILED','CANCELLED'))"
            + " AND NOT EXISTS(SELECT 1 FROM task_step other WHERE other.task_id=t.id AND other.step_type<>'IMAGE')"
            + " ORDER BY t.id LIMIT #{limit}")
    List<Long> resumableStudioImages(@Param("limit") int limit);

    /** 重启或原任务复查完成后仅恢复未提交且依赖已结束的步骤。 */
    @Select("SELECT DISTINCT t.id FROM business_task t JOIN task_step s ON s.task_id=t.id"
            + " JOIN task_media_input i ON i.step_id=s.id LEFT JOIN task_step source ON source.id=i.source_step_id"
            + " WHERE t.task_type='GENERATE' AND t.status IN ('QUEUED','RUNNING','UNKNOWN') AND s.status='QUEUED'"
            + " AND (i.source_step_id IS NULL OR source.status IN ('SUCCEEDED','FAILED','CANCELLED'))"
            + " AND NOT EXISTS(SELECT 1 FROM task_step earlier WHERE earlier.task_id=t.id AND earlier.step_no<s.step_no"
            + " AND earlier.status IN ('QUEUED','RUNNING','UNKNOWN'))"
            + " AND EXISTS(SELECT 1 FROM task_step ds JOIN task_media_input di ON di.step_id=ds.id"
            + " WHERE ds.task_id=t.id AND di.source_step_id IS NOT NULL) ORDER BY t.id LIMIT #{limit}")
    List<Long> resumableTasks(@Param("limit") int limit);

    /** 设计稿本身不可变；每次编辑生成新plan，按步骤关联读取既定画幅。 */
    @Select("SELECT COALESCE(a.aspect_ratio,JSON_UNQUOTE(JSON_EXTRACT(d.design_json,'$.aspectRatio'))) FROM task_step s"
            + " JOIN plan_shot p ON p.id=s.shot_id LEFT JOIN image_design d ON d.plan_version_id=p.plan_version_id"
            + " LEFT JOIN project_studio_asset_plan_item a ON a.shot_id=p.id"
            + " WHERE s.id=#{stepId}")
    Optional<String> designAspectRatio(@Param("stepId") long stepId);

    record LegacyRecoveryInput(long stepId, String stage, Long modelId, String prompt, Integer durationMs,
            Integer shotNo) {}

    /** 普通一致性读取旧轮询所需输入，不按 project → task 锁序读取执行行。 */
    @Select("SELECT s.id AS step_id, CASE s.step_type WHEN 'IMAGE' THEN 'IMAGES' ELSE 'VIDEOS' END AS stage,"
            + " b.model_config_id AS model_id, p.prompt, p.duration_ms, p.shot_no"
            + " FROM task_step s JOIN business_task t ON t.id = s.task_id"
            + " LEFT JOIN task_authorization a ON a.task_id = t.id AND a.media_kind = s.step_type"
            + " LEFT JOIN billing_authorization b ON b.id = a.authorization_id AND b.user_id = t.user_id"
            + " LEFT JOIN plan_version v ON v.id = t.plan_version_id AND v.project_id = t.project_id"
            + " LEFT JOIN plan_shot p ON p.id = s.shot_id AND p.plan_version_id = v.id"
            + " WHERE t.project_id = #{projectId} AND t.user_id = #{userId} AND s.status = 'UNKNOWN'"
            + " AND s.step_type IN ('IMAGE','VIDEO') AND s.provider_task_id IS NOT NULL"
            + " AND (b.status IS NULL OR b.status NOT IN ('SETTLED','RELEASED'))"
            + " AND NOT EXISTS(SELECT 1 FROM task_media_input i WHERE i.step_id = s.id) ORDER BY s.id")
    List<LegacyRecoveryInput> legacyRecoveryInputs(@Param("userId") long userId, @Param("projectId") long projectId);

    @Select("SELECT EXISTS (SELECT 1 FROM task_media_input i JOIN task_step s ON s.id = i.step_id"
            + " JOIN business_task t ON t.id = s.task_id WHERE t.plan_version_id = #{planId}"
            + " AND t.task_type = 'GENERATE' AND i.stage = #{stage})")
    boolean stageSubmitted(@Param("planId") long planId, @Param("stage") String stage);

    /** 人工结束对账后的旧未知单位也要解除任务引用，不受供应商两天查询窗口限制。 */
    @Select("SELECT s.id, s.task_id, s.step_no, s.step_type, s.shot_id, s.status, s.provider_code,"
            + " s.provider_task_id, s.error_code, s.error_message, s.started_at, s.finished_at FROM task_step s"
            + " JOIN task_authorization a ON a.task_id = s.task_id AND a.media_kind = s.step_type"
            + " JOIN billing_authorization b ON b.id = a.authorization_id"
            + " JOIN business_task t ON t.id = s.task_id"
            + " WHERE (s.status = 'UNKNOWN' OR (s.status = 'QUEUED' AND t.status IN ('QUEUED','RUNNING','UNKNOWN')))"
            + " AND s.step_type IN ('IMAGE','VIDEO','SPEECH')"
            + " AND b.status IN ('SETTLED','RELEASED') ORDER BY s.id LIMIT #{limit}")
    List<StepRow> closedUnknownSteps(@Param("limit") int limit);

    @Update("UPDATE task_step SET status = 'CANCELLED', error_code = 'RECONCILIATION_CLOSED',"
            + " error_message = '管理员已结束结果核实，未确认的结果不会重新提交', finished_at = #{now}"
            + " WHERE id = #{stepId} AND status IN ('UNKNOWN','QUEUED')")
    int closeUnknownStep(@Param("stepId") long stepId, @Param("now") Instant now);
}
