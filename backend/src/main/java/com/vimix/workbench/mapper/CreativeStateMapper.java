package com.vimix.workbench.mapper;

import com.vimix.workbench.model.CreativeStateModels.CandidateProjection;
import com.vimix.workbench.model.WorkbenchRows.MessageRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface CreativeStateMapper {
    @Select("SELECT c.id,c.user_id,c.project_id,c.task_id,c.step_id,c.shot_no,c.kind,c.title,c.object_id,c.text_content,"
            + "c.status,c.selected_for_compose,c.is_dev,c.generated_at,c.expires_at,t.status AS task_status,"
            + "p.id AS plan_version_id,ps.id AS shot_id,(r.candidate_id IS NOT NULL) AS selected_for_video"
            + " FROM candidate c JOIN business_task t ON t.id=c.task_id AND t.user_id=c.user_id AND t.project_id=c.project_id"
            + " LEFT JOIN plan_version p ON p.id=t.plan_version_id AND p.project_id=c.project_id"
            + " LEFT JOIN task_step s ON s.id=c.step_id AND s.task_id=t.id"
            + " LEFT JOIN plan_shot ps ON ps.id=s.shot_id AND ps.plan_version_id=p.id"
            + " LEFT JOIN generation_review_selection r ON r.shot_id=ps.id AND r.candidate_id=c.id"
            + " WHERE c.user_id=#{userId} AND c.project_id=#{projectId} AND NOT EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=t.plan_version_id) ORDER BY c.id DESC LIMIT #{limit} OFFSET #{offset}")
    List<CandidateProjection> candidates(@Param("userId") long userId, @Param("projectId") long projectId,
            @Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM candidate c JOIN business_task t ON t.id=c.task_id AND t.user_id=c.user_id"
            + " AND t.project_id=c.project_id WHERE c.user_id=#{userId} AND c.project_id=#{projectId} AND NOT EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=t.plan_version_id)")
    long candidateCount(@Param("userId") long userId, @Param("projectId") long projectId);

    @Select("SELECT c.id,c.user_id,c.project_id,c.task_id,c.step_id,c.shot_no,c.kind,c.title,c.object_id,c.text_content,"
            + "c.status,c.selected_for_compose,c.is_dev,c.generated_at,c.expires_at,t.status AS task_status,"
            + "p.id AS plan_version_id,ps.id AS shot_id,(r.candidate_id IS NOT NULL) AS selected_for_video"
            + " FROM candidate c JOIN business_task t ON t.id=c.task_id AND t.user_id=c.user_id AND t.project_id=c.project_id"
            + " LEFT JOIN plan_version p ON p.id=t.plan_version_id AND p.project_id=c.project_id"
            + " LEFT JOIN task_step s ON s.id=c.step_id AND s.task_id=t.id"
            + " LEFT JOIN plan_shot ps ON ps.id=s.shot_id AND ps.plan_version_id=p.id"
            + " LEFT JOIN generation_review_selection r ON r.shot_id=ps.id AND r.candidate_id=c.id"
            + " WHERE c.user_id=#{userId} AND c.project_id=#{projectId} ORDER BY c.id DESC LIMIT #{limit} OFFSET #{offset}")
    List<CandidateProjection> studioCandidates(@Param("userId") long userId, @Param("projectId") long projectId,
            @Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM candidate c JOIN business_task t ON t.id=c.task_id AND t.user_id=c.user_id"
            + " AND t.project_id=c.project_id WHERE c.user_id=#{userId} AND c.project_id=#{projectId}")
    long studioCandidateCount(@Param("userId") long userId, @Param("projectId") long projectId);

    @Select("SELECT " + ProjectMapper.MESSAGE_COLUMNS + " FROM project_message WHERE project_id=#{projectId}"
            + " AND role='AGENT' AND kind='TEXT' AND status='DONE' AND content IS NOT NULL AND TRIM(content)<>''"
            + " ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}")
    List<MessageRow> copies(@Param("projectId") long projectId, @Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM project_message WHERE project_id=#{projectId} AND role='AGENT' AND kind='TEXT'"
            + " AND status='DONE' AND content IS NOT NULL AND TRIM(content)<>''")
    long copyCount(@Param("projectId") long projectId);

    @Select("<script>SELECT " + ProjectMapper.MESSAGE_COLUMNS + " FROM project_message WHERE project_id=#{projectId}"
            + " AND role IN ('USER','AGENT') AND kind='TEXT' AND status='DONE'"
            + " AND content IS NOT NULL AND TRIM(content) &lt;&gt; ''"
            + "<if test='excludeClientId != null'> AND (client_message_id IS NULL OR client_message_id &lt;&gt; #{excludeClientId})</if>"
            + " ORDER BY id DESC LIMIT 13</script>")
    List<MessageRow> conversation(@Param("projectId") long projectId, @Param("excludeClientId") String excludeClientId);


    @Select("SELECT c.id,c.user_id,c.project_id,c.task_id,c.step_id,c.shot_no,c.kind,c.title,c.object_id,c.text_content,"
            + "c.status,c.selected_for_compose,c.is_dev,c.generated_at,c.expires_at,t.status AS task_status,"
            + "p.id AS plan_version_id,ps.id AS shot_id,(r.candidate_id IS NOT NULL) AS selected_for_video"
            + " FROM candidate c JOIN business_task t ON t.id=c.task_id AND t.user_id=c.user_id AND t.project_id=c.project_id"
            + " LEFT JOIN plan_version p ON p.id=t.plan_version_id AND p.project_id=c.project_id"
            + " LEFT JOIN task_step s ON s.id=c.step_id AND s.task_id=t.id"
            + " LEFT JOIN plan_shot ps ON ps.id=s.shot_id AND ps.plan_version_id=p.id"
            + " LEFT JOIN generation_review_selection r ON r.shot_id=ps.id AND r.candidate_id=c.id"
            + " WHERE c.user_id=#{userId} AND c.project_id=#{projectId} AND EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=t.plan_version_id AND sp.workshop='MEDIA') ORDER BY c.id DESC LIMIT #{limit} OFFSET #{offset}")
    List<CandidateProjection> mediaCandidates(@Param("userId") long userId, @Param("projectId") long projectId,
            @Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM candidate c JOIN business_task t ON t.id=c.task_id AND t.user_id=c.user_id"
            + " AND t.project_id=c.project_id WHERE c.user_id=#{userId} AND c.project_id=#{projectId} AND EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=t.plan_version_id AND sp.workshop='MEDIA')")
    long mediaCandidateCount(@Param("userId") long userId, @Param("projectId") long projectId);
}
