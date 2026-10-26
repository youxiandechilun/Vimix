package com.vimix.workbench.mapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.*;

@Mapper
public interface GenerationLateRecoveryMapper {
    record RecoveryRow(long stepId,long taskId,long userId,String state,String claimToken,Instant leaseUntil,
            Long candidateId,Instant checkedAt,Instant retrievedAt,String message) {}
    String COLUMNS="step_id,task_id,user_id,state,claim_token,lease_until,candidate_id,checked_at,retrieved_at,message";

    @Select("SELECT "+COLUMNS+" FROM generation_late_recovery WHERE step_id=#{id}")
    Optional<RecoveryRow> find(@Param("id") long stepId);

    @Select("SELECT "+COLUMNS+" FROM generation_late_recovery WHERE task_id=#{id} ORDER BY step_id")
    List<RecoveryRow> byTask(@Param("id") long taskId);

    @Select("SELECT EXISTS(SELECT 1 FROM generation_late_recovery WHERE task_id=#{id} AND state='CHECKING' AND lease_until>#{now})")
    boolean checking(@Param("id") long taskId,@Param("now") Instant now);

    @Select("SELECT EXISTS(SELECT 1 FROM media_delivery_unit u JOIN task_authorization a ON a.authorization_id=u.authorization_id"
            + " JOIN business_task t ON t.id=a.task_id JOIN task_step s ON s.task_id=t.id AND s.id=u.task_step_id"
            + " WHERE s.id=#{stepId} AND t.id=#{taskId} AND t.user_id=#{userId} AND a.media_kind=s.step_type AND u.status='WAIVED')")
    boolean waived(@Param("userId") long userId,@Param("taskId") long taskId,@Param("stepId") long stepId);

    // 调用者持有原项目行锁；过期 claim 可以接管，已找回的记录永不重置。
    @Insert("INSERT INTO generation_late_recovery(step_id,task_id,user_id,state,claim_token,lease_until,checked_at,message)"
            + " VALUES(#{stepId},#{taskId},#{userId},'CHECKING',#{token},#{until},#{now},'正在核实原请求并下载结果')"
            + " ON DUPLICATE KEY UPDATE state='CHECKING',claim_token=#{token},lease_until=#{until},checked_at=#{now},message='正在核实原请求并下载结果'")
    int claim(@Param("userId") long userId,@Param("taskId") long taskId,@Param("stepId") long stepId,
            @Param("token") String token,@Param("until") Instant until,@Param("now") Instant now);

    @Update("UPDATE generation_late_recovery SET lease_until=#{until} WHERE step_id=#{stepId} AND state='CHECKING' AND claim_token=#{token}")
    int renew(@Param("stepId") long stepId,@Param("token") String token,@Param("until") Instant until);

    @Update("UPDATE generation_late_recovery SET state=#{state},candidate_id=#{candidateId},retrieved_at=#{retrievedAt},"
            + " checked_at=#{now},message=#{message},claim_token=NULL,lease_until=NULL WHERE step_id=#{stepId} AND state='CHECKING' AND claim_token=#{token}")
    int finish(@Param("stepId") long stepId,@Param("token") String token,@Param("state") String state,
            @Param("candidateId") Long candidateId,@Param("retrievedAt") Instant retrievedAt,@Param("now") Instant now,@Param("message") String message);
}
