package com.vimix.workbench.mapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 用户明确选择的逐镜图片；不从最近结果或镜头号猜测输入。 */
@Mapper
public interface GenerationReviewMapper {
    record SelectionRow(long shotId, long candidateId, Instant updatedAt) {}

    @Select("SELECT candidate_id FROM generation_review_selection WHERE shot_id = #{shotId}")
    Optional<Long> selectedCandidate(@Param("shotId") long shotId);

    @Select("SELECT r.shot_id, r.candidate_id, r.updated_at FROM generation_review_selection r"
            + " JOIN plan_shot s ON s.id = r.shot_id WHERE s.plan_version_id = #{planId} ORDER BY s.shot_no")
    List<SelectionRow> byPlan(@Param("planId") long planId);

    @Insert("INSERT INTO generation_review_selection (shot_id, candidate_id, updated_at)"
            + " VALUES (#{shotId}, #{candidateId}, #{now}) ON DUPLICATE KEY UPDATE"
            + " candidate_id = VALUES(candidate_id), updated_at = VALUES(updated_at)")
    int select(@Param("shotId") long shotId, @Param("candidateId") long candidateId, @Param("now") Instant now);

    @Delete("DELETE FROM generation_review_selection WHERE candidate_id = #{candidateId}")
    int clearCandidate(@Param("candidateId") long candidateId);

    @Delete("DELETE FROM generation_review_selection WHERE shot_id = #{shotId} AND candidate_id = #{candidateId}")
    int unselect(@Param("shotId") long shotId, @Param("candidateId") long candidateId);

    @Select("SELECT id FROM plan_version WHERE id = #{planId} FOR UPDATE")
    Optional<Long> lockPlan(@Param("planId") long planId);

    @Select("SELECT id FROM candidate WHERE id = #{candidateId} AND user_id = #{userId} FOR UPDATE")
    Optional<Long> lockCandidate(@Param("userId") long userId, @Param("candidateId") long candidateId);
}
