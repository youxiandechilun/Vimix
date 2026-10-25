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

/** 提交时冻结的媒体输入；供应商执行与复查均使用该快照。 */
@Mapper
public interface GenerationInputMapper {
    record InputRow(long stepId, String stage, long modelId, String prompt, int durationMs, int shotNo,
            Long inputObjectId, String inputKind, Long sourceCandidateId, String referenceObjectIds, Instant createdAt) {}

    @Insert("INSERT INTO task_media_input (step_id, stage, model_id, prompt, duration_ms, shot_no, input_object_id,"
            + " input_kind, source_candidate_id, reference_object_ids, created_at) VALUES (#{r.stepId}, #{r.stage},"
            + " #{r.modelId}, #{r.prompt}, #{r.durationMs}, #{r.shotNo}, #{r.inputObjectId}, #{r.inputKind},"
            + " #{r.sourceCandidateId}, #{r.referenceObjectIds}, #{r.createdAt})")
    int insert(@Param("r") InputRow row);

    @Select("SELECT step_id, stage, model_id, prompt, duration_ms, shot_no, input_object_id, input_kind,"
            + " source_candidate_id, reference_object_ids, created_at FROM task_media_input WHERE step_id = #{stepId}")
    Optional<InputRow> find(@Param("stepId") long stepId);

    /** 设计稿本身不可变；每次编辑生成新plan，按步骤关联读取既定画幅。 */
    @Select("SELECT JSON_UNQUOTE(JSON_EXTRACT(d.design_json,'$.aspectRatio')) FROM task_step s"
            + " JOIN plan_shot p ON p.id=s.shot_id JOIN image_design d ON d.plan_version_id=p.plan_version_id"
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
            + " WHERE (s.status = 'UNKNOWN' OR (s.status = 'QUEUED' AND t.status = 'UNKNOWN'))"
            + " AND s.step_type IN ('IMAGE','VIDEO','SPEECH')"
            + " AND b.status IN ('SETTLED','RELEASED') ORDER BY s.id LIMIT #{limit}")
    List<StepRow> closedUnknownSteps(@Param("limit") int limit);

    @Update("UPDATE task_step SET status = 'CANCELLED', error_code = 'RECONCILIATION_CLOSED',"
            + " error_message = '管理员已结束结果核实，未确认的结果不会重新提交', finished_at = #{now}"
            + " WHERE id = #{stepId} AND status IN ('UNKNOWN','QUEUED')")
    int closeUnknownStep(@Param("stepId") long stepId, @Param("now") Instant now);
}
