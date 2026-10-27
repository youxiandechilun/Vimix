package com.vimix.workbench.mapper;

import com.vimix.workbench.model.CreativeStateModels.CandidateProjection;
import java.time.Instant;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** Exact owned bindings, independent of the age or page of a generation result. */
@Mapper
public interface CreationStudioCandidateLinksMapper {
    @Select("SELECT EXISTS(SELECT 1 FROM project p JOIN plan_version v ON v.project_id=p.id"
            + " JOIN project_studio_plan sp ON sp.plan_id=v.id JOIN plan_shot s ON s.plan_version_id=v.id"
            + " WHERE p.id=#{projectId} AND p.user_id=#{userId} AND p.workspace='STUDIO'"
            + " AND v.id=#{planId} AND s.id=#{shotId})")
    boolean ownedBinding(@Param("userId") long userId,@Param("projectId") long projectId,
            @Param("planId") long planId,@Param("shotId") long shotId);

    @Select("<script>SELECT c.id,c.user_id,c.project_id,c.task_id,c.step_id,c.shot_no,c.kind,c.title,c.object_id,c.text_content,"
            + "c.status,c.selected_for_compose,c.is_dev,c.generated_at,c.expires_at,t.status AS task_status,"
            + "v.id AS plan_version_id,s.id AS shot_id,FALSE AS selected_for_video"
            + " FROM candidate c JOIN business_task t ON t.id=c.task_id AND t.user_id=c.user_id AND t.project_id=c.project_id"
            + " JOIN task_step step ON step.id=c.step_id AND step.task_id=t.id"
            + " JOIN plan_shot s ON s.id=step.shot_id AND s.plan_version_id=t.plan_version_id"
            + " JOIN plan_version v ON v.id=s.plan_version_id AND v.project_id=c.project_id"
            + " JOIN project_studio_plan sp ON sp.plan_id=v.id JOIN project p ON p.id=c.project_id AND p.user_id=c.user_id"
            + " WHERE c.user_id=#{userId} AND c.project_id=#{projectId} AND p.workspace='STUDIO'"
            + " AND v.id=#{planId} AND s.id=#{shotId} AND c.kind=#{kind}"
            + "<if test='candidateId != null'> AND c.id=#{candidateId}</if>"
            + " ORDER BY (c.is_dev=FALSE AND (c.status='SAVED' OR (c.status='AVAILABLE' AND c.expires_at &gt; #{now}))) DESC,c.id DESC LIMIT 1</script>")
    Optional<CandidateProjection> resolve(@Param("userId") long userId,@Param("projectId") long projectId,
            @Param("planId") long planId,@Param("shotId") long shotId,@Param("kind") String kind,
            @Param("candidateId") Long candidateId,@Param("now") Instant now);
}
