package com.vimix.workbench.mapper;
import java.time.Instant;
import java.util.Optional;
import org.apache.ibatis.annotations.*;
@Mapper
public interface SourceAudioStrategyMapper {
    record Row(long taskId,long userId,long projectId,long planId,String mode,Long referenceId,Long sourceObjectId,
        String sourceSha256,long sourceEndMs,long totalDurationMs,String policyFingerprint,String windowsJson) { }
    @Select("SELECT task_id,user_id,project_id,plan_id,mode,reference_id,source_object_id,source_sha256,source_end_ms,total_duration_ms,policy_fingerprint,windows_json"
        +" FROM generation_source_audio WHERE task_id=#{taskId} AND user_id=#{userId}")
    Optional<Row> find(@Param("userId")long userId,@Param("taskId")long taskId);
    @Insert("INSERT INTO generation_source_audio(task_id,user_id,project_id,plan_id,mode,reference_id,source_object_id,source_sha256,source_end_ms,total_duration_ms,policy_fingerprint,windows_json,created_at)"
        +" VALUES(#{r.taskId},#{r.userId},#{r.projectId},#{r.planId},#{r.mode},#{r.referenceId},#{r.sourceObjectId},#{r.sourceSha256},#{r.sourceEndMs},#{r.totalDurationMs},#{r.policyFingerprint},#{r.windowsJson},#{now})")
    int insert(@Param("r")Row row,@Param("now")Instant now);
}
