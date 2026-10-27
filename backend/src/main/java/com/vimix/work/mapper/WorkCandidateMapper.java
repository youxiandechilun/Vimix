package com.vimix.work.mapper;

import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 作品区的待保存结果目录；不修改候选状态、期限或作品保存快照。 */
@Mapper
public interface WorkCandidateMapper {
    record PendingRow(long id, long userId, long projectId, String projectTitle, String kind, String title,
            Integer shotNo, Long objectId, String textContent, Instant generatedAt, Instant expiresAt, boolean isDev, boolean studio) { }

    String SOURCE = "CASE WHEN p.creator_id IS NOT NULL THEN CONCAT('creator:',p.creator_id)"
            + " WHEN r.creator_id IS NOT NULL THEN CONCAT('creator:',r.creator_id)"
            + " WHEN r.source_author_uid IS NOT NULL THEN CONCAT('author:',r.source_author_uid) ELSE 'unassigned' END";
    String FROM = " FROM candidate c JOIN project p ON p.id=c.project_id AND p.user_id=c.user_id"
            + " LEFT JOIN reference_video r ON r.id=p.reference_video_id AND r.user_id=c.user_id"
            + " WHERE c.user_id=#{userId} AND c.status='AVAILABLE' AND c.expires_at &gt; #{now}"
            + " AND NOT EXISTS(SELECT 1 FROM final_work w WHERE w.user_id=c.user_id AND w.candidate_id=c.id)"
            + "<if test='type != null'> AND c.kind=#{type}</if>"
            + "<if test='groupKey != null'> AND (" + SOURCE + ")=#{groupKey}</if>"
            + "<if test='keyword != null'> AND (c.title LIKE CONCAT('%',#{keyword},'%')"
            + " OR p.title LIKE CONCAT('%',#{keyword},'%'))</if>";

    @Select("<script>SELECT c.id,c.user_id,c.project_id,p.title AS project_title,c.kind,c.title,c.shot_no,"
            + "c.object_id,c.text_content,c.generated_at,c.expires_at,c.is_dev,"
            + "EXISTS(SELECT 1 FROM business_task t JOIN project_studio_plan sp ON sp.plan_id=t.plan_version_id"
            + " WHERE t.id=c.task_id AND t.user_id=c.user_id AND t.project_id=c.project_id) AS studio" + FROM
            + " ORDER BY c.generated_at DESC,c.id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<PendingRow> list(@Param("userId") long userId, @Param("groupKey") String groupKey,
            @Param("type") String type, @Param("keyword") String keyword, @Param("now") Instant now,
            @Param("limit") int limit, @Param("offset") int offset);

    @Select("<script>SELECT COUNT(*)" + FROM + "</script>")
    long count(@Param("userId") long userId, @Param("groupKey") String groupKey,
            @Param("type") String type, @Param("keyword") String keyword, @Param("now") Instant now);
}
