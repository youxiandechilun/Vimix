package com.vimix.transcription.mapper;

import com.vimix.transcription.model.TranscriptionModels.RequestRow;
import java.time.Instant;
import java.util.Optional;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface TranscriptionMapper {
    String COLUMNS = "user_id, cache_key, object_id, request_id, authorization_id, status, result_json, note, created_at, updated_at";

    @Insert("INSERT INTO transcription_request (user_id, cache_key, object_id, status, created_at, updated_at)"
            + " VALUES (#{userId}, #{cacheKey}, #{objectId}, 'READY', #{now}, #{now})"
            + " ON DUPLICATE KEY UPDATE cache_key = VALUES(cache_key)")
    int ensure(@Param("userId") long userId, @Param("cacheKey") String cacheKey, @Param("objectId") long objectId,
            @Param("now") Instant now);

    @Select("SELECT " + COLUMNS + " FROM transcription_request WHERE user_id = #{userId} AND cache_key = #{cacheKey} FOR UPDATE")
    Optional<RequestRow> lock(@Param("userId") long userId, @Param("cacheKey") String cacheKey);

    @Select("SELECT " + COLUMNS + " FROM transcription_request WHERE user_id = #{userId} AND cache_key = #{cacheKey}")
    Optional<RequestRow> find(@Param("userId") long userId, @Param("cacheKey") String cacheKey);

    @Select("SELECT " + COLUMNS + " FROM transcription_request WHERE user_id = #{userId} AND object_id = #{objectId}"
            + " ORDER BY updated_at DESC, cache_key LIMIT 1")
    Optional<RequestRow> latest(@Param("userId") long userId, @Param("objectId") long objectId);

    @Select("SELECT updated_at FROM model_connection WHERE id = #{id}")
    Optional<Instant> connectionVersion(long id);

    @Update("UPDATE transcription_request SET request_id = #{requestId}, authorization_id = #{authorizationId},"
            + " status = 'UNKNOWN', result_json = NULL, note = '转写请求已登记，结果待核', updated_at = #{now}"
            + " WHERE user_id = #{userId} AND cache_key = #{cacheKey}")
    int begin(@Param("userId") long userId, @Param("cacheKey") String cacheKey, @Param("requestId") String requestId,
            @Param("authorizationId") long authorizationId, @Param("now") Instant now);

    @Update("UPDATE transcription_request SET status = #{status}, result_json = #{resultJson}, note = #{note}, updated_at = #{now}"
            + " WHERE user_id = #{userId} AND cache_key = #{cacheKey} AND request_id = #{requestId} AND status = 'UNKNOWN'")
    int finish(@Param("userId") long userId, @Param("cacheKey") String cacheKey, @Param("requestId") String requestId,
            @Param("status") String status, @Param("resultJson") String resultJson, @Param("note") String note,
            @Param("now") Instant now);
}
