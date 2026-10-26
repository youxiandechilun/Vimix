package com.vimix.work.mapper;

import com.vimix.common.web.GeneratedId;
import com.vimix.work.model.WorkRows.GroupRow;
import com.vimix.work.model.WorkRows.WorkEventRow;
import com.vimix.work.model.WorkRows.WorkExtraRow;
import com.vimix.work.model.WorkRows.WorkRow;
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
public interface WorkMapper {

    String COLUMNS = "id, user_id, work_type, title, object_id, text_content, source_group_key, source_group_name,"
            + " source_creator_id, source_reference_video_id, project_id, candidate_id, saved_at, expires_at, permanent,"
            + " grace_days, purge_at, retention_plan_version_id, status, moved_asset_id, version, is_dev";
    String VISIBLE = "status IN ('ACTIVE','PERMANENT','RECOVERABLE')";

    @Select("SELECT " + COLUMNS + " FROM final_work WHERE id = #{id} AND user_id = #{userId}")
    Optional<WorkRow> find(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM final_work WHERE id = #{id} FOR UPDATE")
    Optional<WorkRow> lock(@Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM final_work WHERE user_id = #{userId} AND candidate_id = #{candidateId}")
    Optional<WorkRow> findByCandidate(@Param("userId") long userId, @Param("candidateId") long candidateId);

    @Select("<script>SELECT " + COLUMNS + " FROM final_work WHERE user_id = #{userId}"
            + "<choose><when test='recovery'> AND status = 'RECOVERABLE'</when>"
            + "<otherwise> AND status IN ('ACTIVE','PERMANENT')</otherwise></choose>"
            + "<if test='groupKey != null'> AND source_group_key = #{groupKey}</if>"
            + "<if test='type != null'> AND work_type = #{type}</if>"
            + "<if test='keyword != null'> AND (title LIKE CONCAT('%', #{keyword}, '%') OR EXISTS"
            + " (SELECT 1 FROM project p WHERE p.id=final_work.project_id AND p.user_id=final_work.user_id"
            + " AND p.title LIKE CONCAT('%', #{keyword}, '%')))</if>"
            + "<if test=\"retention == 'PERMANENT'\"> AND permanent = 1</if>"
            + "<if test=\"retention == 'LIMITED'\"> AND permanent = 0</if>"
            + "<if test=\"retention == 'EXPIRING'\"> AND permanent = 0 AND expires_at &lt;= #{expiringBefore}</if>"
            + "<choose><when test=\"sort == 'EXPIRES'\"> ORDER BY COALESCE(expires_at, '9999-12-31') ASC, id DESC</when>"
            + "<when test=\"sort == 'PURGE'\"> ORDER BY purge_at ASC, id DESC</when>"
            + "<otherwise> ORDER BY saved_at DESC, id DESC</otherwise></choose>"
            + " LIMIT #{limit} OFFSET #{offset}</script>")
    List<WorkRow> list(@Param("userId") long userId, @Param("recovery") boolean recovery,
            @Param("groupKey") String groupKey, @Param("type") String type, @Param("keyword") String keyword,
            @Param("retention") String retention, @Param("expiringBefore") Instant expiringBefore,
            @Param("sort") String sort, @Param("limit") int limit, @Param("offset") int offset);

    @Select("<script>SELECT COUNT(*) FROM final_work WHERE user_id = #{userId}"
            + "<choose><when test='recovery'> AND status = 'RECOVERABLE'</when>"
            + "<otherwise> AND status IN ('ACTIVE','PERMANENT')</otherwise></choose>"
            + "<if test='groupKey != null'> AND source_group_key = #{groupKey}</if>"
            + "<if test='type != null'> AND work_type = #{type}</if>"
            + "<if test='keyword != null'> AND (title LIKE CONCAT('%', #{keyword}, '%') OR EXISTS"
            + " (SELECT 1 FROM project p WHERE p.id=final_work.project_id AND p.user_id=final_work.user_id"
            + " AND p.title LIKE CONCAT('%', #{keyword}, '%')))</if>"
            + "<if test=\"retention == 'PERMANENT'\"> AND permanent = 1</if>"
            + "<if test=\"retention == 'LIMITED'\"> AND permanent = 0</if>"
            + "<if test=\"retention == 'EXPIRING'\"> AND permanent = 0 AND expires_at &lt;= #{expiringBefore}</if></script>")
    long count(@Param("userId") long userId, @Param("recovery") boolean recovery, @Param("groupKey") String groupKey,
            @Param("type") String type, @Param("keyword") String keyword, @Param("retention") String retention,
            @Param("expiringBefore") Instant expiringBefore);

    /** 列表展示补充：来源项目标题与媒体时长（批量查询，避免逐条访问）。 */
    @Select("<script>SELECT w.id, p.title AS project_title, o.duration_ms FROM final_work w"
            + " LEFT JOIN project p ON p.id = w.project_id LEFT JOIN storage_object o ON o.id = w.object_id"
            + " WHERE w.user_id = #{userId} AND w.id IN"
            + "<foreach collection='ids' item='i' open='(' separator=',' close=')'>#{i}</foreach></script>")
    List<WorkExtraRow> extras(@Param("userId") long userId, @Param("ids") List<Long> ids);

    @Select("SELECT source_group_key, MAX(source_group_name) AS source_group_name, MAX(source_creator_id) AS source_creator_id,"
            + " SUM(work_type = 'IMAGE' AND status <> 'RECOVERABLE') AS image_count,"
            + " SUM(work_type = 'VIDEO' AND status <> 'RECOVERABLE') AS video_count,"
            + " SUM(work_type = 'TEXT' AND status <> 'RECOVERABLE') AS text_count,"
            + " SUM(work_type = 'AUDIO' AND status <> 'RECOVERABLE') AS audio_count,"
            + " SUM(status = 'RECOVERABLE') AS recoverable_count FROM final_work WHERE user_id = #{userId} AND " + VISIBLE
            + " GROUP BY source_group_key ORDER BY MAX(saved_at) DESC")
    List<GroupRow> groups(@Param("userId") long userId);

    @Insert("INSERT INTO final_work (user_id, work_type, title, object_id, text_content, source_group_key, source_group_name,"
            + " source_creator_id, source_reference_video_id, project_id, candidate_id, saved_at, expires_at, permanent,"
            + " grace_days, purge_at, retention_plan_version_id, status, is_dev) VALUES (#{w.userId}, #{w.workType}, #{w.title},"
            + " #{w.objectId}, #{w.textContent}, #{w.sourceGroupKey}, #{w.sourceGroupName}, #{w.sourceCreatorId},"
            + " #{w.sourceReferenceVideoId}, #{w.projectId}, #{w.candidateId}, #{w.savedAt}, #{w.expiresAt}, #{w.permanent},"
            + " #{w.graceDays}, #{w.purgeAt}, #{w.retentionPlanVersionId}, #{w.status}, #{w.isDev})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("w") WorkRow work);

    @Update("UPDATE final_work SET expires_at = #{expiresAt}, permanent = #{permanent}, grace_days = #{graceDays},"
            + " purge_at = #{purgeAt}, status = #{status}, version = version + 1 WHERE id = #{id} AND version = #{version}")
    int updateRetention(@Param("id") long id, @Param("version") long version, @Param("expiresAt") Instant expiresAt,
            @Param("permanent") boolean permanent, @Param("graceDays") int graceDays, @Param("purgeAt") Instant purgeAt,
            @Param("status") String status);

    @Update("UPDATE final_work SET status = #{status}, moved_asset_id = COALESCE(#{assetId}, moved_asset_id), version = version + 1"
            + " WHERE id = #{id} AND version = #{version}")
    int updateStatus(@Param("id") long id, @Param("version") long version, @Param("status") String status,
            @Param("assetId") Long movedAssetId);

    @Update("UPDATE final_work SET status = 'RECOVERABLE', version = version + 1 WHERE status = 'ACTIVE' AND permanent = 0"
            + " AND expires_at <= #{now}")
    int markRecoverable(@Param("now") Instant now);

    @Update("UPDATE final_work SET status = 'PURGE_PENDING', version = version + 1 WHERE status = 'RECOVERABLE'"
            + " AND purge_at <= #{now}")
    int markPurgePending(@Param("now") Instant now);

    @Select("SELECT " + COLUMNS + " FROM final_work WHERE status = 'PURGE_PENDING' ORDER BY id LIMIT #{limit}")
    List<WorkRow> purgePending(@Param("limit") int limit);

    @Select("SELECT " + COLUMNS + " FROM final_work WHERE status = 'ACTIVE' AND permanent = 0 AND expires_at > #{now}"
            + " AND expires_at <= #{until}")
    List<WorkRow> expiringBetween(@Param("now") Instant now, @Param("until") Instant until);

    @Select("SELECT " + COLUMNS + " FROM final_work WHERE status = 'RECOVERABLE' AND purge_at > #{now} AND purge_at <= #{until}")
    List<WorkRow> purgingBetween(@Param("now") Instant now, @Param("until") Instant until);

    @Insert("INSERT INTO work_event (work_id, event_type, old_expires_at, new_expires_at, old_purge_at, new_purge_at, operator,"
            + " created_at) VALUES (#{workId}, #{type}, #{oldExpires}, #{newExpires}, #{oldPurge}, #{newPurge}, #{operator}, #{now})")
    int insertEvent(@Param("workId") long workId, @Param("type") String type, @Param("oldExpires") Instant oldExpires,
            @Param("newExpires") Instant newExpires, @Param("oldPurge") Instant oldPurge, @Param("newPurge") Instant newPurge,
            @Param("operator") String operator, @Param("now") Instant now);

    @Select("SELECT id, work_id, event_type, old_expires_at, new_expires_at, old_purge_at, new_purge_at, operator, created_at"
            + " FROM work_event WHERE work_id = #{workId} ORDER BY id DESC")
    List<WorkEventRow> events(@Param("workId") long workId);
}
