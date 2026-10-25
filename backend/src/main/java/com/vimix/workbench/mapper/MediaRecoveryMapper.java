package com.vimix.workbench.mapper;

import com.vimix.workbench.model.WorkbenchRows.StepRow;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 媒体恢复独立于任务列表条目；删除聊天或列表记录不影响释放积分。 */
@Mapper
public interface MediaRecoveryMapper {
    @Select("SELECT s.id,s.task_id,s.step_no,s.step_type,s.shot_id,s.status,s.provider_code,s.provider_task_id,"
            + "s.error_code,s.error_message,s.started_at,s.finished_at FROM task_step s"
            + " JOIN business_task t ON t.id=s.task_id WHERE t.task_type IN ('GENERATE','REDO_SHOT','SPEECH')"
            + " AND s.status IN ('RUNNING','UNKNOWN') AND s.step_type IN ('IMAGE','VIDEO','SPEECH') AND ("
            + " (NULLIF(TRIM(s.provider_task_id),'') IS NULL AND COALESCE(s.started_at,s.finished_at,t.created_at) <= #{noIdBefore})"
            + " OR (NULLIF(TRIM(s.provider_task_id),'') IS NOT NULL AND COALESCE(s.started_at,s.finished_at,t.created_at) <= #{withIdBefore}))"
            + " ORDER BY s.id LIMIT #{limit}")
    List<StepRow> expired(@Param("noIdBefore") Instant noIdBefore, @Param("withIdBefore") Instant withIdBefore,
            @Param("limit") int limit);

    /** 执行已完成但最后的聚合/结算被瞬时数据库错误中断，后续扫描继续终结。 */
    @Select("SELECT t.id FROM business_task t WHERE t.task_type IN ('GENERATE','REDO_SHOT','SPEECH')"
            + " AND (t.status IN ('RUNNING','UNKNOWN') OR EXISTS(SELECT 1 FROM task_authorization a"
            + " JOIN billing_authorization b ON b.id=a.authorization_id WHERE a.task_id=t.id AND b.status NOT IN ('SETTLED','RELEASED')))"
            + " AND EXISTS(SELECT 1 FROM task_step s WHERE s.task_id=t.id)"
            + " AND NOT EXISTS(SELECT 1 FROM task_step s WHERE s.task_id=t.id AND s.status IN ('QUEUED','RUNNING','UNKNOWN'))"
            + " ORDER BY t.id LIMIT #{limit}")
    List<Long> unfinalized(@Param("limit") int limit);
}
