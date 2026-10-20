package com.vimix.creator.mapper;

import com.vimix.common.web.GeneratedId;
import com.vimix.creator.model.CreatorRows.CommentRow;
import com.vimix.creator.model.CreatorRows.FetchStateRow;
import com.vimix.creator.model.CreatorRows.ReferenceRow;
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
public interface ReferenceMapper {

    String COLUMNS = "id, user_id, creator_id, platform, source_video_id, source_author_uid, source_author_name, title,"
            + " description, share_url, cover_object_id, media_object_id, media_status, duration_ms, published_at, like_count,"
            + " comment_count, share_count, collect_count, metrics_fetched_at, content_type, series_name, analysis_status,"
            + " is_dev, created_at";
    String COMMENT_COLUMNS = "id, reference_video_id, source_comment_id, parent_source_comment_id, author_uid, author_name,"
            + " content, like_count, reply_count, commented_at, fetched_at, is_creator_reply, creator_reply_basis, author_avatar_object_id";

    @Select("SELECT " + COLUMNS + " FROM reference_video WHERE id = #{id} AND user_id = #{userId}")
    Optional<ReferenceRow> find(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM reference_video WHERE user_id = #{userId} AND platform = #{platform}"
            + " AND source_video_id = #{videoId}")
    Optional<ReferenceRow> findBySource(@Param("userId") long userId, @Param("platform") String platform,
            @Param("videoId") String sourceVideoId);

    String REFERENCE_FILTERS = " WHERE user_id = #{userId}"
            + "<if test='creatorId != null and creatorId != 0'> AND creator_id = #{creatorId}</if>"
            + "<if test='creatorId != null and creatorId == 0'> AND creator_id IS NULL</if>"
            + "<if test='analysisStatus != null'> AND analysis_status = #{analysisStatus}</if>"
            + "<if test='seriesName != null'> AND series_name = #{seriesName}</if>"
            + "<if test='keyword != null'> AND (title LIKE CONCAT('%', #{keyword}, '%') OR source_author_name LIKE CONCAT('%', #{keyword}, '%'))</if>"
            + "<if test='titleKeyword != null'> AND title LIKE CONCAT('%', #{titleKeyword}, '%') ESCAPE '!'</if>";

    @Select("<script>SELECT " + COLUMNS + " FROM reference_video" + REFERENCE_FILTERS
            + "<choose><when test='sort == \"likes\"'> ORDER BY like_count IS NULL, like_count DESC, id DESC</when>"
            + "<when test='sort == \"comments\"'> ORDER BY comment_count IS NULL, comment_count DESC, id DESC</when>"
            + "<otherwise> ORDER BY published_at IS NULL, published_at DESC, id DESC</otherwise></choose>"
            + " LIMIT #{limit} OFFSET #{offset}</script>")
    List<ReferenceRow> listFiltered(@Param("userId") long userId, @Param("creatorId") Long creatorId,
            @Param("analysisStatus") String analysisStatus, @Param("seriesName") String seriesName,
            @Param("keyword") String keyword, @Param("titleKeyword") String titleKeyword,
            @Param("sort") String sort, @Param("limit") int limit,
            @Param("offset") int offset);

    @Select("<script>SELECT COUNT(*) FROM reference_video" + REFERENCE_FILTERS + "</script>")
    long countFiltered(@Param("userId") long userId, @Param("creatorId") Long creatorId,
            @Param("analysisStatus") String analysisStatus, @Param("seriesName") String seriesName,
            @Param("keyword") String keyword, @Param("titleKeyword") String titleKeyword);

    default List<ReferenceRow> list(long userId, Long creatorId, String analysisStatus, String seriesName,
            String keyword, String sort, int limit, int offset) {
        return listFiltered(userId, creatorId, analysisStatus, seriesName, keyword, null, sort, limit, offset);
    }

    default long count(long userId, Long creatorId, String analysisStatus, String seriesName, String keyword) {
        return countFiltered(userId, creatorId, analysisStatus, seriesName, keyword, null);
    }

    @Select("SELECT DISTINCT series_name FROM reference_video WHERE user_id = #{userId} AND creator_id = #{creatorId}"
            + " AND series_name IS NOT NULL ORDER BY series_name")
    List<String> seriesNames(@Param("userId") long userId, @Param("creatorId") long creatorId);

    @Insert("INSERT INTO reference_video (user_id, creator_id, platform, source_video_id, source_author_uid, source_author_name,"
            + " title, description, share_url, media_status, duration_ms, published_at, like_count, comment_count, share_count,"
            + " collect_count, metrics_fetched_at, analysis_status, is_dev, created_at) VALUES (#{r.userId}, #{r.creatorId},"
            + " #{r.platform}, #{r.sourceVideoId}, #{r.sourceAuthorUid}, #{r.sourceAuthorName}, #{r.title}, #{r.description},"
            + " #{r.shareUrl}, 'NOT_FETCHED', #{r.durationMs}, #{r.publishedAt}, #{r.likeCount}, #{r.commentCount},"
            + " #{r.shareCount}, #{r.collectCount}, #{r.metricsFetchedAt}, 'NONE', #{r.isDev}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("r") ReferenceRow row, @Param("now") Instant now);

    @Update("UPDATE reference_video SET title = #{r.title}, description = #{r.description}, duration_ms = COALESCE(#{r.durationMs}, duration_ms),"
            + " published_at = COALESCE(#{r.publishedAt}, published_at), like_count = COALESCE(#{r.likeCount}, like_count),"
            + " comment_count = COALESCE(#{r.commentCount}, comment_count), share_count = COALESCE(#{r.shareCount}, share_count),"
            + " collect_count = COALESCE(#{r.collectCount}, collect_count), metrics_fetched_at = #{r.metricsFetchedAt},"
            + " source_author_uid = COALESCE(#{r.sourceAuthorUid}, source_author_uid),"
            + " source_author_name = COALESCE(#{r.sourceAuthorName}, source_author_name) WHERE id = #{r.id}")
    int updateMetrics(@Param("r") ReferenceRow row);

    @Update("UPDATE reference_video SET creator_id = #{creatorId} WHERE user_id = #{userId} AND platform = #{platform}"
            + " AND source_author_uid = #{authorUid} AND creator_id IS NULL")
    int attachToCreator(@Param("userId") long userId, @Param("creatorId") long creatorId,
            @Param("platform") String platform, @Param("authorUid") String authorUid);

    @Update("UPDATE reference_video SET cover_object_id = #{objectId} WHERE id = #{id}")
    int updateCover(@Param("id") long id, @Param("objectId") long objectId);

    @Update("UPDATE reference_video SET media_object_id = #{objectId}, media_status = #{status},"
            + " duration_ms = COALESCE(#{durationMs}, duration_ms) WHERE id = #{id}")
    int updateMedia(@Param("id") long id, @Param("objectId") Long objectId, @Param("status") String status,
            @Param("durationMs") Long durationMs);

    @Update("UPDATE reference_video SET analysis_status = #{status} WHERE id = #{id}")
    int updateAnalysisStatus(@Param("id") long id, @Param("status") String status);

    @Update("UPDATE reference_video SET content_type = #{contentType}, series_name = #{seriesName} WHERE id = #{id}"
            + " AND user_id = #{userId}")
    int updateClassification(@Param("userId") long userId, @Param("id") long id,
            @Param("contentType") String contentType, @Param("seriesName") String seriesName);

    @Select("<script>SELECT " + COMMENT_COLUMNS + " FROM reference_comment WHERE reference_video_id = #{videoId}"
            + "<choose><when test='creatorOnly and parentId == null'></when><when test='parentId == null'> AND parent_source_comment_id IS NULL</when>"
            + "<otherwise> AND parent_source_comment_id = #{parentId}</otherwise></choose>"
            + "<if test='creatorOnly'> AND is_creator_reply = 1</if>"
            + "<choose><when test='sort == \"time\"'> ORDER BY commented_at DESC, id DESC</when>"
            + "<otherwise> ORDER BY like_count IS NULL, like_count DESC, id</otherwise></choose>"
            + " LIMIT #{limit} OFFSET #{offset}</script>")
    List<CommentRow> comments(@Param("videoId") long videoId, @Param("parentId") String parentId,
            @Param("creatorOnly") boolean creatorOnly, @Param("sort") String sort, @Param("limit") int limit,
            @Param("offset") int offset);

    /** 已获取范围内（顶层与回复）按点赞数排序的非空评论，供 Agent 评论摘要使用。 */
    @Select("SELECT " + COMMENT_COLUMNS + " FROM reference_comment WHERE reference_video_id = #{videoId}"
            + " AND content IS NOT NULL AND content <> '' ORDER BY like_count IS NULL, like_count DESC, id LIMIT #{limit}")
    List<CommentRow> topComments(@Param("videoId") long videoId, @Param("limit") int limit);

    @Select("SELECT " + COMMENT_COLUMNS + " FROM reference_comment WHERE reference_video_id = #{videoId}"
            + " AND is_creator_reply = 1 ORDER BY commented_at DESC LIMIT #{limit}")
    List<CommentRow> creatorComments(@Param("videoId") long videoId, @Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM reference_comment WHERE reference_video_id = #{videoId} AND is_creator_reply = 1")
    long creatorCommentCount(@Param("videoId") long videoId);

    @Select("SELECT c.author_avatar_object_id FROM reference_comment c JOIN reference_video v ON v.id = c.reference_video_id"
            + " WHERE v.user_id = #{userId} AND c.author_uid = #{uid} AND c.author_avatar_object_id IS NOT NULL LIMIT 1")
    Long avatarForAuthor(@Param("userId") long userId, @Param("uid") String uid);

    @Update("UPDATE reference_comment SET author_avatar_object_id = #{avatar} WHERE reference_video_id = #{videoId} AND source_comment_id = #{commentId}")
    int updateCommentAvatar(@Param("videoId") long videoId, @Param("commentId") String commentId, @Param("avatar") long avatar);

    @Update("UPDATE reference_comment c JOIN reference_video v ON v.id = c.reference_video_id"
            + " SET c.author_avatar_object_id = #{avatar} WHERE v.user_id = #{userId} AND c.author_uid = #{uid}")
    int updateAuthorAvatar(@Param("userId") long userId, @Param("uid") String uid, @Param("avatar") long avatar);

    @Select("<script>SELECT COUNT(*) FROM reference_comment WHERE reference_video_id = #{videoId}"
            + "<choose><when test='parentId == null'> AND parent_source_comment_id IS NULL</when>"
            + "<otherwise> AND parent_source_comment_id = #{parentId}</otherwise></choose></script>")
    long commentCount(@Param("videoId") long videoId, @Param("parentId") String parentId);

    @Insert("INSERT INTO reference_comment (reference_video_id, source_comment_id, parent_source_comment_id, author_uid,"
            + " author_name, content, like_count, reply_count, commented_at, fetched_at, is_creator_reply, creator_reply_basis)"
            + " VALUES (#{c.referenceVideoId}, #{c.sourceCommentId}, #{c.parentSourceCommentId}, #{c.authorUid},"
            + " #{c.authorName}, #{c.content}, #{c.likeCount}, #{c.replyCount}, #{c.commentedAt}, #{c.fetchedAt},"
            + " #{c.isCreatorReply}, #{c.creatorReplyBasis}) ON DUPLICATE KEY UPDATE like_count = VALUES(like_count),"
            + " reply_count = VALUES(reply_count), fetched_at = VALUES(fetched_at), author_name = COALESCE(VALUES(author_name), author_name),"
            + " author_uid = COALESCE(VALUES(author_uid), author_uid), content = VALUES(content),"
            + " is_creator_reply = COALESCE(VALUES(is_creator_reply), is_creator_reply), creator_reply_basis = VALUES(creator_reply_basis)")
    int upsertComment(@Param("c") CommentRow comment);

    @Select("SELECT reference_video_id, parent_key, next_cursor, has_more, fetched_count, sort_basis, fetched_at, source_account_id"
            + " FROM comment_fetch_state WHERE reference_video_id = #{videoId} AND parent_key = #{parentKey}")
    Optional<FetchStateRow> fetchState(@Param("videoId") long videoId, @Param("parentKey") String parentKey);

    @Insert("INSERT INTO comment_fetch_state (reference_video_id, parent_key, next_cursor, has_more, fetched_count,"
            + " sort_basis, fetched_at, source_account_id) VALUES (#{s.referenceVideoId}, #{s.parentKey}, #{s.nextCursor}, #{s.hasMore},"
            + " #{s.fetchedCount}, #{s.sortBasis}, #{s.fetchedAt}, #{s.sourceAccountId}) ON DUPLICATE KEY UPDATE next_cursor = VALUES(next_cursor),"
            + " has_more = VALUES(has_more), fetched_count = VALUES(fetched_count), fetched_at = VALUES(fetched_at), source_account_id = VALUES(source_account_id)")
    int saveFetchState(@Param("s") FetchStateRow state);
}
