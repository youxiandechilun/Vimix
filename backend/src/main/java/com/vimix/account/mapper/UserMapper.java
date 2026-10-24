package com.vimix.account.mapper;

import com.vimix.account.model.UserRow;
import com.vimix.common.web.GeneratedId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface UserMapper {

    String COLUMNS = "id, account_name, password_hash, nickname, avatar_object_id, email, email_verified_at,"
            + " phone, phone_verified_at, status, is_dev, created_at";

    @Select("SELECT " + COLUMNS + " FROM user_account WHERE id = #{id}")
    Optional<UserRow> findById(@Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM user_account WHERE id = #{id} FOR UPDATE")
    Optional<UserRow> findByIdForUpdate(@Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM user_account WHERE account_name = #{name}")
    Optional<UserRow> findByAccountName(@Param("name") String name);

    @Select("SELECT " + COLUMNS + " FROM user_account WHERE email = #{email}")
    Optional<UserRow> findByEmail(@Param("email") String email);

    @Select("SELECT " + COLUMNS + " FROM user_account WHERE phone = #{phone}")
    Optional<UserRow> findByPhone(@Param("phone") String phone);

    @Insert("INSERT INTO user_account (account_name, password_hash, nickname, email, email_verified_at, phone,"
            + " phone_verified_at, status, created_at, updated_at) VALUES (#{accountName}, #{passwordHash},"
            + " #{nickname}, #{email}, #{emailVerifiedAt}, #{phone}, #{phoneVerifiedAt}, 'ACTIVE', #{now}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("accountName") String accountName,
            @Param("passwordHash") String passwordHash, @Param("nickname") String nickname,
            @Param("email") String email, @Param("emailVerifiedAt") Instant emailVerifiedAt,
            @Param("phone") String phone, @Param("phoneVerifiedAt") Instant phoneVerifiedAt,
            @Param("now") Instant now);

    @Update("UPDATE user_account SET nickname = #{nickname}, avatar_object_id = #{avatarObjectId},"
            + " updated_at = #{now} WHERE id = #{id}")
    int updateProfile(@Param("id") long id, @Param("nickname") String nickname,
            @Param("avatarObjectId") Long avatarObjectId, @Param("now") Instant now);

    @Update("UPDATE user_account SET password_hash = #{hash}, updated_at = #{now} WHERE id = #{id}")
    int updatePassword(@Param("id") long id, @Param("hash") String hash, @Param("now") Instant now);

    @Update("UPDATE user_account SET email = #{email}, email_verified_at = #{verifiedAt}, updated_at = #{now}"
            + " WHERE id = #{id}")
    int updateEmail(@Param("id") long id, @Param("email") String email, @Param("verifiedAt") Instant verifiedAt,
            @Param("now") Instant now);

    @Update("UPDATE user_account SET phone = #{phone}, phone_verified_at = #{verifiedAt}, updated_at = #{now}"
            + " WHERE id = #{id}")
    int updatePhone(@Param("id") long id, @Param("phone") String phone, @Param("verifiedAt") Instant verifiedAt,
            @Param("now") Instant now);

    @Update("UPDATE user_account SET status = #{status}, updated_at = #{now} WHERE id = #{id}")
    int updateStatus(@Param("id") long id, @Param("status") String status, @Param("now") Instant now);

    @Select("<script>SELECT " + COLUMNS + " FROM user_account"
            + "<where><if test='keyword != null'>(account_name LIKE CONCAT('%',#{keyword},'%')"
            + " OR nickname LIKE CONCAT('%',#{keyword},'%') OR email LIKE CONCAT('%',#{keyword},'%')"
            + " OR phone LIKE CONCAT('%',#{keyword},'%'))</if></where>"
            + " ORDER BY id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<UserRow> search(@Param("keyword") String keyword, @Param("limit") int limit, @Param("offset") int offset);

    @Select("<script>SELECT COUNT(*) FROM user_account"
            + "<where><if test='keyword != null'>(account_name LIKE CONCAT('%',#{keyword},'%')"
            + " OR nickname LIKE CONCAT('%',#{keyword},'%') OR email LIKE CONCAT('%',#{keyword},'%')"
            + " OR phone LIKE CONCAT('%',#{keyword},'%'))</if></where></script>")
    long count(@Param("keyword") String keyword);

    @Insert("INSERT INTO user_setting (user_id, updated_at) VALUES (#{userId}, #{now})")
    int insertSetting(@Param("userId") long userId, @Param("now") Instant now);
}
