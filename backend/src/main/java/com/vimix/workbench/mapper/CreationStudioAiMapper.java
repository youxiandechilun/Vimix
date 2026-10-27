package com.vimix.workbench.mapper;

import com.vimix.workbench.model.CreationStudioAiModels.Row;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.*;

@Mapper
public interface CreationStudioAiMapper {
    String COLUMNS="task_id,project_id,operation,source_revision,request_hash,source_document,result_json,created_at,updated_at";
    @Select("SELECT "+COLUMNS+" FROM project_studio_ai WHERE task_id=#{taskId} AND project_id=#{projectId}")
    Optional<Row> find(@Param("projectId") long projectId,@Param("taskId") long taskId);
    @Select("SELECT "+COLUMNS+" FROM project_studio_ai WHERE project_id=#{projectId} ORDER BY task_id DESC LIMIT 10")
    List<Row> recent(@Param("projectId") long projectId);
    @Select("SELECT s.task_id FROM project_studio_ai s JOIN business_task t ON t.id=s.task_id"
            +" WHERE s.project_id=#{projectId} AND t.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','UNKNOWN') LIMIT 1")
    Optional<Long> active(@Param("projectId") long projectId);
    @Insert("INSERT INTO project_studio_ai(task_id,project_id,operation,source_revision,request_hash,source_document,created_at,updated_at)"
            +" VALUES(#{r.taskId},#{r.projectId},#{r.operation},#{r.sourceRevision},#{r.requestHash},#{r.sourceDocument},#{now},#{now})")
    int insert(@Param("r") Row row,@Param("now") Instant now);
    @Update("UPDATE project_studio_ai SET result_json=#{result},updated_at=#{now} WHERE task_id=#{taskId} AND result_json IS NULL")
    int result(@Param("taskId") long taskId,@Param("result") String result,@Param("now") Instant now);
    @Select("SELECT t.id FROM business_task t WHERE t.task_type='STUDIO' AND t.status='RUNNING'"
            +" AND t.sdk_unit_id IS NULL AND t.created_at < #{before}")
    List<Long> interrupted(@Param("before") Instant before);
}
