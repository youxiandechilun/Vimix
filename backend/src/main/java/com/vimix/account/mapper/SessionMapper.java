package com.vimix.account.mapper;

import java.time.Instant;
import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface SessionMapper {

    @Insert("INSERT INTO user_session (token_hash, user_id, created_at, expires_at, last_seen_at)"
            + " VALUES (#{hash}, #{userId}, #{now}, #{expiresAt}, #{now})")
    int insert(@Param("hash") String hash, @Param("userId") long userId, @Param("now") Instant now,
            @Param("expiresAt") Instant expiresAt);

    @Select("SELECT s.user_id FROM user_session s JOIN user_account u ON u.id = s.user_id"
            + " WHERE s.token_hash = #{hash} AND s.expires_at > #{now} AND u.status = 'ACTIVE'")
    Optional<Long> findActiveUser(@Param("hash") String hash, @Param("now") Instant now);

    @Update("UPDATE user_session SET last_seen_at = #{now} WHERE token_hash = #{hash}")
    int touch(@Param("hash") String hash, @Param("now") Instant now);

    @Delete("DELETE FROM user_session WHERE token_hash = #{hash}")
    int delete(@Param("hash") String hash);

    @Delete("DELETE FROM user_session WHERE user_id = #{userId} AND token_hash <> #{keepHash}")
    int deleteOthers(@Param("userId") long userId, @Param("keepHash") String keepHash);

    @Delete("DELETE FROM user_session WHERE user_id = #{userId}")
    int deleteByUserId(@Param("userId") long userId);

    @Delete("DELETE FROM user_session WHERE expires_at <= #{now}")
    int deleteExpired(@Param("now") Instant now);
}
