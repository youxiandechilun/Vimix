package com.vimix.workbench.mapper;

import java.time.Instant;
import java.util.Optional;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface StudioCompositionMapper {
    record VideoBinding(long shotId,long projectId,String studioShotId,String sourceFingerprint) { }
    record Input(long taskId,long userId,long projectId,String clientKey,String requestFingerprint,
            long sourceRevision,String aspectRatio,String clipsJson) { }

    String DELIVERY_JOINS = " FROM candidate c"
            + " JOIN business_task t ON t.id=c.task_id AND t.user_id=c.user_id AND t.project_id=c.project_id"
            + " JOIN task_step s ON s.id=c.step_id AND s.task_id=t.id AND s.step_type='VIDEO'"
            + " JOIN plan_shot shot ON shot.id=s.shot_id AND shot.plan_version_id=t.plan_version_id AND shot.shot_no=c.shot_no"
            + " JOIN plan_version v ON v.id=shot.plan_version_id AND v.project_id=c.project_id AND v.output_kind='VIDEO' AND v.status='CONFIRMED'"
            + " JOIN project_studio_plan studio ON studio.plan_id=v.id"
            + " JOIN project p ON p.id=c.project_id AND p.user_id=c.user_id AND p.workspace='STUDIO'"
            + " JOIN project_studio_video_binding b ON b.shot_id=shot.id AND b.project_id=c.project_id";
    String DELIVERY_EVIDENCE = " AND c.kind='VIDEO' AND c.is_dev=FALSE AND t.is_dev=FALSE AND v.is_dev=FALSE"
            + " AND (s.status='SUCCEEDED' OR (s.status='FAILED' AND s.error_code='MEDIA_RECONCILIATION_EXPIRED'"
            + " AND s.provider_task_id IS NOT NULL AND TRIM(s.provider_task_id)<>''"
            + " AND EXISTS(SELECT 1 FROM generation_late_recovery r WHERE r.step_id=s.id AND r.task_id=t.id"
            + " AND r.user_id=c.user_id AND r.candidate_id=c.id AND r.state='RECOVERED' AND r.retrieved_at IS NOT NULL)))"
            + " AND NOT EXISTS(SELECT 1 FROM generation_quality_review q WHERE q.step_id=s.id AND q.state NOT IN ('PASS','ACCEPTED'))";

    @Insert("INSERT INTO project_studio_video_binding(shot_id,project_id,studio_shot_id,source_fingerprint,created_at)"
            + " VALUES(#{b.shotId},#{b.projectId},#{b.studioShotId},#{b.sourceFingerprint},#{now})")
    int bind(@Param("b") VideoBinding binding,@Param("now") Instant now);

    /** Delivery is proven by the successful step or by its exact, server-recorded late recovery.
     * A recovered result intentionally leaves the timed-out step and its waiver unchanged. */
    @Select("SELECT b.shot_id,b.project_id,b.studio_shot_id,b.source_fingerprint" + DELIVERY_JOINS
            + " WHERE c.id=#{candidateId} AND c.user_id=#{userId} AND c.project_id=#{projectId}" + DELIVERY_EVIDENCE)
    Optional<VideoBinding> deliveredBinding(@Param("userId") long userId,@Param("projectId") long projectId,
            @Param("candidateId") long candidateId);

    @Select("SELECT c.id" + DELIVERY_JOINS + " WHERE c.user_id=#{userId} AND c.project_id=#{projectId}"
            + " AND b.studio_shot_id=#{shotId} AND b.source_fingerprint=#{fingerprint}"
            + " AND (c.status='SAVED' OR (c.status='AVAILABLE' AND c.expires_at>#{now}))"
            + DELIVERY_EVIDENCE + " ORDER BY c.id DESC")
    List<Long> deliveredCandidates(@Param("userId") long userId,@Param("projectId") long projectId,
            @Param("shotId") String studioShotId,@Param("fingerprint") String fingerprint,@Param("now") Instant now);

    @Select("SELECT b.shot_id,b.project_id,b.studio_shot_id,b.source_fingerprint FROM project_studio_video_binding b"
            + " JOIN plan_shot s ON s.id=b.shot_id AND s.plan_version_id=#{planId}"
            + " JOIN plan_version v ON v.id=s.plan_version_id AND v.project_id=b.project_id"
            + " JOIN project p ON p.id=v.project_id AND p.user_id=#{userId} AND p.workspace='STUDIO'"
            + " WHERE b.project_id=#{projectId}")
    List<VideoBinding> planBindings(@Param("userId") long userId,@Param("projectId") long projectId,@Param("planId") long planId);

    @Select("SELECT task_id,user_id,project_id,client_key,request_fingerprint,source_revision,aspect_ratio,clips_json"
            + " FROM project_studio_compose_input WHERE user_id=#{userId} AND project_id=#{projectId} AND client_key=#{key}")
    Optional<Input> existing(@Param("userId") long userId,@Param("projectId") long projectId,@Param("key") String key);

    @Select("SELECT i.task_id,i.user_id,i.project_id,i.client_key,i.request_fingerprint,i.source_revision,i.aspect_ratio,i.clips_json"
            + " FROM project_studio_compose_input i JOIN business_task t ON t.id=i.task_id AND t.user_id=i.user_id AND t.project_id=i.project_id"
            + " WHERE t.task_type='COMPOSE' AND t.status='RUNNING' ORDER BY i.task_id LIMIT 25")
    List<Input> pending();

    @Select("SELECT object_id FROM task_audio_input WHERE task_id=#{taskId}")
    List<Long> pinned(@Param("taskId") long taskId);

    @Insert("INSERT INTO project_studio_compose_input(task_id,user_id,project_id,client_key,request_fingerprint,source_revision,aspect_ratio,clips_json,created_at)"
            + " VALUES(#{i.taskId},#{i.userId},#{i.projectId},#{i.clientKey},#{i.requestFingerprint},#{i.sourceRevision},#{i.aspectRatio},#{i.clipsJson},#{now})")
    int insert(@Param("i") Input input,@Param("now") Instant now);
}
