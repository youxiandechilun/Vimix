package com.vimix.workbench.mapper;

import java.time.Instant;
import java.util.Optional;
import org.apache.ibatis.annotations.*;

@Mapper
public interface GenerationContinuationMapper {
    @Select("SELECT task_id FROM generation_continuation WHERE source_task_id=#{id}")
    Optional<Long> next(@Param("id") long sourceTaskId);

    @Select("SELECT source_task_id FROM generation_continuation WHERE task_id=#{id}")
    Optional<Long> previous(@Param("id") long taskId);

    @Insert("INSERT INTO generation_continuation(source_task_id,task_id,created_at) VALUES(#{source},#{target},#{now})")
    int insert(@Param("source") long source, @Param("target") long target, @Param("now") Instant now);

    @Insert("INSERT INTO generation_reused_candidate(candidate_id,source_candidate_id) VALUES(#{target},#{source})")
    int reusedCandidate(@Param("target") long target,@Param("source") long source);

    @Select("SELECT r.source_candidate_id FROM generation_reused_candidate r"
            + " JOIN candidate t ON t.id=r.candidate_id JOIN candidate s ON s.id=r.source_candidate_id"
            + " WHERE t.id=#{id} AND t.user_id=#{userId} AND s.user_id=t.user_id AND s.project_id=t.project_id"
            + " AND s.kind=t.kind AND s.id<t.id")
    Optional<Long> reusedSource(@Param("userId") long userId,@Param("id") long candidateId);
}
