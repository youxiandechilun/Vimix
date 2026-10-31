package com.vimix.workbench.mapper;

import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.model.WorkbenchRows.MessageRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
import com.vimix.workbench.model.WorkbenchRows.RepeatConfigRow;
import com.vimix.workbench.model.WorkbenchRows.SelectionRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ProjectMapper {

    String COLUMNS = "id, user_id, creator_id, mode, replace_mode, title, status, reference_video_id, rule_version_id,"
            + " draft_text, text_model_id, reasoning_effort, created_at, updated_at, workspace";
    String MESSAGE_COLUMNS = "id, project_id, role, kind, content, payload_json, client_message_id, status, created_at";

    @Select("SELECT " + COLUMNS + " FROM project WHERE id = #{id} AND user_id = #{userId}")
    Optional<ProjectRow> find(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT user_id FROM project WHERE id=#{id}")
    Optional<Long> projectOwner(@Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM project WHERE id = #{id} FOR UPDATE")
    Optional<ProjectRow> lock(@Param("id") long id);

    default List<ProjectRow> list(long userId) { return listScoped(userId, "WORKBENCH"); }

    @Select("SELECT " + COLUMNS + " FROM project WHERE user_id = #{userId} AND workspace=#{workspace}"
            + " AND NOT EXISTS(SELECT 1 FROM project_archive a WHERE a.project_id = project.id)"
            + " ORDER BY updated_at DESC, id DESC LIMIT 200")
    List<ProjectRow> listScoped(@Param("userId") long userId, @Param("workspace") String workspace);

    String MANAGE_FILTER = " WHERE user_id = #{userId} AND workspace='STUDIO'"
            + " AND <choose><when test='archived'>EXISTS</when><otherwise>NOT EXISTS</otherwise></choose>"
            + " (SELECT 1 FROM project_archive a WHERE a.project_id=project.id AND a.user_id=project.user_id)"
            + "<if test='keyword != null'> AND LOCATE(#{keyword}, title) &gt; 0</if>";

    @Select("<script>SELECT " + COLUMNS + " FROM project" + MANAGE_FILTER
            + " ORDER BY updated_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<ProjectRow> manage(@Param("userId") long userId, @Param("archived") boolean archived,
            @Param("keyword") String keyword, @Param("limit") int limit, @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*) FROM project" + MANAGE_FILTER + "</script>")
    long manageCount(@Param("userId") long userId, @Param("archived") boolean archived,
            @Param("keyword") String keyword);

    @Update("UPDATE project SET title=#{title}, updated_at=#{now} WHERE id=#{id} AND user_id=#{userId}")
    int rename(@Param("userId") long userId, @Param("id") long id, @Param("title") String title,
            @Param("now") Instant now);

    @Insert("INSERT INTO project (user_id, creator_id, mode, replace_mode, title, status, reference_video_id,"
            + " rule_version_id, created_at, updated_at, workspace) VALUES (#{p.userId}, #{p.creatorId}, #{p.mode}, #{p.replaceMode},"
            + " #{p.title}, 'DRAFT', #{p.referenceVideoId}, #{p.ruleVersionId}, #{now}, #{now}, #{p.workspace})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("p") ProjectRow project, @Param("now") Instant now);

    @Update("UPDATE project SET creator_id = #{p.creatorId}, mode = #{p.mode}, replace_mode = #{p.replaceMode},"
            + " title = #{p.title}, reference_video_id = #{p.referenceVideoId}, rule_version_id = #{p.ruleVersionId},"
            + " updated_at = #{now} WHERE id = #{p.id} AND user_id = #{p.userId}")
    int updateSetup(@Param("p") ProjectRow project, @Param("now") Instant now);

    @Update("UPDATE project SET draft_text = #{draft}, updated_at = updated_at WHERE id = #{id} AND user_id = #{userId}")
    int updateDraft(@Param("userId") long userId, @Param("id") long id, @Param("draft") String draft);

    @Update("UPDATE project SET text_model_id = #{modelId}, reasoning_effort = #{effort} WHERE id = #{id} AND user_id = #{userId}")
    int updateTextModel(@Param("userId") long userId, @Param("id") long id, @Param("modelId") Long modelId,
            @Param("effort") String effort);

    @Update("UPDATE project SET status = #{status}, updated_at = #{now} WHERE id = #{id}")
    int updateStatus(@Param("id") long id, @Param("status") String status, @Param("now") Instant now);

    @Update("UPDATE project SET updated_at = #{now} WHERE id = #{id}")
    int touch(@Param("id") long id, @Param("now") Instant now);

    /** 普通一致性读取不获取执行依赖行锁，避免与完成回调的 task → project 锁序互相等待。 */
    @Select("SELECT (EXISTS(SELECT 1 FROM business_task t WHERE t.project_id = #{id} AND t.user_id = #{userId}"
            + " AND (t.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED')"
            + " OR (t.status = 'UNKNOWN' AND t.error_code = 'UNIT_STALE')))"
            + " OR EXISTS(SELECT 1 FROM task_step s JOIN business_task t ON t.id = s.task_id"
            + " WHERE t.project_id = #{id} AND t.user_id = #{userId}"
            + " AND s.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED'))"
            + " OR EXISTS(SELECT 1 FROM agent_unit u JOIN business_task t ON t.id = u.task_id"
            + " WHERE t.project_id = #{id} AND t.user_id = #{userId} AND u.status IN ('STARTING','RUNNING'))"
            + " OR EXISTS(SELECT 1 FROM automatic_video_run a JOIN business_task t ON t.id=a.task_id"
            + " WHERE a.project_id=#{id} AND a.user_id=#{userId} AND t.status='SUCCEEDED'"
            + " AND a.state IN ('WAITING','COMPOSING'))"
            + " OR EXISTS(SELECT 1 FROM project_message m WHERE m.project_id = #{id}"
            + " AND m.role = 'AGENT' AND m.status = 'RUNNING'))")
    boolean hasUnfinishedWork(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT EXISTS(SELECT 1 FROM automatic_video_run a WHERE a.project_id=#{projectId} AND a.user_id=#{userId}"
            + " AND a.state='FAILED' AND NOT EXISTS(SELECT 1 FROM generation_continuation g WHERE g.source_task_id=a.task_id))"
            + " OR EXISTS(SELECT 1 FROM business_task t WHERE t.project_id=#{projectId} AND t.user_id=#{userId}"
            + " AND (t.status='UNKNOWN' OR EXISTS(SELECT 1 FROM task_step s WHERE s.task_id=t.id AND s.status='UNKNOWN')))")
    boolean hasPausedGeneration(@Param("userId") long userId,@Param("projectId") long projectId);

    /** 已冻结且全终止的配音/内容验收暂停允许新文字方案修正；不放行原媒体重提或UNKNOWN。 */
    @Select("SELECT EXISTS(SELECT 1 FROM automatic_video_run a WHERE a.project_id=#{projectId} AND a.user_id=#{userId}"
            + " AND a.state='FAILED' AND NOT EXISTS(SELECT 1 FROM generation_continuation g WHERE g.source_task_id=a.task_id)"
            + " AND NOT EXISTS(SELECT 1 FROM business_task source WHERE source.id=a.task_id"
            + " AND source.project_id=a.project_id AND source.user_id=a.user_id"
            + " AND source.error_code IN ('AUDIO_TIMING_BLOCKED','VIDEO_QUALITY_BLOCKED') AND source.status IN ('PARTIAL','FAILED')"
            + " AND EXISTS(SELECT 1 FROM task_step s WHERE s.task_id=source.id)"
            + " AND NOT EXISTS(SELECT 1 FROM task_step s LEFT JOIN task_media_input i ON i.step_id=s.id"
            + " WHERE s.task_id=source.id AND (s.status NOT IN ('SUCCEEDED','FAILED','CANCELLED') OR i.step_id IS NULL))))"
            + " OR EXISTS(SELECT 1 FROM business_task t WHERE t.project_id=#{projectId} AND t.user_id=#{userId}"
            + " AND (t.status='UNKNOWN' OR EXISTS(SELECT 1 FROM task_step s WHERE s.task_id=t.id AND s.status='UNKNOWN')))")
    boolean hasPausedGenerationBlockingPlan(@Param("userId") long userId,@Param("projectId") long projectId);

    @Select("SELECT "+TaskMapper.COLUMNS+" FROM business_task source WHERE source.project_id=#{projectId} AND source.user_id=#{userId}"
            + " AND source.error_code='VIDEO_QUALITY_BLOCKED' AND source.status IN ('PARTIAL','FAILED')"
            + " AND EXISTS(SELECT 1 FROM task_step s WHERE s.task_id=source.id)"
            + " AND NOT EXISTS(SELECT 1 FROM task_step s LEFT JOIN task_media_input i ON i.step_id=s.id"
            + " WHERE s.task_id=source.id AND (s.status NOT IN ('SUCCEEDED','FAILED','CANCELLED') OR i.step_id IS NULL))"
            + " ORDER BY source.id DESC LIMIT 6")
    List<com.vimix.workbench.model.WorkbenchRows.TaskRow> correctableQualityRuns(@Param("userId") long userId,@Param("projectId") long projectId);

    @Select("SELECT EXISTS(SELECT 1 FROM business_task t WHERE t.project_id=#{projectId} AND t.user_id=#{userId}"
            + " AND t.task_type IN ('GENERATE','REDO_SHOT','COMPOSE') AND t.status IN ('QUEUED','RUNNING','UNKNOWN','CANCEL_REQUESTED'))"
            + " OR EXISTS(SELECT 1 FROM automatic_video_run a WHERE a.project_id=#{projectId} AND a.user_id=#{userId}"
            + " AND a.state IN ('WAITING','COMPOSING'))")
    boolean hasActiveMediaGeneration(@Param("userId") long userId,@Param("projectId") long projectId);

    @Delete("DELETE FROM project WHERE id = #{id} AND user_id = #{userId}")
    int delete(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT project_id, item_type, item_id FROM project_selection WHERE project_id = #{projectId} ORDER BY created_at")
    List<SelectionRow> selections(@Param("projectId") long projectId);

    @Insert("INSERT IGNORE INTO project_selection (project_id, item_type, item_id, created_at)"
            + " VALUES (#{projectId}, #{type}, #{itemId}, #{now})")
    int addSelection(@Param("projectId") long projectId, @Param("type") String type, @Param("itemId") long itemId,
            @Param("now") Instant now);

    @Delete("DELETE FROM project_selection WHERE project_id = #{projectId} AND item_type = #{type} AND item_id = #{itemId}")
    int removeSelection(@Param("projectId") long projectId, @Param("type") String type, @Param("itemId") long itemId);

    @Delete("DELETE FROM project_selection WHERE project_id = #{projectId} AND item_type = 'RULE'")
    int clearRuleSelections(@Param("projectId") long projectId);

    @Update("UPDATE project SET rule_version_id = #{versionId}, updated_at = #{now} WHERE id = #{projectId}")
    int updateRuleSelection(@Param("projectId") long projectId, @Param("versionId") Long versionId, @Param("now") Instant now);

    @Update("UPDATE project SET reference_video_id = #{referenceId}, updated_at = #{now} WHERE id = #{projectId}")
    int updateReferenceSelection(@Param("projectId") long projectId, @Param("referenceId") Long referenceId, @Param("now") Instant now);

    record RuleSelectionTarget(Long creatorId, String status) { }

    @Select("SELECT r.creator_id, v.status FROM creator_rule_version v JOIN creator_rule r ON r.id = v.rule_id"
            + " WHERE v.id = #{versionId} AND r.user_id = #{userId}")
    Optional<RuleSelectionTarget> ruleSelectionTarget(@Param("userId") long userId, @Param("versionId") long versionId);

    record AnalysisSelectionTarget(long referenceVideoId, Long creatorId) { }

    @Select("SELECT a.reference_video_id, r.creator_id FROM video_analysis a"
            + " JOIN reference_video r ON r.id = a.reference_video_id"
            + " WHERE a.id = #{analysisId} AND a.user_id = #{userId} AND r.user_id = #{userId} AND a.deleted_at IS NULL")
    Optional<AnalysisSelectionTarget> analysisSelectionTarget(@Param("userId") long userId, @Param("analysisId") long analysisId);

    @Select("SELECT id FROM asset_profile WHERE id = #{profileId} AND user_id = #{userId} FOR SHARE")
    Optional<Long> profileSelectionTarget(@Param("userId") long userId, @Param("profileId") long profileId);

    @Select("SELECT " + MESSAGE_COLUMNS + " FROM project_message WHERE project_id = #{projectId}"
            + " AND NOT EXISTS(SELECT 1 FROM business_task t JOIN project_studio_plan sp ON sp.plan_id=t.plan_version_id WHERE t.message_id=project_message.id OR project_message.client_message_id=CONCAT('automatic-video-paused:',t.id) OR project_message.client_message_id=CONCAT('video-quality-paused:',t.id))"
            + " ORDER BY id DESC LIMIT #{limit}")
    List<MessageRow> recentMessages(@Param("projectId") long projectId, @Param("limit") int limit);

    @Select("SELECT " + MESSAGE_COLUMNS + " FROM project_message WHERE project_id = #{projectId} ORDER BY id DESC LIMIT #{limit}")
    List<MessageRow> recentStudioMessages(@Param("projectId") long projectId, @Param("limit") int limit);

    @Select("SELECT " + MESSAGE_COLUMNS + " FROM project_message WHERE project_id=#{projectId}"
            + " AND EXISTS(SELECT 1 FROM business_task t JOIN project_studio_plan sp ON sp.plan_id=t.plan_version_id"
            + " WHERE t.project_id=#{projectId} AND t.message_id=project_message.id AND sp.workshop='MEDIA') ORDER BY id DESC LIMIT #{limit}")
    List<MessageRow> recentMediaMessages(@Param("projectId") long projectId,@Param("limit") int limit);

    @Select("SELECT " + MESSAGE_COLUMNS + " FROM project_message WHERE id = #{id}")
    Optional<MessageRow> message(@Param("id") long id);

    @Select("SELECT " + MESSAGE_COLUMNS + " FROM project_message WHERE project_id = #{projectId} AND client_message_id = #{clientId}")
    Optional<MessageRow> messageByClientId(@Param("projectId") long projectId, @Param("clientId") String clientMessageId);

    @Insert("INSERT INTO project_message (project_id, role, kind, content, client_message_id, status, created_at)"
            + " VALUES (#{projectId}, 'AGENT', 'NOTICE', #{content}, #{key}, 'DONE', #{now})"
            + " ON DUPLICATE KEY UPDATE client_message_id = client_message_id")
    int insertNoticeOnce(@Param("projectId") long projectId, @Param("key") String noticeKey,
            @Param("content") String content, @Param("now") Instant now);

    @Insert("INSERT INTO project_message (project_id, role, kind, content, payload_json, client_message_id, status, created_at)"
            + " VALUES (#{projectId}, #{role}, #{kind}, #{content}, #{payload}, #{clientId}, #{status}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertMessage(@Param("key") GeneratedId key, @Param("projectId") long projectId, @Param("role") String role,
            @Param("kind") String kind, @Param("content") String content, @Param("payload") String payloadJson,
            @Param("clientId") String clientMessageId, @Param("status") String status, @Param("now") Instant now);

    @Update("UPDATE project_message SET content = #{content}, status = #{status}, payload_json = COALESCE(#{payload}, payload_json)"
            + " WHERE id = #{id}")
    int updateMessage(@Param("id") long id, @Param("content") String content, @Param("status") String status,
            @Param("payload") String payloadJson);

    /** Received public text is durable while the task runs; this cannot change a terminal result or charge anything. */
    @Update("UPDATE project_message m JOIN business_task t ON t.id=#{taskId} AND t.message_id=m.id"
            + " JOIN agent_unit u ON u.unit_id=#{unitId} AND u.task_id=t.id AND u.user_id=t.user_id"
            + " SET m.content=#{content} WHERE m.id=#{messageId} AND m.project_id=#{projectId}"
            + " AND t.project_id=#{projectId} AND t.user_id=#{userId} AND t.task_type='CHAT' AND t.status='RUNNING'"
            + " AND m.role='AGENT' AND m.kind='TEXT' AND m.status='RUNNING' AND u.agent_message_id=m.id"
            + " AND u.project_id=t.project_id AND u.purpose='CHAT' AND u.status IN ('STARTING','RUNNING')"
            + " AND m.content<>#{content}")
    int updateRunningChatContent(@Param("unitId") String unitId, @Param("taskId") long taskId,
            @Param("messageId") long messageId, @Param("projectId") long projectId, @Param("userId") long userId,
            @Param("content") String content);

    /** Public process snapshots may survive cancellation requests, but can never rewrite a terminal message. */
    @Update("UPDATE project_message m JOIN business_task t ON t.id=#{taskId} AND t.message_id=m.id"
            + " JOIN agent_unit u ON u.unit_id=#{unitId} AND u.task_id=t.id AND u.user_id=t.user_id"
            + " SET m.content=IF(#{content}='',m.content,#{content}),"
            + " m.payload_json=IF(#{process} IS NULL,m.payload_json,"
            + " JSON_SET(COALESCE(m.payload_json,JSON_OBJECT()),'$.chatProcess',CAST(#{process} AS JSON)))"
            + " WHERE m.id=#{messageId} AND m.project_id=#{projectId} AND t.project_id=#{projectId} AND t.user_id=#{userId}"
            + " AND t.task_type='CHAT' AND t.status IN ('RUNNING','CANCEL_REQUESTED')"
            + " AND m.role='AGENT' AND m.kind='TEXT' AND m.status='RUNNING' AND u.agent_message_id=m.id"
            + " AND u.project_id=t.project_id AND u.purpose='CHAT' AND u.status IN ('STARTING','RUNNING')"
            + " AND ((#{content}<>'' AND m.content<>#{content}) OR (#{process} IS NOT NULL"
            + " AND NOT (JSON_EXTRACT(m.payload_json,'$.chatProcess') <=> CAST(#{process} AS JSON))))")
    int updateRunningChatPreview(@Param("unitId") String unitId, @Param("taskId") long taskId,
            @Param("messageId") long messageId, @Param("projectId") long projectId, @Param("userId") long userId,
            @Param("content") String content, @Param("process") String process);

    @Select("SELECT project_id, enabled, plan_version_id, image_model_id, video_model_id, max_micro, pause_on_missing_asset,"
            + " pause_on_capability_change, updated_at FROM repeat_config WHERE project_id = #{projectId}")
    Optional<RepeatConfigRow> repeatConfig(@Param("projectId") long projectId);

    @Insert("INSERT INTO repeat_config (project_id, enabled, plan_version_id, image_model_id, video_model_id, max_micro,"
            + " pause_on_missing_asset, pause_on_capability_change, updated_at) VALUES (#{c.projectId}, #{c.enabled},"
            + " #{c.planVersionId}, #{c.imageModelId}, #{c.videoModelId}, #{c.maxMicro}, #{c.pauseOnMissingAsset},"
            + " #{c.pauseOnCapabilityChange}, #{now}) ON DUPLICATE KEY UPDATE enabled = VALUES(enabled),"
            + " plan_version_id = VALUES(plan_version_id), image_model_id = VALUES(image_model_id),"
            + " video_model_id = VALUES(video_model_id), max_micro = VALUES(max_micro),"
            + " pause_on_missing_asset = VALUES(pause_on_missing_asset),"
            + " pause_on_capability_change = VALUES(pause_on_capability_change), updated_at = VALUES(updated_at)")
    int upsertRepeatConfig(@Param("c") RepeatConfigRow config, @Param("now") Instant now);
}
