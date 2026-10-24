package com.vimix.analysis.mapper;

import com.vimix.workbench.mapper.TaskMapper;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 对同一参考视频的分析提交串行检查，避免不同幂等键重复启动和预占。 */
@Mapper
public interface AnalysisSubmissionMapper {
    @Select("SELECT id FROM reference_video WHERE id = #{id} AND user_id = #{userId} FOR UPDATE")
    Optional<Long> lockReference(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT id FROM creator WHERE id = #{id} AND user_id = #{userId} FOR UPDATE")
    Optional<Long> lockCreator(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT " + TaskMapper.COLUMNS + " FROM business_task WHERE user_id = #{userId}"
            + " AND task_type = 'DISTILL' AND idempotency_key LIKE CONCAT(#{prefix}, '%') ORDER BY id LIMIT 1")
    Optional<TaskRow> distillByClientKey(@Param("userId") long userId, @Param("prefix") String prefix);
}
