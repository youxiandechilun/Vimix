package com.vimix.workbench.mapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.*;

@Mapper
public interface GenerationQualityMapper {
    record Row(long stepId,long taskId,long userId,long authorizationId,long modelId,String policyJson,Long reviewTaskId,
            String state,String reportJson,Instant createdAt,Instant updatedAt) { }
    String COLUMNS="step_id,task_id,user_id,authorization_id,model_id,policy_json,review_task_id,state,report_json,created_at,updated_at";
    @Insert("INSERT INTO generation_quality_review ("+COLUMNS+") VALUES (#{r.stepId},#{r.taskId},#{r.userId},#{r.authorizationId},"
            +"#{r.modelId},#{r.policyJson},#{r.reviewTaskId},#{r.state},#{r.reportJson},#{r.createdAt},#{r.updatedAt})")
    int insert(@Param("r") Row row);
    @Select("SELECT "+COLUMNS+" FROM generation_quality_review WHERE step_id=#{id}") Optional<Row> find(long id);
    @Select("SELECT "+COLUMNS+" FROM generation_quality_review WHERE step_id=#{stepId} AND user_id=#{userId} AND task_id=#{taskId} FOR UPDATE")
    Optional<Row> lockOwned(long userId,long taskId,long stepId);
    @Select("SELECT "+COLUMNS+" FROM generation_quality_review WHERE task_id=#{id} ORDER BY step_id") List<Row> byTask(long id);
    @Select("SELECT "+COLUMNS+" FROM generation_quality_review WHERE review_task_id=#{id}") Optional<Row> byReviewTask(long id);
    @Select("SELECT "+COLUMNS+" FROM generation_quality_review WHERE state='RUNNING' ORDER BY updated_at LIMIT 50") List<Row> running();
    @Select("SELECT "+"q.step_id,q.task_id,q.user_id,q.authorization_id,q.model_id,q.policy_json,q.review_task_id,q.state,q.report_json,q.created_at,q.updated_at"
            +" FROM generation_quality_review q JOIN business_task t ON t.id=q.task_id WHERE q.state='PENDING' AND t.status IN ('FAILED','PARTIAL','CANCELLED','SUCCEEDED') ORDER BY q.updated_at LIMIT 100")
    List<Row> closedPending();
    @Update("UPDATE generation_quality_review SET state='RUNNING',review_task_id=#{childId},updated_at=#{now} WHERE step_id=#{stepId} AND state='PENDING'")
    int start(long stepId,long childId,Instant now);
    @Update("UPDATE generation_quality_review SET state=#{state},report_json=#{report},updated_at=#{now} WHERE step_id=#{stepId} AND state IN ('PENDING','RUNNING')")
    int finish(long stepId,String state,String report,Instant now);
    @Update("UPDATE generation_quality_review SET state=#{state},report_json=#{report},updated_at=#{now} WHERE step_id=#{stepId} AND user_id=#{userId} AND task_id=#{taskId} AND state='NEEDS_REVIEW' AND report_json=CAST(#{expectedReport} AS JSON)")
    int reparse(long userId,long taskId,long stepId,String expectedReport,String state,String report,Instant now);
    @Update("UPDATE generation_quality_review SET state='ACCEPTED',updated_at=#{now} WHERE step_id=#{stepId} AND user_id=#{userId} AND state IN ('REWORK','NEEDS_REVIEW')")
    int accept(long userId,long stepId,Instant now);
}
