package com.vimix.agent.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** Unit-owned incomplete video plans never become project plans before final validation. */
@Mapper
public interface AgentPlanDraftMapper {
    @Select("SELECT JSON_EXTRACT(transcription_json, '$.planDraft') FROM agent_unit"
            + " WHERE unit_id=#{unitId} AND user_id=#{userId}")
    String find(@Param("unitId") String unitId, @Param("userId") long userId);

    @Select("SELECT u.unit_id FROM agent_unit u JOIN business_task t ON t.id=u.task_id"
            + " WHERE u.user_id=#{userId} AND u.project_id=#{projectId} AND u.purpose='CHAT'"
            + " AND t.user_id=#{userId} AND t.project_id=#{projectId} AND t.status IN ('FAILED','CANCELLED')"
            + " AND JSON_EXTRACT(u.transcription_json,'$.planDraft.complete')=false"
            + " AND JSON_LENGTH(JSON_EXTRACT(u.transcription_json,'$.planDraft.pages'))>0"
            + " ORDER BY u.created_at DESC,u.unit_id DESC LIMIT 1")
    String latestIncomplete(@Param("userId") long userId, @Param("projectId") long projectId);

    @Update("UPDATE agent_unit SET transcription_json=JSON_SET(COALESCE(transcription_json,JSON_OBJECT()),"
            + " '$.planDraft',CAST(#{draft} AS JSON)) WHERE unit_id=#{unitId} AND user_id=#{userId}"
            + " AND status IN ('STARTING','RUNNING')")
    int save(@Param("unitId") String unitId, @Param("userId") long userId, @Param("draft") String draft);
}
