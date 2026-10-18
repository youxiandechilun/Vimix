package com.vimix.creator.mapper;

import com.vimix.common.web.GeneratedId;
import com.vimix.creator.model.CreatorRows.ConnectionRow;
import com.vimix.creator.model.CreatorRows.CreatorListRow;
import com.vimix.creator.model.CreatorRows.CreatorRow;
import com.vimix.creator.model.CreatorRows.SyncJobRow;
import com.vimix.creator.model.CreatorRows.TagRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CreatorMapper {

    String COLUMNS = "id, user_id, platform, source_uid, nickname, signature, home_url, avatar_object_id, follower_count,"
            + " video_count, category, sync_status, synced_at, is_dev, created_at";
    String JOB_COLUMNS = "id, creator_id, user_id, requested_pages, status, fetched_count, new_count, earliest_published_at,"
            + " latest_published_at, next_cursor, has_more, stop_reason, error_message, source_name, started_at, finished_at";

    @Select("SELECT " + COLUMNS + " FROM creator WHERE id = #{id} AND user_id = #{userId}")
    Optional<CreatorRow> find(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM creator WHERE user_id = #{userId} AND platform = #{platform} AND source_uid = #{uid}")
    Optional<CreatorRow> findBySource(@Param("userId") long userId, @Param("platform") String platform,
            @Param("uid") String sourceUid);

    @Select("<script>SELECT c.id, c.nickname, c.signature, c.home_url, c.avatar_object_id, c.follower_count, c.video_count,"
            + " c.category, c.sync_status, c.synced_at, c.is_dev,"
            + " (SELECT COUNT(*) FROM reference_video r WHERE r.creator_id = c.id) AS reference_count,"
            + " (SELECT COUNT(*) FROM reference_video r WHERE r.creator_id = c.id AND r.analysis_status = 'DONE') AS analyzed_count,"
            + " (SELECT COUNT(*) FROM creator_rule cr WHERE cr.creator_id = c.id) AS rule_count,"
            + " (SELECT GROUP_CONCAT(t.name ORDER BY t.name SEPARATOR ',') FROM creator_tag_link l JOIN creator_tag t"
            + " ON t.id = l.tag_id WHERE l.creator_id = c.id) AS tag_names"
            + " FROM creator c WHERE c.user_id = #{userId}"
            + "<if test='keyword != null'> AND c.nickname LIKE CONCAT('%', #{keyword}, '%')</if>"
            + "<if test='tagId != null'> AND EXISTS (SELECT 1 FROM creator_tag_link l WHERE l.creator_id = c.id AND l.tag_id = #{tagId})</if>"
            + " ORDER BY c.created_at DESC, c.id DESC</script>")
    List<CreatorListRow> list(@Param("userId") long userId, @Param("keyword") String keyword, @Param("tagId") Long tagId);

    @Insert("INSERT INTO creator (user_id, platform, source_uid, nickname, signature, home_url, avatar_object_id,"
            + " follower_count, video_count, category, sync_status, is_dev, created_at) VALUES (#{c.userId}, #{c.platform},"
            + " #{c.sourceUid}, #{c.nickname}, #{c.signature}, #{c.homeUrl}, #{c.avatarObjectId}, #{c.followerCount},"
            + " #{c.videoCount}, #{c.category}, 'NEVER', #{c.isDev}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("c") CreatorRow creator, @Param("now") Instant now);

    @Update("UPDATE creator SET nickname = #{nickname}, signature = #{signature}, avatar_object_id = COALESCE(#{avatar}, avatar_object_id),"
            + " follower_count = #{followers}, video_count = #{videos} WHERE id = #{id}")
    int updateProfile(@Param("id") long id, @Param("nickname") String nickname, @Param("signature") String signature,
            @Param("avatar") Long avatarObjectId, @Param("followers") Long followerCount, @Param("videos") Long videoCount);

    @Update("UPDATE creator SET category = #{category} WHERE id = #{id} AND user_id = #{userId}")
    int updateCategory(@Param("userId") long userId, @Param("id") long id, @Param("category") String category);

    @Update("UPDATE creator SET sync_status = #{status}, synced_at = COALESCE(#{syncedAt}, synced_at) WHERE id = #{id}")
    int updateSync(@Param("id") long id, @Param("status") String status, @Param("syncedAt") Instant syncedAt);

    @Delete("DELETE FROM creator WHERE id = #{id} AND user_id = #{userId}")
    int delete(@Param("userId") long userId, @Param("id") long id);

    @Insert("INSERT INTO creator_sync_job (creator_id, user_id, requested_pages, status, source_name, started_at)"
            + " VALUES (#{creatorId}, #{userId}, #{pages}, 'RUNNING', #{source}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertJob(@Param("key") GeneratedId key, @Param("creatorId") long creatorId, @Param("userId") long userId,
            @Param("pages") int pages, @Param("source") String source, @Param("now") Instant now);

    @Update("UPDATE creator_sync_job SET status = #{j.status}, fetched_count = #{j.fetchedCount}, new_count = #{j.newCount},"
            + " earliest_published_at = #{j.earliestPublishedAt}, latest_published_at = #{j.latestPublishedAt},"
            + " next_cursor = #{j.nextCursor}, has_more = #{j.hasMore}, stop_reason = #{j.stopReason},"
            + " error_message = #{j.errorMessage}, finished_at = #{j.finishedAt} WHERE id = #{j.id}")
    int updateJob(@Param("j") SyncJobRow job);

    @Select("SELECT " + JOB_COLUMNS + " FROM creator_sync_job WHERE id = #{id}")
    Optional<SyncJobRow> job(@Param("id") long id);

    @Select("SELECT " + JOB_COLUMNS + " FROM creator_sync_job WHERE creator_id = #{creatorId} ORDER BY id DESC LIMIT #{limit}")
    List<SyncJobRow> jobs(@Param("creatorId") long creatorId, @Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM creator_sync_job WHERE creator_id = #{creatorId} AND status = 'RUNNING'")
    int runningJobs(@Param("creatorId") long creatorId);

    @Select("SELECT t.id, t.name, (SELECT COUNT(*) FROM creator_tag_link l WHERE l.tag_id = t.id) AS creator_count"
            + " FROM creator_tag t WHERE t.user_id = #{userId} ORDER BY t.name")
    List<TagRow> tags(@Param("userId") long userId);

    @Insert("INSERT IGNORE INTO creator_tag (user_id, name) VALUES (#{userId}, #{name})")
    int insertTag(@Param("userId") long userId, @Param("name") String name);

    @Select("SELECT id FROM creator_tag WHERE user_id = #{userId} AND name = #{name}")
    Long tagId(@Param("userId") long userId, @Param("name") String name);

    @Delete("DELETE FROM creator_tag_link WHERE creator_id = #{creatorId}")
    int clearTags(@Param("creatorId") long creatorId);

    @Insert("INSERT IGNORE INTO creator_tag_link (creator_id, tag_id) VALUES (#{creatorId}, #{tagId})")
    int linkTag(@Param("creatorId") long creatorId, @Param("tagId") long tagId);

    @Delete("DELETE FROM creator_tag WHERE user_id = #{userId} AND NOT EXISTS (SELECT 1 FROM creator_tag_link l"
            + " WHERE l.tag_id = creator_tag.id)")
    int deleteUnusedTags(@Param("userId") long userId);

    @Select("SELECT id, user_id, platform, status, credential_cipher, user_agent, created_at, verified_at"
            + " FROM source_connection WHERE user_id = #{userId} AND platform = #{platform} AND status <> 'REVOKED'"
            + " ORDER BY id DESC LIMIT 1")
    Optional<ConnectionRow> activeConnection(@Param("userId") long userId, @Param("platform") String platform);

    @Insert("INSERT INTO source_connection (user_id, platform, status, credential_cipher, user_agent, created_at, verified_at)"
            + " VALUES (#{userId}, #{platform}, 'CONNECTED', #{cipher}, #{userAgent}, #{now}, #{now})")
    int insertConnection(@Param("userId") long userId, @Param("platform") String platform, @Param("cipher") String cipher,
            @Param("userAgent") String userAgent, @Param("now") Instant now);

    @Update("UPDATE source_connection SET status = #{status}, revoked_at = IF(#{status} = 'REVOKED', #{now}, revoked_at)"
            + " WHERE user_id = #{userId} AND platform = #{platform} AND status <> 'REVOKED'")
    int updateConnectionStatus(@Param("userId") long userId, @Param("platform") String platform,
            @Param("status") String status, @Param("now") Instant now);
}
