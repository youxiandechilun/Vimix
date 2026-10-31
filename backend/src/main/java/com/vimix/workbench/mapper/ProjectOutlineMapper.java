package com.vimix.workbench.mapper;

import com.vimix.common.web.GeneratedId;
import java.time.Instant;
import java.util.Optional;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ProjectOutlineMapper {
    record Row(long id,long userId,long projectId,long sourceTaskId,String sourceContextJson,String sourceScript,
            String bodyJson,Long detailTaskId,Long detailedPlanId,Instant createdAt,Instant savedAt,Instant updatedAt) {}
    String COLUMNS="id,user_id,project_id,source_task_id,source_context_json,source_script,body_json,detail_task_id,detailed_plan_id,created_at,saved_at,updated_at";
    @Select("SELECT "+COLUMNS+" FROM project_outline WHERE id=#{id} AND user_id=#{userId}")
    Optional<Row> find(@Param("userId") long userId,@Param("id") long id);
    @Select("SELECT "+COLUMNS+" FROM project_outline WHERE id=#{id} AND user_id=#{userId} FOR UPDATE")
    Optional<Row> lock(@Param("userId") long userId,@Param("id") long id);
    @Select("SELECT "+COLUMNS+" FROM project_outline WHERE source_task_id=#{taskId}")
    Optional<Row> bySourceTask(@Param("taskId") long taskId);
    @Select("SELECT o.* FROM project_outline o JOIN project_outline_detail_attempt a ON a.outline_id=o.id WHERE a.task_id=#{taskId}")
    Optional<Row> byDetailTask(@Param("taskId") long taskId);
    @Select("SELECT task_id FROM project_outline_detail_attempt WHERE outline_id=#{id} AND client_key=#{key}")
    Optional<Long> attempt(@Param("id") long id,@Param("key") String key);
    @Insert("INSERT INTO project_outline(user_id,project_id,source_task_id,source_context_json,source_script,created_at,updated_at)"
            +" VALUES(#{userId},#{projectId},#{taskId},CAST(#{context} AS JSON),#{script},#{now},#{now})")
    @Options(useGeneratedKeys=true,keyProperty="key.id")
    int snapshot(@Param("key") GeneratedId key,@Param("userId") long userId,@Param("projectId") long projectId,
            @Param("taskId") long taskId,@Param("context") String context,@Param("script") String script,@Param("now") Instant now);
    @Update("UPDATE project_outline SET body_json=CAST(#{body} AS JSON),saved_at=#{now},updated_at=#{now} WHERE id=#{id} AND body_json IS NULL")
    int save(@Param("id") long id,@Param("body") String body,@Param("now") Instant now);
    @Insert("INSERT INTO project_outline_detail_attempt(outline_id,client_key,task_id,created_at) VALUES(#{id},#{key},#{taskId},#{now})")
    int addAttempt(@Param("id") long id,@Param("key") String key,@Param("taskId") long taskId,@Param("now") Instant now);
    @Update("UPDATE project_outline SET detail_task_id=#{taskId},updated_at=#{now} WHERE id=#{id}")
    int detailTask(@Param("id") long id,@Param("taskId") long taskId,@Param("now") Instant now);
    @Update("UPDATE project_outline SET detailed_plan_id=#{planId},updated_at=#{now} WHERE detail_task_id=#{taskId}")
    int detailed(@Param("taskId") long taskId,@Param("planId") long planId,@Param("now") Instant now);
}
