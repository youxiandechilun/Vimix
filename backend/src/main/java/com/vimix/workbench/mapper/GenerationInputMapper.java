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
            + " AND s.step_type IN ('IMAGE','VIDEO')"
            + " AND b.status IN ('SETTLED','RELEASED') ORDER BY s.id LIMIT #{limit}")
    List<StepRow> closedUnknownSteps(@Param("limit") int limit);

    @Update("UPDATE task_step SET status = 'CANCELLED', error_code = 'RECONCILIATION_CLOSED',"
            + " error_message = '管理员已结束结果核实，未确认的结果不会重新提交', finished_at = #{now}"
            + " WHERE id = #{stepId} AND status IN ('UNKNOWN','QUEUED')")
    int closeUnknownStep(@Param("stepId") long stepId, @Param("now") Instant now);
}
