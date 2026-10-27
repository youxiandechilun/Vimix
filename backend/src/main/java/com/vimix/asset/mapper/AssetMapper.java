package com.vimix.asset.mapper;

import com.vimix.asset.model.AssetRows.AssetListRow;
import com.vimix.asset.model.AssetRows.AssetReference;
import com.vimix.asset.model.AssetRows.AssetRow;
import com.vimix.asset.model.AssetRows.ProfileItemRow;
import com.vimix.asset.model.AssetRows.ProfileRow;
import com.vimix.common.web.GeneratedId;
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
public interface AssetMapper {

    String COLUMNS = "id, user_id, asset_type, name, description, object_id, text_content, source, source_work_id,"
            + " created_at, updated_at";
    String LIST_COLUMNS = "a.id, a.asset_type, a.name, a.description, a.object_id, LEFT(a.text_content, 120) AS text_preview,"
            + " a.source, o.size_bytes, o.mime_type, o.width, o.height, o.duration_ms, a.created_at";

    @Select("SELECT " + COLUMNS + " FROM asset WHERE id = #{id} AND user_id = #{userId}")
    Optional<AssetRow> find(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM asset WHERE user_id = #{userId} AND source_work_id = #{workId} ORDER BY id LIMIT 1")
    Optional<AssetRow> findFromWork(@Param("userId") long userId, @Param("workId") long workId);

    @Select("<script>SELECT " + LIST_COLUMNS + " FROM asset a LEFT JOIN storage_object o ON o.id = a.object_id"
            + " WHERE a.user_id = #{userId}<if test='type != null'> AND a.asset_type = #{type}</if>"
            + "<if test='keyword != null'> AND a.name LIKE CONCAT('%', #{keyword}, '%')</if>"
            + " ORDER BY a.id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<AssetListRow> list(@Param("userId") long userId, @Param("type") String type, @Param("keyword") String keyword,
            @Param("limit") int limit, @Param("offset") int offset);

    @Select("<script>SELECT COUNT(*) FROM asset a WHERE a.user_id = #{userId}<if test='type != null'> AND a.asset_type = #{type}</if>"
            + "<if test='keyword != null'> AND a.name LIKE CONCAT('%', #{keyword}, '%')</if></script>")
    long count(@Param("userId") long userId, @Param("type") String type, @Param("keyword") String keyword);

    @Select("<script>SELECT " + LIST_COLUMNS + " FROM asset a LEFT JOIN storage_object o ON o.id = a.object_id"
            + " WHERE a.user_id = #{userId} AND a.id IN <foreach item='id' collection='ids' open='(' separator=',' close=')'>#{id}</foreach></script>")
    List<AssetListRow> listByIds(@Param("userId") long userId, @Param("ids") List<Long> ids);

    @Insert("INSERT INTO asset (user_id, asset_type, name, description, object_id, text_content, source, source_work_id,"
            + " created_at, updated_at) VALUES (#{a.userId}, #{a.assetType}, #{a.name}, #{a.description}, #{a.objectId},"
            + " #{a.textContent}, #{a.source}, #{a.sourceWorkId}, #{now}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("a") AssetRow asset, @Param("now") Instant now);

    @Update("UPDATE asset SET name = #{name}, description = #{description}, text_content = COALESCE(#{text}, text_content),"
            + " updated_at = #{now} WHERE id = #{id} AND user_id = #{userId}")
    int update(@Param("userId") long userId, @Param("id") long id, @Param("name") String name,
            @Param("description") String description, @Param("text") String textContent, @Param("now") Instant now);

    @Delete("DELETE FROM asset WHERE id = #{id} AND user_id = #{userId}")
    int delete(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT 'PROJECT' AS kind, p.id AS ref_id, p.title AS label FROM project_selection s JOIN project p ON p.id = s.project_id"
            + " WHERE s.item_type = 'ASSET' AND s.item_id = #{assetId} AND p.user_id = #{userId}"
            + " UNION ALL SELECT 'SHOT', sh.id, CONCAT(p.title, ' · 镜头 ', sh.shot_no) FROM plan_shot_asset sa"
            + " JOIN plan_shot sh ON sh.id = sa.shot_id JOIN plan_version v ON v.id = sh.plan_version_id"
            + " JOIN project p ON p.id = v.project_id WHERE sa.asset_id = #{assetId} AND p.user_id = #{userId}"
            + " UNION ALL SELECT 'PROJECT', p.id, CONCAT(p.title,' · 音轨 ',t.label) FROM project_audio_track t"
            + " JOIN project p ON p.id=t.project_id WHERE t.asset_id=#{assetId} AND p.user_id=#{userId}"
            + " UNION ALL SELECT 'PROJECT',p.id,CONCAT(p.title,' · 元素 ',e.name) FROM project_canvas_element e"
            + " JOIN project p ON p.id=e.project_id WHERE p.user_id=#{userId}"
            + " AND JSON_CONTAINS(e.asset_ids_json,CAST(#{assetId} AS JSON))"
            + " UNION ALL SELECT 'PROFILE', pr.id, pr.name FROM asset_profile_item i JOIN asset_profile pr ON pr.id = i.profile_id"
            + " WHERE i.asset_id = #{assetId} AND pr.user_id = #{userId}")
    List<AssetReference> references(@Param("userId") long userId, @Param("assetId") long assetId);

    @Insert("INSERT INTO upload_session (user_id, asset_type, file_name, declared_bytes, status, created_at, updated_at)"
            + " SELECT #{userId}, #{type}, #{fileName}, #{bytes}, 'UPLOADING', #{now}, #{now}"
            + " FROM user_account WHERE id = #{userId} FOR SHARE")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertUpload(@Param("key") GeneratedId key, @Param("userId") long userId, @Param("type") String type,
            @Param("fileName") String fileName, @Param("bytes") long bytes, @Param("now") Instant now);

    @Update("UPDATE upload_session SET status = #{status}, asset_id = #{assetId}, error_code = #{errorCode}, updated_at = #{now}"
            + " WHERE id = #{id} AND status IN ('UPLOADING','VERIFYING')")
    int finishUpload(@Param("id") long id, @Param("status") String status, @Param("assetId") Long assetId,
            @Param("errorCode") String errorCode, @Param("now") Instant now);

    @Update("UPDATE upload_session SET status = 'FAILED', error_code = 'ABANDONED', updated_at = #{now}"
            + " WHERE status = 'UPLOADING' AND updated_at < #{before}")
    int abandonStaleUploads(@Param("before") Instant before, @Param("now") Instant now);

    @Select("<script>SELECT id, user_id, profile_type, name, description, facts_text, created_at, updated_at FROM asset_profile"
            + " WHERE user_id = #{userId}<if test='type != null'> AND profile_type = #{type}</if> ORDER BY id DESC</script>")
    List<ProfileRow> profiles(@Param("userId") long userId, @Param("type") String type);

    @Select("SELECT id, user_id, profile_type, name, description, facts_text, created_at, updated_at FROM asset_profile"
            + " WHERE id = #{id} AND user_id = #{userId}")
    Optional<ProfileRow> profile(@Param("userId") long userId, @Param("id") long id);

    /** 与选用、元素替换和任务提交保持 project → profile 的锁顺序。 */
    @Select("SELECT id FROM project WHERE user_id = #{userId} ORDER BY id FOR UPDATE")
    List<Long> lockProfileOwnerProjects(@Param("userId") long userId);

    @Select("SELECT id, user_id, profile_type, name, description, facts_text, created_at, updated_at FROM asset_profile"
            + " WHERE id = #{id} AND user_id = #{userId} FOR UPDATE")
    Optional<ProfileRow> lockProfile(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT p.id FROM project p WHERE p.user_id = #{userId} AND ("
            + " EXISTS(SELECT 1 FROM project_selection s WHERE s.project_id = p.id AND s.item_type = 'PROFILE' AND s.item_id = #{id})"
            + " OR EXISTS(SELECT 1 FROM project_element_binding b WHERE b.project_id = p.id AND b.profile_id = #{id})) ORDER BY p.id")
    List<Long> profileProjectReferences(@Param("userId") long userId, @Param("id") long id);

    @Delete("DELETE s FROM project_selection s JOIN project p ON p.id = s.project_id"
            + " WHERE p.user_id = #{userId} AND s.item_type = 'PROFILE' AND s.item_id = #{id}")
    int clearProfileSelections(@Param("userId") long userId, @Param("id") long id);

    @Insert("INSERT INTO asset_profile (user_id, profile_type, name, description, facts_text, created_at, updated_at)"
            + " VALUES (#{userId}, #{type}, #{name}, #{description}, #{facts}, #{now}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertProfile(@Param("key") GeneratedId key, @Param("userId") long userId, @Param("type") String type,
            @Param("name") String name, @Param("description") String description, @Param("facts") String facts,
            @Param("now") Instant now);

    @Update("UPDATE asset_profile SET name = #{name}, description = #{description}, facts_text = #{facts}, updated_at = #{now}"
            + " WHERE id = #{id} AND user_id = #{userId}")
    int updateProfile(@Param("userId") long userId, @Param("id") long id, @Param("name") String name,
            @Param("description") String description, @Param("facts") String facts, @Param("now") Instant now);

    @Delete("DELETE FROM asset_profile WHERE id = #{id} AND user_id = #{userId}")
    int deleteProfile(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT i.profile_id, i.asset_id, i.angle_label, i.sort_no, a.asset_type, a.name AS asset_name, a.object_id"
            + " FROM asset_profile_item i JOIN asset a ON a.id = i.asset_id WHERE i.profile_id = #{profileId} ORDER BY i.sort_no")
    List<ProfileItemRow> profileItems(@Param("profileId") long profileId);

    @Delete("DELETE FROM asset_profile_item WHERE profile_id = #{profileId}")
    int clearProfileItems(@Param("profileId") long profileId);

    @Insert("INSERT INTO asset_profile_item (profile_id, asset_id, angle_label, sort_no) VALUES (#{profileId}, #{assetId},"
            + " #{angle}, #{sortNo})")
    int insertProfileItem(@Param("profileId") long profileId, @Param("assetId") long assetId,
            @Param("angle") String angleLabel, @Param("sortNo") int sortNo);
}
