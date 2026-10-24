package com.vimix.workbench.mapper;

import com.vimix.workbench.model.UserTaskModels.UserTaskRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 用户任务查询与计数共享相同的租户和筛选条件。 */
@Mapper
public interface UserTaskMapper {
    String FILTER = " WHERE t.user_id = #{userId}"
            + "<if test='status != null'> AND t.status = #{status}</if>"
            + "<if test='type != null'> AND t.task_type = #{type}</if>";

    @Select("<script>SELECT t.id, t.task_type, t.status, COALESCE(NULLIF(p.title,''), NULLIF(r.title,''),"
            + " NULLIF(c.nickname,'')) AS title, s.step_type, s.status AS step_status, t.progress_done, t.progress_total,"
            + " t.error_code, t.error_message AS internal_error_message, t.reference_video_id, t.project_id, t.created_at, t.updated_at"
            + " FROM business_task t LEFT JOIN reference_video r ON r.id = t.reference_video_id AND r.user_id = t.user_id"
            + " LEFT JOIN project p ON p.id = t.project_id AND p.user_id = t.user_id"
            + " LEFT JOIN agent_unit u ON u.unit_id = t.sdk_unit_id AND u.user_id = t.user_id"
            + " LEFT JOIN creator c ON c.id = u.creator_id AND c.user_id = t.user_id"
            + " LEFT JOIN task_step s ON s.id = (SELECT x.id FROM task_step x WHERE x.task_id = t.id"
            + " ORDER BY CASE x.status WHEN 'RUNNING' THEN 0 WHEN 'UNKNOWN' THEN 1 WHEN 'FAILED' THEN 2"
            + " WHEN 'QUEUED' THEN 3 ELSE 4 END, x.step_no LIMIT 1)"
            + FILTER + " ORDER BY t.created_at DESC, t.id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<UserTaskRow> list(@Param("userId") long userId, @Param("status") String status,
            @Param("type") String type, @Param("limit") int limit, @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*) FROM business_task t" + FILTER + "</script>")
    long count(@Param("userId") long userId, @Param("status") String status, @Param("type") String type);
}
