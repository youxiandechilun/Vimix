package com.vimix.workbench.mapper;

import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.model.ProjectConversationModels.ArchiveRow;
import com.vimix.workbench.model.ProjectConversationModels.ArchivedChat;
import com.vimix.workbench.model.ProjectConversationModels.ForkRequestRow;
import com.vimix.workbench.model.WorkbenchRows.MessageRow;
import com.vimix.workbench.model.WorkbenchRows.ProjectRow;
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
public interface ProjectConversationMapper {
    @Select("SELECT project_id, user_id, archived_at FROM project_archive WHERE project_id = #{id} AND user_id = #{userId}")
    Optional<ArchiveRow> archive(@Param("userId") long userId, @Param("id") long id);

    @Insert("INSERT INTO project_archive (project_id, user_id, archived_at) VALUES (#{id}, #{userId}, #{now})"
            + " ON DUPLICATE KEY UPDATE project_id = project_id")
    int addArchive(@Param("userId") long userId, @Param("id") long id, @Param("now") Instant now);

    @Delete("DELETE FROM project_archive WHERE project_id = #{id} AND user_id = #{userId}")
    int removeArchive(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT p.id, p.title, p.creator_id, p.mode, p.updated_at, a.archived_at FROM project_archive a"
            + " JOIN project p ON p.id = a.project_id AND p.user_id = a.user_id WHERE a.user_id = #{userId} AND p.workspace='WORKBENCH'"
            + " ORDER BY a.archived_at DESC, a.project_id DESC LIMIT #{limit} OFFSET #{offset}")
    List<ArchivedChat> archived(@Param("userId") long userId, @Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM project_archive a JOIN project p ON p.id = a.project_id AND p.user_id = a.user_id"
            + " WHERE a.user_id = #{userId} AND p.workspace='WORKBENCH'")
    long archivedCount(@Param("userId") long userId);

    @Insert("INSERT INTO project_fork_request (user_id, idempotency_key, source_project_id, created_at)"
            + " VALUES (#{userId}, #{key}, #{sourceId}, #{now})"
            + " ON DUPLICATE KEY UPDATE idempotency_key = idempotency_key")
    int claimFork(@Param("userId") long userId, @Param("key") String key, @Param("sourceId") long sourceId,
            @Param("now") Instant now);

    @Select("SELECT user_id, idempotency_key, source_project_id, target_project_id, created_at FROM project_fork_request"
            + " WHERE user_id = #{userId} AND idempotency_key = #{key} FOR UPDATE")
    Optional<ForkRequestRow> lockFork(@Param("userId") long userId, @Param("key") String key);

    @Update("UPDATE project_fork_request SET target_project_id = #{targetId} WHERE user_id = #{userId}"
            + " AND idempotency_key = #{key} AND target_project_id IS NULL")
    int completeFork(@Param("userId") long userId, @Param("key") String key, @Param("targetId") long targetId);

    @Select("SELECT (EXISTS(SELECT 1 FROM business_task WHERE project_id = #{id} AND task_type = 'CHAT'"
            + " AND status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','UNKNOWN'))"
            + " OR EXISTS(SELECT 1 FROM project_message WHERE project_id = #{id} AND role = 'AGENT'"
            + " AND kind = 'TEXT' AND status = 'RUNNING'))")
    boolean hasActiveChat(@Param("id") long id);

    @Insert("INSERT INTO project (user_id, creator_id, mode, replace_mode, title, status, reference_video_id,"
            + " rule_version_id, draft_text, text_model_id, reasoning_effort, created_at, updated_at, workspace)"
            + " VALUES (#{p.userId}, #{p.creatorId}, #{p.mode}, #{p.replaceMode}, #{title}, #{status},"
            + " #{p.referenceVideoId}, #{p.ruleVersionId}, NULL, #{p.textModelId}, #{p.reasoningEffort}, #{now}, #{now}, #{p.workspace})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertForkProject(@Param("key") GeneratedId key, @Param("p") ProjectRow project,
            @Param("title") String title, @Param("status") String status, @Param("now") Instant now);

    @Insert("INSERT INTO project_selection (project_id, item_type, item_id, created_at)"
            + " SELECT #{targetId}, item_type, item_id, #{now} FROM project_selection WHERE project_id = #{sourceId}")
    int copySelections(@Param("sourceId") long sourceId, @Param("targetId") long targetId, @Param("now") Instant now);

    @Insert("INSERT INTO project_element_binding (project_id, element_id, analysis_id, element_type, action, asset_id,"
            + " profile_id, text_value, updated_at) SELECT #{targetId}, element_id, analysis_id, element_type, action,"
            + " asset_id, profile_id, text_value, #{now} FROM project_element_binding WHERE project_id = #{sourceId}")
    int copyElementBindings(@Param("sourceId") long sourceId, @Param("targetId") long targetId, @Param("now") Instant now);

    @Select("SELECT DISTINCT plan_version_id FROM project_canvas_element WHERE project_id = #{sourceId}"
            + " AND plan_version_id IS NOT NULL ORDER BY plan_version_id")
    List<Long> canvasElementPlanIds(@Param("sourceId") long sourceId);

    @Insert("INSERT INTO project_canvas_element (project_id, element_id, element_type, name, description, asset_ids_json,"
            + " plan_version_id, shot_nos_json, author, created_at, updated_at)"
            + " SELECT #{targetId}, element_id, element_type, name, description, asset_ids_json,"
            + " #{targetPlanId,jdbcType=BIGINT}, shot_nos_json, author, #{now}, #{now}"
            + " FROM project_canvas_element WHERE project_id = #{sourceId}"
            + " AND plan_version_id <=> #{sourcePlanId,jdbcType=BIGINT}")
    int copyCanvasElements(@Param("sourceId") long sourceId, @Param("targetId") long targetId,
            @Param("sourcePlanId") Long sourcePlanId, @Param("targetPlanId") Long targetPlanId, @Param("now") Instant now);

    @Select("SELECT " + ProjectMapper.MESSAGE_COLUMNS + " FROM project_message WHERE project_id = #{id}"
            + " AND id > #{afterId} ORDER BY id LIMIT 200")
    List<MessageRow> messagesToFork(@Param("id") long id, @Param("afterId") long afterId);

    @Update("UPDATE plan_version SET status = 'SUPERSEDED' WHERE project_id = #{id} AND output_kind='VIDEO' AND version_no < #{latestVersion} AND NOT EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=plan_version.id)")
    int supersedeForkHistory(@Param("id") long id, @Param("latestVersion") int latestVersion);
}
