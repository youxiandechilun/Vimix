package com.vimix.workbench.mapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.*;

@Mapper
public interface AutomaticVideoMapper {
    record Run(long taskId, long userId, long projectId, long planVersionId, String mode,
            Long composeTaskId, String state, String errorMessage, Instant createdAt, Instant updatedAt) {}

    @Insert("INSERT INTO automatic_video_run(task_id,user_id,project_id,plan_version_id,mode,created_at,updated_at)"
            + " VALUES(#{taskId},#{userId},#{projectId},#{planId},#{mode},#{now},#{now})")
    int insert(@Param("taskId") long taskId, @Param("userId") long userId, @Param("projectId") long projectId,
            @Param("planId") long planId, @Param("mode") String mode, @Param("now") Instant now);

    @Select("SELECT * FROM automatic_video_run WHERE plan_version_id=#{planId} ORDER BY created_at DESC,task_id DESC LIMIT 1")
    Optional<Run> forPlan(@Param("planId") long planId);

    @Select("SELECT * FROM automatic_video_run WHERE task_id=#{taskId}")
    Optional<Run> find(@Param("taskId") long taskId);

    @Select("SELECT a.* FROM automatic_video_run a JOIN business_task t ON t.id=a.task_id"
            + " WHERE a.state IN ('WAITING','COMPOSING') AND (a.compose_task_id IS NOT NULL"
            + " OR t.status IN ('SUCCEEDED','FAILED','PARTIAL','CANCELLED')) ORDER BY a.updated_at LIMIT 20")
    List<Run> pending();

    @Update("UPDATE automatic_video_run SET compose_task_id=#{composeId},state='COMPOSING',error_message=NULL,updated_at=#{now}"
            + " WHERE task_id=#{taskId} AND compose_task_id IS NULL AND state='WAITING'")
    int linkCompose(@Param("taskId") long taskId, @Param("composeId") long composeId, @Param("now") Instant now);

    @Update("UPDATE automatic_video_run SET state=#{state},error_message=#{message},updated_at=#{now}"
            + " WHERE task_id=#{taskId} AND state IN ('WAITING','COMPOSING')")
    int finish(@Param("taskId") long taskId, @Param("state") String state, @Param("message") String message, @Param("now") Instant now);
}
