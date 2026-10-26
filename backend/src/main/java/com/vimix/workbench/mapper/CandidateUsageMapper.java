package com.vimix.workbench.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 候选丢弃与新的媒体快照提交串行；按文件检查其他任务共享的不可变输入。 */
@Mapper
public interface CandidateUsageMapper {
    @Select("SELECT id FROM project WHERE user_id=#{userId} ORDER BY id FOR UPDATE")
    List<Long> lockOwnerProjects(@Param("userId") long userId);

    @Select("SELECT EXISTS(SELECT 1 FROM task_media_input i JOIN task_step s ON s.id=i.step_id"
            + " JOIN business_task t ON t.id=s.task_id"
            + " WHERE t.user_id=#{userId} AND t.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','UNKNOWN')"
            + " AND s.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','UNKNOWN')"
            + " AND (i.input_object_id=#{objectId} OR JSON_CONTAINS(i.reference_object_ids,CAST(#{objectId} AS JSON))"
            + " OR EXISTS(SELECT 1 FROM candidate source WHERE source.step_id=i.source_step_id"
            + " AND source.task_id=t.id AND source.user_id=t.user_id AND source.object_id=#{objectId})))"
            + " OR EXISTS(SELECT 1 FROM task_audio_input a JOIN business_task t ON t.id=a.task_id"
            + " WHERE t.user_id=#{userId} AND t.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','UNKNOWN')"
            + " AND a.object_id=#{objectId})"
            + " OR EXISTS(SELECT 1 FROM automatic_video_run a JOIN candidate c ON c.task_id=a.task_id"
            + " AND c.user_id=a.user_id WHERE a.user_id=#{userId} AND c.object_id=#{objectId}"
            + " AND a.state IN ('WAITING','COMPOSING'))")
    boolean inUse(@Param("userId") long userId, @Param("objectId") Long objectId);
}
