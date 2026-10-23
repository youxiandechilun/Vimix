package com.vimix.agent.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 转写证据归属于已认证单元，不接受模型自行提供的覆盖状态。 */
@Mapper
public interface AgentTranscriptMapper {
    @Update("UPDATE agent_unit SET transcription_json = #{result} WHERE unit_id = #{unitId} AND user_id = #{userId}"
            + " AND (transcription_json IS NULL OR (JSON_EXTRACT(transcription_json, '$.available') = false"
            + " AND JSON_EXTRACT(#{result}, '$.available') = true))")
    int save(@Param("unitId") String unitId, @Param("userId") long userId, @Param("result") String result);

    @Select("SELECT transcription_json FROM agent_unit WHERE unit_id = #{unitId} AND user_id = #{userId}")
    String find(@Param("unitId") String unitId, @Param("userId") long userId);
}
