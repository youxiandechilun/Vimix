package com.vimix.account.mapper;

import com.vimix.account.model.UserSettingRow;
import java.time.Instant;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface UserSettingMapper {

    @Select("SELECT display_timezone, download_dir, notify_in_app, notify_email, notify_sms, cache_limit_mb"
            + " FROM user_setting WHERE user_id = #{userId}")
    UserSettingRow find(@Param("userId") long userId);

    @Update("UPDATE user_setting SET display_timezone = #{s.displayTimezone}, download_dir = #{s.downloadDir},"
            + " notify_in_app = #{s.notifyInApp}, notify_email = #{s.notifyEmail}, notify_sms = #{s.notifySms},"
            + " cache_limit_mb = #{s.cacheLimitMb}, updated_at = #{now} WHERE user_id = #{userId}")
    int update(@Param("userId") long userId, @Param("s") UserSettingRow setting, @Param("now") Instant now);
}
