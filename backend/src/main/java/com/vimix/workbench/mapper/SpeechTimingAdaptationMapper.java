package com.vimix.workbench.mapper;

import java.time.Instant;
import java.util.Optional;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface SpeechTimingAdaptationMapper {
    record Row(long stepId,long taskId,long userId,long sourceCandidateId,Long sourceWorkCandidateId,long sourceObjectId,long derivedObjectId,
            long sourceDurationMs,int windowDurationMs,long derivedDurationMs,double tempo,String algorithmVersion,Instant createdAt,Instant expiresAt) { }
    @Select("SELECT * FROM speech_timing_adaptation WHERE step_id=#{stepId} AND task_id=#{taskId} AND user_id=#{userId}")
    Optional<Row> find(@Param("stepId") long stepId,@Param("taskId") long taskId,@Param("userId") long userId);
    @Insert("INSERT IGNORE INTO speech_timing_adaptation(step_id,task_id,user_id,source_candidate_id,source_work_candidate_id,source_object_id,derived_object_id,"
            + "source_duration_ms,window_duration_ms,derived_duration_ms,tempo,algorithm_version,created_at,expires_at)"
            + " SELECT #{r.stepId},#{r.taskId},#{r.userId},#{r.sourceCandidateId},#{r.sourceWorkCandidateId},#{r.sourceObjectId},#{r.derivedObjectId},"
            + "#{r.sourceDurationMs},#{r.windowDurationMs},#{r.derivedDurationMs},#{r.tempo},#{r.algorithmVersion},#{r.createdAt},#{r.expiresAt}"
            + " FROM task_step s JOIN business_task t ON t.id=s.task_id JOIN task_media_input i ON i.step_id=s.id"
            + " JOIN candidate c ON c.id=#{r.sourceCandidateId} AND c.step_id=s.id AND c.task_id=t.id AND c.user_id=t.user_id"
            + " AND c.project_id=t.project_id AND c.kind='AUDIO'"
            + " AND (c.object_id=#{r.sourceObjectId} OR (c.status='SAVED' AND EXISTS(SELECT 1 FROM final_work w"
            + " WHERE w.user_id=t.user_id AND w.project_id=t.project_id AND w.candidate_id=#{r.sourceWorkCandidateId}"
            + " AND w.object_id=#{r.sourceObjectId} AND (w.status='PERMANENT' OR (w.status='ACTIVE' AND w.expires_at>#{r.createdAt})))))"
            + " WHERE s.id=#{r.stepId} AND s.task_id=#{r.taskId} AND t.user_id=#{r.userId} AND s.step_type='SPEECH'"
            + " AND s.status='SUCCEEDED' AND t.status IN ('QUEUED','RUNNING') AND i.duration_ms=#{r.windowDurationMs}")
    int insert(@Param("r") Row row);
    @Select("SELECT COUNT(*) FROM speech_timing_adaptation WHERE source_object_id=#{id} OR derived_object_id=#{id}")
    int referenceCount(@Param("id") long id);
    String EXPIRED=" a.expires_at < #{now} AND NOT EXISTS(SELECT 1 FROM business_task t WHERE t.id=a.task_id"
            + " AND t.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','UNKNOWN'))"
            + " AND NOT EXISTS(SELECT 1 FROM automatic_video_run v WHERE v.task_id=a.task_id AND v.state IN ('WAITING','COMPOSING'))"
            + " AND NOT EXISTS(SELECT 1 FROM candidate c WHERE c.id=a.source_candidate_id AND c.user_id=a.user_id"
            + " AND ((c.status='SAVED' AND EXISTS(SELECT 1 FROM final_work w WHERE w.user_id=a.user_id"
            + " AND w.candidate_id=COALESCE(a.source_work_candidate_id,a.source_candidate_id) AND w.status NOT IN ('PURGED','USER_DELETED','MOVED')))"
            + " OR (c.status='AVAILABLE' AND c.expires_at>#{now})))";
    @Select("SELECT a.* FROM speech_timing_adaptation a WHERE (a.source_object_id=#{id} OR a.derived_object_id=#{id}) AND "+EXPIRED+" ORDER BY a.expires_at,a.step_id LIMIT 32")
    List<Row> expiredForObject(@Param("id") long id,@Param("now") Instant now);
    @Select("SELECT a.* FROM speech_timing_adaptation a WHERE "+EXPIRED+" ORDER BY a.expires_at,a.step_id LIMIT 100")
    List<Row> expired(@Param("now") Instant now);
    @Delete("DELETE a FROM speech_timing_adaptation a WHERE a.step_id=#{stepId} AND "+EXPIRED)
    int deleteExpired(@Param("stepId") long stepId,@Param("now") Instant now);
}
