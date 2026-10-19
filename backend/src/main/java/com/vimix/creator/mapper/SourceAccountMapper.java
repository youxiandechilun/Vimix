package com.vimix.creator.mapper;

import com.vimix.common.web.GeneratedId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.*;

@Mapper
public interface SourceAccountMapper {
    record Account(long id, long userId, String platform, String status, String credentialCipher, String userAgent,
            Instant createdAt, Instant verifiedAt, String accountLabel, boolean enabled, String accountKeyHash,
            Instant lastUsedAt, String lastError, String verificationUrlCipher) {}
    record Policy(long userId, String strategy, Long preferredAccountId, Instant pausedUntil, Instant updatedAt, Long lastAccountId) {}
    String COLUMNS = "id,user_id,platform,status,credential_cipher,user_agent,created_at,verified_at,"
            + "account_label,enabled,account_key_hash,last_used_at,last_error,verification_url_cipher";

    @Select("SELECT " + COLUMNS + " FROM source_connection WHERE user_id=#{userId} AND platform='douyin' AND status <> 'REVOKED' ORDER BY id")
    List<Account> list(long userId);
    @Select("SELECT " + COLUMNS + " FROM source_connection WHERE user_id=#{userId} AND id=#{id} AND platform='douyin' AND status <> 'REVOKED'")
    Optional<Account> find(@Param("userId") long userId,@Param("id") long id);
    @Select("SELECT " + COLUMNS + " FROM source_connection WHERE user_id=#{userId} AND platform='douyin' AND account_key_hash=#{key} AND status <> 'REVOKED' LIMIT 1")
    Optional<Account> findIdentity(@Param("userId") long userId,@Param("key") String key);
    @Insert("INSERT INTO source_connection (user_id,platform,status,credential_cipher,account_label,enabled,created_at) VALUES (#{userId},'douyin','PENDING','',#{label},1,#{now})")
    @Options(useGeneratedKeys=true,keyProperty="key.id")
    int insert(@Param("key") GeneratedId key,@Param("userId") long userId,@Param("label") String label,@Param("now") Instant now);
    @Update("UPDATE source_connection SET credential_cipher=#{cipher},user_agent=#{ua},account_key_hash=#{key},status='CONNECTED',verified_at=#{now},last_error=NULL,verification_url_cipher=NULL WHERE user_id=#{userId} AND id=#{id} AND status <> 'REVOKED'")
    int connect(@Param("userId") long userId,@Param("id") long id,@Param("cipher") String cipher,@Param("ua") String ua,@Param("key") String key,@Param("now") Instant now);
    @Update("UPDATE source_connection SET account_label=#{label},enabled=#{enabled} WHERE user_id=#{userId} AND id=#{id} AND status <> 'REVOKED'")
    int edit(@Param("userId") long userId,@Param("id") long id,@Param("label") String label,@Param("enabled") boolean enabled);
    @Update("UPDATE source_connection SET status=#{status},last_error=#{error},verification_url_cipher=#{url} WHERE user_id=#{userId} AND id=#{id} AND status <> 'REVOKED'")
    int state(@Param("userId") long userId,@Param("id") long id,@Param("status") String status,@Param("error") String error,@Param("url") String urlCipher);
    @Update("UPDATE source_connection SET last_used_at=#{now} WHERE user_id=#{userId} AND id=#{id}")
    int used(@Param("userId") long userId,@Param("id") long id,@Param("now") Instant now);
    @Update("UPDATE source_connection SET status='CONNECTED',verified_at=#{now},last_error=NULL,verification_url_cipher=NULL WHERE user_id=#{userId} AND id=#{id} AND status <> 'REVOKED'")
    int verified(@Param("userId") long userId,@Param("id") long id,@Param("now") Instant now);
    @Update("UPDATE source_connection SET status='REVOKED',credential_cipher='',account_key_hash=NULL,enabled=0,verification_url_cipher=NULL,last_error=NULL,revoked_at=#{now} WHERE user_id=#{userId} AND id=#{id}")
    int revoke(@Param("userId") long userId,@Param("id") long id,@Param("now") Instant now);
    @Insert("INSERT IGNORE INTO source_account_policy (user_id,updated_at) VALUES (#{userId},#{now})")
    int ensurePolicy(@Param("userId") long userId,@Param("now") Instant now);
    @Select("SELECT user_id,strategy,preferred_account_id,paused_until,updated_at,last_account_id FROM source_account_policy WHERE user_id=#{userId}")
    Optional<Policy> policy(long userId);
    @Select("SELECT user_id,strategy,preferred_account_id,paused_until,updated_at,last_account_id FROM source_account_policy WHERE user_id=#{userId} FOR UPDATE")
    Policy lockPolicy(long userId);
    @Update("UPDATE source_account_policy SET strategy=#{strategy},preferred_account_id=#{preferred},updated_at=#{now} WHERE user_id=#{userId}")
    int updatePolicy(@Param("userId") long userId,@Param("strategy") String strategy,@Param("preferred") Long preferred,@Param("now") Instant now);
    @Update("UPDATE source_account_policy SET paused_until=#{until},updated_at=#{now} WHERE user_id=#{userId}")
    int pause(@Param("userId") long userId,@Param("until") Instant until,@Param("now") Instant now);
    @Update("UPDATE source_account_policy SET last_account_id=#{id} WHERE user_id=#{userId}")
    int selected(@Param("userId") long userId,@Param("id") long id);
}
