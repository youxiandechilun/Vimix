package com.vimix.agent.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 转写及逐镜取帧证据归属于已认证单元，不接受模型自行提供的覆盖状态。 */
@Mapper
public interface AgentTranscriptMapper {
    @Update("UPDATE agent_unit SET transcription_json = JSON_MERGE_PATCH(COALESCE(transcription_json, JSON_OBJECT()),"
            + " CAST(#{result} AS JSON)) WHERE unit_id = #{unitId} AND user_id = #{userId}"
            + " AND (transcription_json IS NULL OR JSON_EXTRACT(transcription_json, '$.available') IS NULL"
            + " OR (JSON_EXTRACT(transcription_json, '$.available') = false"
            + " AND JSON_EXTRACT(#{result}, '$.available') = true))")
    int save(@Param("unitId") String unitId, @Param("userId") long userId, @Param("result") String result);

    /** 帧按稳定标签合并，连续页或并行取帧都不会覆盖已取得的其他页；不保存图片正文。 */
    @Update("UPDATE agent_unit SET transcription_json = JSON_SET(COALESCE(transcription_json, JSON_OBJECT()),"
            + " '$.visualEvidence', JSON_MERGE_PATCH(COALESCE(JSON_EXTRACT(transcription_json, '$.visualEvidence'),"
            + " JSON_OBJECT()), CAST(#{visual} AS JSON))) WHERE unit_id = #{unitId} AND user_id = #{userId}")
    int mergeVisual(@Param("unitId") String unitId, @Param("userId") long userId, @Param("visual") String visual);

    @Select("SELECT transcription_json FROM agent_unit WHERE unit_id = #{unitId} AND user_id = #{userId}")
    String find(@Param("unitId") String unitId, @Param("userId") long userId);
}
