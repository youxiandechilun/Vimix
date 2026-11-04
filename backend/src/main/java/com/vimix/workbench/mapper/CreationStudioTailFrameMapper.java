package com.vimix.workbench.mapper;

import com.vimix.workbench.model.WorkbenchRows.CandidateRow;
import java.time.Instant;
import java.util.Optional;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface CreationStudioTailFrameMapper {
    String CACHED_ASSET = "SELECT asset_id FROM project_studio_tail_frame WHERE user_id=#{userId} AND project_id=#{projectId}"
            + " AND candidate_id=#{candidateId} AND aspect_ratio=#{aspectRatio} AND visible_end_ms=#{visibleEndMs}";

    @Select("SELECT "+TaskMapper.CANDIDATE_COLUMNS+" FROM candidate WHERE id=#{candidateId}"
            + " AND user_id=#{userId} AND project_id=#{projectId} FOR UPDATE")
    Optional<CandidateRow> lockCandidate(@Param("userId") long userId,@Param("projectId") long projectId,@Param("candidateId") long candidateId);

    @Select("SELECT i.duration_ms FROM candidate c JOIN business_task t ON t.id=c.task_id AND t.user_id=c.user_id AND t.project_id=c.project_id"
            + " JOIN task_step s ON s.id=c.step_id AND s.task_id=t.id AND s.step_type='VIDEO'"
            + " JOIN task_media_input i ON i.step_id=s.id AND i.stage='VIDEOS'"
            + " WHERE c.id=#{candidateId} AND c.user_id=#{userId} AND c.project_id=#{projectId} AND c.kind='VIDEO'"
            + " AND (s.status='SUCCEEDED' OR (s.status='FAILED' AND s.error_code='MEDIA_RECONCILIATION_EXPIRED'"
            + " AND s.provider_task_id IS NOT NULL AND TRIM(s.provider_task_id)<>''"
            + " AND EXISTS(SELECT 1 FROM generation_late_recovery r WHERE r.step_id=s.id AND r.task_id=t.id"
            + " AND r.user_id=c.user_id AND r.candidate_id=c.id AND r.state='RECOVERED' AND r.retrieved_at IS NOT NULL)))")
    Optional<Integer> visibleDuration(@Param("userId") long userId,@Param("projectId") long projectId,@Param("candidateId") long candidateId);

    @Select(CACHED_ASSET + " FOR UPDATE")
    Optional<Long> cachedAsset(@Param("userId") long userId,@Param("projectId") long projectId,
            @Param("candidateId") long candidateId,@Param("aspectRatio") String aspectRatio,@Param("visibleEndMs") long visibleEndMs);

    @Select(CACHED_ASSET)
    Optional<Long> findCachedAsset(@Param("userId") long userId,@Param("projectId") long projectId,
            @Param("candidateId") long candidateId,@Param("aspectRatio") String aspectRatio,@Param("visibleEndMs") long visibleEndMs);

    @Insert("INSERT INTO project_studio_tail_frame(user_id,project_id,candidate_id,aspect_ratio,visible_end_ms,asset_id,created_at,updated_at)"
            + " VALUES(#{userId},#{projectId},#{candidateId},#{aspectRatio},#{visibleEndMs},#{assetId},#{now},#{now})"
            + " ON DUPLICATE KEY UPDATE asset_id=#{assetId},visible_end_ms=#{visibleEndMs},updated_at=#{now}")
    int cache(@Param("userId") long userId,@Param("projectId") long projectId,@Param("candidateId") long candidateId,
            @Param("aspectRatio") String aspectRatio,@Param("visibleEndMs") long visibleEndMs,@Param("assetId") long assetId,@Param("now") Instant now);
}
