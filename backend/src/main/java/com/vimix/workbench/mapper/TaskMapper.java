package com.vimix.workbench.mapper;

import com.vimix.common.web.GeneratedId;
import com.vimix.credit.model.SdkBillingModels.UnitRouteRow;
import com.vimix.workbench.model.WorkbenchRows.AgentUnitRow;
import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import com.vimix.workbench.model.WorkbenchRows.StepRow;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface TaskMapper {

    String COLUMNS = "id, user_id, project_id, message_id, task_type, status, idempotency_key, plan_version_id,"
            + " reference_video_id, authorization_id, model_config_id, price_version_id, progress_done, progress_total,"
            + " sdk_unit_id, sdk_run_id, error_code, error_message, is_dev, created_at, updated_at";
    String STEP_COLUMNS = "id, task_id, step_no, step_type, shot_id, status, provider_code, provider_task_id, error_code,"
            + " error_message, started_at, finished_at";
    String CANDIDATE_COLUMNS = "id, user_id, project_id, task_id, step_id, shot_no, kind, title, object_id, text_content,"
            + " status, selected_for_compose, is_dev, generated_at, expires_at";
    String UNIT_COLUMNS = "unit_id, user_id, task_id, project_id, purpose, token_hash, status, reference_video_id, creator_id,"
            + " saved_plan_id, saved_analysis_id, saved_rule_version_id, agent_message_id, sdk_run_id, cleaned, progress_text,"
            + " created_at, finished_at";

    @Select("SELECT " + COLUMNS + " FROM business_task WHERE id = #{id}")
    Optional<TaskRow> find(@Param("id") long id);

    /** 单元登记与准备阶段取消在同一任务行上串行。调用方先锁计费授权。 */
    @Select("SELECT " + COLUMNS + " FROM business_task WHERE id = #{id} FOR UPDATE")
    Optional<TaskRow> lockTask(@Param("id") long id);

    @Update("UPDATE business_task SET status = 'CANCELLED', error_code = 'PREPARATION_CANCELLED',"
            + " error_message = '已取消准备过程，文字模型未启动', updated_at = #{now}"
            + " WHERE id = #{id} AND user_id = #{userId} AND task_type = 'CHAT' AND status = 'RUNNING' AND sdk_unit_id IS NULL")
    int cancelChatPreparation(@Param("id") long id, @Param("userId") long userId, @Param("now") Instant now);

    @Update("UPDATE project_message SET status = 'CANCELLED', content = '已取消准备过程，文字模型未启动。已发出的音频转写仍可在用量中查看。'"
            + " WHERE id = #{messageId} AND role = 'AGENT' AND status = 'RUNNING'")
    int cancelPreparationMessage(@Param("messageId") long messageId);

    /** 重启后不自动重发准备阶段的音频；文字单元尚未创建时可安全释放文字预算。 */
    @Select("SELECT " + COLUMNS + " FROM business_task WHERE task_type = 'CHAT' AND status = 'RUNNING'"
            + " AND sdk_unit_id IS NULL")
    List<TaskRow> unstartedChats();

    @Select("SELECT " + COLUMNS + " FROM business_task WHERE user_id = #{userId} AND idempotency_key = #{key}")
    Optional<TaskRow> findByKey(@Param("userId") long userId, @Param("key") String key);

    @Select("SELECT " + COLUMNS + " FROM business_task WHERE project_id = #{projectId} ORDER BY id")
    List<TaskRow> byProject(@Param("projectId") long projectId);

    @Select("SELECT " + COLUMNS + " FROM business_task WHERE reference_video_id = #{videoId} AND task_type = 'ANALYSIS'"
            + " ORDER BY id DESC LIMIT 1")
    Optional<TaskRow> latestAnalysis(@Param("videoId") long referenceVideoId);

    @Select("SELECT " + COLUMNS + " FROM business_task WHERE user_id = #{userId} AND reference_video_id = #{videoId}"
            + " AND task_type = 'ANALYSIS' AND status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','UNKNOWN')"
            + " ORDER BY id DESC LIMIT 1")
    Optional<TaskRow> activeAnalysis(@Param("userId") long userId, @Param("videoId") long referenceVideoId);

    @Select("SELECT " + COLUMNS + " FROM business_task WHERE task_type IN ('ANALYSIS','DISTILL')"
            + " AND status IN ('QUEUED','RUNNING') AND sdk_unit_id IS NULL AND created_at < #{before}")
    List<TaskRow> interruptedAnalyses(@Param("before") Instant before);

    @Update("UPDATE business_task SET status = 'RUNNING', updated_at = #{now} WHERE id = #{id} AND status = 'QUEUED'")
    int claimQueued(@Param("id") long id, @Param("now") Instant now);

    /** 执行行的底层插入；业务创建通过 TaskCreationService 同时登记用户任务列表条目。 */
    @Insert("INSERT INTO business_task (user_id, project_id, message_id, task_type, status, idempotency_key, plan_version_id,"
            + " reference_video_id, authorization_id, model_config_id, price_version_id, progress_done, progress_total,"
            + " is_dev, created_at, updated_at) VALUES (#{t.userId}, #{t.projectId}, #{t.messageId}, #{t.taskType},"
            + " #{t.status}, #{t.idempotencyKey}, #{t.planVersionId}, #{t.referenceVideoId}, #{t.authorizationId},"
            + " #{t.modelConfigId}, #{t.priceVersionId}, #{t.progressDone}, #{t.progressTotal}, #{t.isDev}, #{now}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("t") TaskRow task, @Param("now") Instant now);

    @Update("UPDATE business_task SET status = #{status}, error_code = #{errorCode}, error_message = #{errorMessage},"
            + " updated_at = #{now} WHERE id = #{id}")
    int updateStatus(@Param("id") long id, @Param("status") String status, @Param("errorCode") String errorCode,
            @Param("errorMessage") String errorMessage, @Param("now") Instant now);

    @Update("UPDATE business_task SET progress_done = #{done}, progress_total = #{total}, updated_at = #{now} WHERE id = #{id}")
    int updateProgress(@Param("id") long id, @Param("done") int done, @Param("total") int total, @Param("now") Instant now);

    @Update("UPDATE business_task SET message_id = #{messageId}, sdk_unit_id = COALESCE(#{unitId}, sdk_unit_id),"
            + " sdk_run_id = COALESCE(#{runId}, sdk_run_id), authorization_id = COALESCE(#{authId}, authorization_id),"
            + " updated_at = #{now} WHERE id = #{id}")
    int link(@Param("id") long id, @Param("messageId") Long messageId, @Param("unitId") String unitId,
            @Param("runId") String runId, @Param("authId") Long authorizationId, @Param("now") Instant now);

    /** 结果未知、已有供应商任务号的媒体步骤（用于按原任务继续查询）。 */
    @Select("SELECT " + STEP_COLUMNS + " FROM task_step WHERE status = 'UNKNOWN' AND provider_task_id IS NOT NULL"
            + " AND step_type IN ('IMAGE','VIDEO') AND finished_at >= #{since} ORDER BY id LIMIT #{limit}")
    List<StepRow> unknownMediaSteps(@Param("since") Instant since, @Param("limit") int limit);

    @Select("SELECT " + STEP_COLUMNS + " FROM task_step WHERE task_id = #{taskId} ORDER BY step_no")
    List<StepRow> steps(@Param("taskId") long taskId);

    /** Account-wide active video capacity. UNKNOWN still occupies its original
     * provider operation; project/task status and missing provider IDs must not
     * hide it. Terminal steps and QUEUED submissions do not occupy capacity.
     */
    @Select("SELECT COUNT(*) FROM task_step s JOIN business_task t ON t.id=s.task_id"
            + " WHERE t.user_id=#{userId} AND s.step_type='VIDEO' AND s.status IN ('RUNNING','UNKNOWN')")
    long countOwnedActiveVideoSteps(@Param("userId") long userId);

    /** 调用方先锁计费授权、任务，再读取最新步骤，避免并发核实使用旧快照。 */
    @Select("SELECT " + STEP_COLUMNS + " FROM task_step WHERE task_id = #{taskId} ORDER BY step_no FOR UPDATE")
    List<StepRow> lockSteps(@Param("taskId") long taskId);

    @Insert("INSERT INTO task_step (task_id, step_no, step_type, shot_id, status, provider_code) VALUES"
            + " (#{taskId}, #{stepNo}, #{type}, #{shotId}, 'QUEUED', #{provider})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertStep(@Param("key") GeneratedId key, @Param("taskId") long taskId, @Param("stepNo") int stepNo,
            @Param("type") String stepType, @Param("shotId") Long shotId, @Param("provider") String providerCode);

    @Update("UPDATE task_step SET status = #{status}, provider_task_id = COALESCE(#{providerTaskId}, provider_task_id),"
            + " error_code = #{errorCode}, error_message = #{errorMessage},"
            + " started_at = COALESCE(started_at, IF(#{status} = 'RUNNING', #{now}, NULL)),"
            + " finished_at = IF(#{status} IN ('SUCCEEDED','FAILED','UNKNOWN','CANCELLED'), #{now}, finished_at) WHERE id = #{id}")
    int updateStep(@Param("id") long id, @Param("status") String status, @Param("providerTaskId") String providerTaskId,
            @Param("errorCode") String errorCode, @Param("errorMessage") String errorMessage, @Param("now") Instant now);

    /** 后续核实只补充证据，首次进入UNKNOWN的时间是截止依据，不随重试延后。 */
    @Update("UPDATE task_step SET provider_task_id=COALESCE(#{providerTaskId},provider_task_id),"
            + "error_code=#{errorCode},error_message=#{errorMessage} WHERE id=#{id} AND status='UNKNOWN'")
    int updateUnknownEvidence(@Param("id") long id,@Param("providerTaskId") String providerTaskId,
            @Param("errorCode") String errorCode,@Param("errorMessage") String errorMessage);

    @Update("UPDATE task_step SET status = #{status}, started_at = COALESCE(started_at, IF(#{status} = 'RUNNING', #{now}, NULL)),"
            + " finished_at = IF(#{status} = 'SUCCEEDED', #{now}, finished_at)"
            + " WHERE id = #{id} AND status IN ('QUEUED','RUNNING')")
    int advancePreparationStep(@Param("id") long id, @Param("status") String status, @Param("now") Instant now);

    @Select("SELECT " + CANDIDATE_COLUMNS + " FROM candidate WHERE task_id = #{taskId} ORDER BY id")
    List<CandidateRow> candidatesByTask(@Param("taskId") long taskId);

    @Select("SELECT " + CANDIDATE_COLUMNS + " FROM candidate WHERE id = #{id} AND user_id = #{userId}")
    Optional<CandidateRow> candidate(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT " + CANDIDATE_COLUMNS + " FROM candidate WHERE id = #{id} AND user_id = #{userId} FOR UPDATE")
    Optional<CandidateRow> lockCandidate(@Param("userId") long userId, @Param("id") long id);

    /** 由真实任务、步骤和方案关联确定镜头；禁止仅凭重复的 shot_no 推导。 */
    record CandidateContext(Long planVersionId, Long shotId) { }

    @Select("SELECT p.id AS plan_version_id, ps.id AS shot_id FROM candidate c"
            + " JOIN business_task t ON t.id = c.task_id AND t.user_id = c.user_id AND t.project_id = c.project_id"
            + " LEFT JOIN plan_version p ON p.id = t.plan_version_id AND p.project_id = c.project_id"
            + " LEFT JOIN task_step s ON s.id = c.step_id AND s.task_id = t.id"
            + " LEFT JOIN plan_shot ps ON ps.id = s.shot_id AND ps.plan_version_id = p.id"
            + " WHERE c.id = #{id} AND c.user_id = #{userId}")
    Optional<CandidateContext> candidateContext(@Param("userId") long userId, @Param("id") long id);

    @Update("UPDATE candidate SET status = 'DISCARDED', selected_for_compose = 0"
            + " WHERE id = #{id} AND user_id = #{userId} AND status = #{expected}")
    int discardCandidate(@Param("userId") long userId, @Param("id") long id, @Param("expected") String expected);

    @Update("UPDATE candidate SET status = 'AVAILABLE', selected_for_compose = 0"
            + " WHERE id = #{id} AND user_id = #{userId} AND status = 'DISCARDED' AND expires_at > #{now}")
    int restoreCandidate(@Param("userId") long userId, @Param("id") long id, @Param("now") Instant now);

    @Select("SELECT " + CANDIDATE_COLUMNS + " FROM candidate WHERE project_id = #{projectId} AND selected_for_compose = 1"
            + " AND status = 'AVAILABLE' AND kind = 'VIDEO' AND expires_at > #{now} ORDER BY shot_no, id")
    List<CandidateRow> selectedForCompose(@Param("projectId") long projectId, @Param("now") Instant now);

    @Insert("INSERT INTO candidate (user_id, project_id, task_id, step_id, shot_no, kind, title, object_id, text_content,"
            + " status, is_dev, generated_at, expires_at) VALUES (#{c.userId}, #{c.projectId}, #{c.taskId}, #{c.stepId},"
            + " #{c.shotNo}, #{c.kind}, #{c.title}, #{c.objectId}, #{c.textContent}, #{c.status}, #{c.isDev},"
            + " #{c.generatedAt}, #{c.expiresAt})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertCandidate(@Param("key") GeneratedId key, @Param("c") CandidateRow candidate);

    @Update("UPDATE candidate SET status = #{status} WHERE id = #{id} AND status = #{expected}")
    int transitionCandidate(@Param("id") long id, @Param("expected") String expected, @Param("status") String status);

    @Update("UPDATE candidate SET selected_for_compose = #{selected} WHERE id = #{id} AND status = 'AVAILABLE'")
    int selectCandidate(@Param("id") long id, @Param("selected") boolean selected);

    @Update("UPDATE candidate SET selected_for_compose = 0 WHERE project_id = #{projectId} AND shot_no = #{shotNo}"
            + " AND id <> #{keepId}")
    int unselectSiblings(@Param("projectId") long projectId, @Param("shotNo") int shotNo, @Param("keepId") long keepId);

    @Update("UPDATE candidate SET status = 'AVAILABLE' WHERE task_id = #{taskId} AND status = 'PENDING'")
    int publishCandidates(@Param("taskId") long taskId);

    @Select("SELECT " + CANDIDATE_COLUMNS + " FROM candidate WHERE status IN ('PENDING','AVAILABLE','DISCARDED') AND expires_at <= #{now}"
            + " LIMIT #{limit}")
    List<CandidateRow> expired(@Param("now") Instant now, @Param("limit") int limit);

    @Select("SELECT " + UNIT_COLUMNS + " FROM agent_unit WHERE unit_id = #{unitId}")
    Optional<AgentUnitRow> unit(@Param("unitId") String unitId);

    @Select("SELECT " + UNIT_COLUMNS + " FROM agent_unit WHERE unit_id = #{unitId} FOR UPDATE")
    Optional<AgentUnitRow> lockUnit(@Param("unitId") String unitId);

    @Select("SELECT " + UNIT_COLUMNS + " FROM agent_unit WHERE task_id = #{taskId} ORDER BY created_at DESC LIMIT 1")
    Optional<AgentUnitRow> unitByTask(@Param("taskId") long taskId);

    @Insert("INSERT INTO agent_unit (unit_id, user_id, task_id, project_id, purpose, token_hash, status, reference_video_id,"
            + " creator_id, agent_message_id, billing_model_code, billing_model, billing_adapter, billing_context_window,"
            + " billing_max_output_tokens, created_at) VALUES (#{u.unitId}, #{u.userId}, #{u.taskId}, #{u.projectId},"
            + " #{u.purpose}, #{u.tokenHash}, 'STARTING', #{u.referenceVideoId}, #{u.creatorId}, #{u.agentMessageId},"
            + " #{route.modelCode}, #{route.model}, #{route.adapter}, #{route.contextWindow}, #{route.maxOutputTokens}, #{now})")
    int insertUnit(@Param("u") AgentUnitRow unit, @Param("route") UnitRouteRow route, @Param("now") Instant now);

    @Update("UPDATE agent_unit SET status = #{status}, sdk_run_id = COALESCE(#{runId}, sdk_run_id), cleaned = #{cleaned},"
            + " finished_at = #{now} WHERE unit_id = #{unitId} AND (status IN ('STARTING','RUNNING')"
            + " OR (status = 'FAILED' AND EXISTS (SELECT 1 FROM business_task t WHERE t.id = agent_unit.task_id"
            + " AND t.status = 'UNKNOWN' AND t.error_code = 'UNIT_STALE')))")
    int finishUnit(@Param("unitId") String unitId, @Param("status") String status, @Param("runId") String runId,
            @Param("cleaned") boolean cleaned, @Param("now") Instant now);

    @Update("UPDATE agent_unit SET status = 'RUNNING' WHERE unit_id = #{unitId} AND status = 'STARTING'")
    int markUnitRunning(@Param("unitId") String unitId);

    @Update("UPDATE agent_unit SET progress_text = #{text} WHERE unit_id = #{unitId} AND status IN ('STARTING','RUNNING')")
    int unitProgress(@Param("unitId") String unitId, @Param("text") String text);

    @Update("UPDATE business_task SET updated_at = #{now} WHERE sdk_unit_id = #{unitId}"
            + " AND status IN ('QUEUED','RUNNING','UNKNOWN','CANCEL_REQUESTED')"
            + " AND EXISTS (SELECT 1 FROM agent_unit u WHERE u.unit_id = #{unitId} AND u.status IN ('STARTING','RUNNING'))")
    int touchUnitTask(@Param("unitId") String unitId, @Param("now") Instant now);

    @Update("UPDATE agent_unit SET status='CANCELLED',finished_at=COALESCE(finished_at,#{now}) WHERE unit_id=#{unitId} AND status='FAILED'")
    int stopWaitingUnit(@Param("unitId") String unitId, @Param("now") Instant now);

    @Update("UPDATE project_message SET status='FAILED' WHERE id=#{messageId} AND role='AGENT' AND status='RUNNING'")
    int stopWaitingMessage(@Param("messageId") long messageId);

    @Update("UPDATE agent_unit SET saved_plan_id = COALESCE(#{planId}, saved_plan_id),"
            + " saved_analysis_id = COALESCE(#{analysisId}, saved_analysis_id),"
            + " saved_rule_version_id = COALESCE(#{ruleVersionId}, saved_rule_version_id) WHERE unit_id = #{unitId}")
    int unitSaved(@Param("unitId") String unitId, @Param("planId") Long planId, @Param("analysisId") Long analysisId,
            @Param("ruleVersionId") Long ruleVersionId);

    @Select("SELECT " + UNIT_COLUMNS + " FROM agent_unit WHERE status IN ('STARTING','RUNNING') AND created_at < #{before}"
            + " AND EXISTS (SELECT 1 FROM business_task t WHERE t.id = agent_unit.task_id AND t.updated_at < #{before})")
    List<AgentUnitRow> staleUnits(@Param("before") Instant before);

    @Insert("INSERT INTO task_authorization (task_id, media_kind, authorization_id) VALUES (#{taskId}, #{kind}, #{authId})")
    int insertTaskAuthorization(@Param("taskId") long taskId, @Param("kind") String kind, @Param("authId") long authorizationId);

    @Select("SELECT authorization_id FROM task_authorization WHERE task_id = #{taskId} AND media_kind = #{kind}")
    Optional<Long> taskAuthorization(@Param("taskId") long taskId, @Param("kind") String kind);

    @Select("SELECT " + COLUMNS + " FROM business_task WHERE task_type IN ('GENERATE','REDO_SHOT','SPEECH')"
            + " AND (status IN ('QUEUED','RUNNING') OR (status='UNKNOWN' AND EXISTS (SELECT 1 FROM task_step s"
            + " WHERE s.task_id=business_task.id AND s.status IN ('QUEUED','RUNNING'))))")
    List<TaskRow> unfinishedGeneration();
}
