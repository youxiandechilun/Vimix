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
    @Select("SELECT "+TaskMapper.CANDIDATE_COLUMNS+" FROM candidate WHERE id=#{candidateId}"
            + " AND user_id=#{userId} AND project_id=#{projectId} FOR UPDATE")
    Optional<CandidateRow> lockCandidate(@Param("userId") long userId,@Param("projectId") long projectId,@Param("candidateId") long candidateId);

    @Select("SELECT asset_id FROM project_studio_tail_frame WHERE user_id=#{userId} AND project_id=#{projectId}"
            + " AND candidate_id=#{candidateId} AND aspect_ratio=#{aspectRatio} FOR UPDATE")
    Optional<Long> cachedAsset(@Param("userId") long userId,@Param("projectId") long projectId,
            @Param("candidateId") long candidateId,@Param("aspectRatio") String aspectRatio);

    @Insert("INSERT INTO project_studio_tail_frame(user_id,project_id,candidate_id,aspect_ratio,asset_id,created_at,updated_at)"
            + " VALUES(#{userId},#{projectId},#{candidateId},#{aspectRatio},#{assetId},#{now},#{now})"
            + " ON DUPLICATE KEY UPDATE asset_id=#{assetId},updated_at=#{now}")
    int cache(@Param("userId") long userId,@Param("projectId") long projectId,@Param("candidateId") long candidateId,
            @Param("aspectRatio") String aspectRatio,@Param("assetId") long assetId,@Param("now") Instant now);
}
