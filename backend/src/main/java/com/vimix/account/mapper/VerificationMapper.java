package com.vimix.account.mapper;

import com.vimix.account.model.AuthModels.ChannelRow;
import com.vimix.account.model.AuthModels.DevMailRow;
import com.vimix.account.model.AuthModels.MethodRow;
import com.vimix.account.model.AuthModels.PolicyRow;
import com.vimix.account.model.AuthModels.VerificationRow;
import com.vimix.common.web.GeneratedId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface VerificationMapper {

    @Select("SELECT id FROM user_account WHERE id = #{id} FOR SHARE")
    Optional<Long> lockUser(@Param("id") long id);

    @Select("SELECT id, channel, target, purpose, user_id, code_hash, attempts, created_at, expires_at,"
            + " consumed_at, invalidated_at FROM verification_code WHERE channel = #{channel}"
            + " AND target = #{target} AND purpose = #{purpose} ORDER BY id DESC LIMIT 1")
    Optional<VerificationRow> latest(@Param("channel") String channel, @Param("target") String target,
            @Param("purpose") String purpose);

    @Select("SELECT id, channel, target, purpose, user_id, code_hash, attempts, created_at, expires_at,"
            + " consumed_at, invalidated_at FROM verification_code WHERE channel = #{channel}"
            + " AND target = #{target} AND purpose = #{purpose} ORDER BY id DESC LIMIT 1 FOR UPDATE")
    Optional<VerificationRow> lockLatest(@Param("channel") String channel, @Param("target") String target,
            @Param("purpose") String purpose);

    @Insert("<script>INSERT INTO verification_code (channel, target, purpose, user_id, code_hash, created_at, expires_at)"
            + " SELECT #{channel}, #{target}, #{purpose}, #{userId}, #{codeHash}, #{now}, #{expiresAt}"
            + "<if test='userId != null'> FROM user_account WHERE id = #{userId} FOR SHARE</if></script>")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("channel") String channel, @Param("target") String target, @Param("purpose") String purpose,
            @Param("userId") Long userId, @Param("codeHash") String codeHash, @Param("now") Instant now,
            @Param("expiresAt") Instant expiresAt);

    /** 投递失败只移除本次生成的验证码，使用户可立即重试；不会影响其他请求。 */
    @Delete("DELETE FROM verification_code WHERE id = #{id} AND consumed_at IS NULL")
    int deleteFailedDelivery(@Param("id") long id);

    /** 仅恢复该次失败投递确实作废、尚未消费且仍有效的上一验证码。 */
    @Update("UPDATE verification_code SET invalidated_at = NULL WHERE id = #{id}"
            + " AND invalidated_at = #{invalidatedAt} AND consumed_at IS NULL AND expires_at > #{now}")
    int restoreAfterFailedDelivery(@Param("id") long id, @Param("invalidatedAt") Instant invalidatedAt,
            @Param("now") Instant now);

    @Update("UPDATE verification_code SET invalidated_at = #{now} WHERE channel = #{channel} AND target = #{target}"
            + " AND purpose = #{purpose} AND consumed_at IS NULL AND invalidated_at IS NULL")
    int invalidateOpen(@Param("channel") String channel, @Param("target") String target,
            @Param("purpose") String purpose, @Param("now") Instant now);

    @Update("UPDATE verification_code SET attempts = attempts + 1,"
            + " invalidated_at = IF(attempts + 1 >= #{maxAttempts}, #{now}, invalidated_at)"
            + " WHERE id = #{id} AND consumed_at IS NULL AND invalidated_at IS NULL")
    int recordFailure(@Param("id") long id, @Param("maxAttempts") int maxAttempts, @Param("now") Instant now);

    @Update("UPDATE verification_code SET consumed_at = #{now} WHERE id = #{id} AND consumed_at IS NULL"
            + " AND invalidated_at IS NULL AND expires_at > #{now}")
    int consume(@Param("id") long id, @Param("now") Instant now);

    @Select("SELECT code_length, ttl_seconds, resend_seconds, max_attempts FROM verification_policy WHERE id = 1")
    PolicyRow policy();

    @Update("UPDATE verification_policy SET code_length = #{p.codeLength}, ttl_seconds = #{p.ttlSeconds},"
            + " resend_seconds = #{p.resendSeconds}, max_attempts = #{p.maxAttempts}, updated_at = #{now} WHERE id = 1")
    int updatePolicy(@Param("p") PolicyRow policy, @Param("now") Instant now);

    String CHANNEL_COLUMNS = "channel, provider, status, sender, secret_env, config_json, last_test_at, last_test_result, secret_ciphertext, config_version";

    @Select("SELECT " + CHANNEL_COLUMNS + " FROM message_channel"
            + " WHERE channel = #{channel}")
    ChannelRow channel(@Param("channel") String channel);

    @Select("SELECT " + CHANNEL_COLUMNS + " FROM message_channel WHERE channel = #{channel} FOR UPDATE")
    ChannelRow lockChannel(@Param("channel") String channel);

    @Select("SELECT COUNT(*) FROM message_channel WHERE secret_ciphertext IS NOT NULL AND secret_ciphertext <> ''")
    long configuredChannelSecrets();

    @Select("SELECT " + CHANNEL_COLUMNS + " FROM message_channel"
            + " ORDER BY channel")
    List<ChannelRow> channels();

    @Update("UPDATE message_channel SET provider = #{provider}, status = #{status}, sender = #{sender},"
            + " secret_env = NULL, secret_ciphertext = #{secretCiphertext}, config_json = #{configJson},"
            + " last_test_at = NULL, last_test_result = NULL, config_version = config_version + 1, updated_at = #{now}"
            + " WHERE channel = #{channel} AND config_version = #{version}")
    int updateChannel(@Param("channel") String channel, @Param("provider") String provider,
            @Param("status") String status, @Param("sender") String sender, @Param("secretCiphertext") String secretCiphertext,
            @Param("configJson") String configJson, @Param("version") long version, @Param("now") Instant now);

    @Update("UPDATE message_channel SET last_test_at = #{now}, last_test_result = #{result}, status = #{status},"
            + " updated_at = #{now} WHERE channel = #{channel} AND config_version = #{version}")
    int recordTest(@Param("channel") String channel, @Param("status") String status,
            @Param("result") String result, @Param("version") long version, @Param("now") Instant now);

    @Select("SELECT method, enabled FROM registration_method ORDER BY FIELD(method,'PASSWORD','EMAIL','PHONE')")
    List<MethodRow> methods();

    @Update("UPDATE registration_method SET enabled = #{enabled}, updated_at = #{now}, updated_by = #{adminId}"
            + " WHERE method = #{method}")
    int updateMethod(@Param("method") String method, @Param("enabled") boolean enabled,
            @Param("adminId") long adminId, @Param("now") Instant now);

    @Insert("INSERT INTO dev_mailbox_message (channel, target, content, created_at)"
            + " VALUES (#{channel}, #{target}, #{content}, #{now})")
    int insertDevMail(@Param("channel") String channel, @Param("target") String target,
            @Param("content") String content, @Param("now") Instant now);

    @Select("SELECT id, channel, target, content, created_at FROM dev_mailbox_message"
            + " ORDER BY id DESC LIMIT #{limit}")
    List<DevMailRow> recentDevMail(@Param("limit") int limit);
}
