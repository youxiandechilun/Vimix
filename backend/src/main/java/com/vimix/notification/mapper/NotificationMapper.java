package com.vimix.notification.mapper;

import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface NotificationMapper {

    record NotificationRow(long id, String eventType, String objectType, long objectId, String title, String body,
            Instant createdAt, Instant readAt) {
    }

    @Insert("INSERT IGNORE INTO notification (user_id, event_type, object_type, object_id, dedup_key, title, body, created_at)"
            + " VALUES (#{userId}, #{eventType}, #{objectType}, #{objectId}, #{dedupKey}, #{title}, #{body}, #{now})")
    int insert(@Param("userId") long userId, @Param("eventType") String eventType, @Param("objectType") String objectType,
            @Param("objectId") long objectId, @Param("dedupKey") String dedupKey, @Param("title") String title,
            @Param("body") String body, @Param("now") Instant now);

    @Select("SELECT id, event_type, object_type, object_id, title, body, created_at, read_at FROM notification"
            + " WHERE user_id = #{userId} ORDER BY id DESC LIMIT #{limit}")
    List<NotificationRow> recent(@Param("userId") long userId, @Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM notification WHERE user_id = #{userId} AND read_at IS NULL")
    int unread(@Param("userId") long userId);

    @Update("UPDATE notification SET read_at = #{now} WHERE user_id = #{userId} AND read_at IS NULL")
    int markAllRead(@Param("userId") long userId, @Param("now") Instant now);
}
