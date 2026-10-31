package com.vimix.asset.mapper;

import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.common.web.GeneratedId;
import java.time.Instant;
import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface StorageMapper {

    String COLUMNS = "id, owner_user_id, scope, sha256, size_bytes, mime_type, storage_key, width, height, duration_ms, created_at";

    @Select("SELECT " + COLUMNS + " FROM storage_object WHERE id = #{id}")
    Optional<ObjectRow> find(@Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM storage_object WHERE owner_user_id = #{owner} AND scope = #{scope} AND sha256 = #{sha}")
    Optional<ObjectRow> findByHash(@Param("owner") long ownerUserId, @Param("scope") String scope, @Param("sha") String sha256);

    @Insert("INSERT INTO storage_object (owner_user_id, scope, sha256, size_bytes, mime_type, storage_key, width, height,"
            + " duration_ms, created_at) SELECT #{o.ownerUserId}, #{o.scope}, #{o.sha256}, #{o.sizeBytes}, #{o.mimeType},"
            + " #{o.storageKey}, #{o.width}, #{o.height}, #{o.durationMs}, #{now}"
            + " FROM user_account WHERE id = #{o.ownerUserId} FOR SHARE")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("o") ObjectRow row, @Param("now") Instant now);

    @Delete("DELETE FROM storage_object WHERE id = #{id}")
    int delete(@Param("id") long id);

    /** 业务对象对该文件的有效引用数；为 0 时才允许物理删除。 */
    @Select("SELECT (SELECT COUNT(*) FROM asset WHERE object_id = #{id})"
            + " + (SELECT COUNT(*) FROM final_work WHERE object_id = #{id} AND status NOT IN ('PURGED','USER_DELETED','MOVED'))"
            + " + (SELECT COUNT(*) FROM candidate WHERE object_id = #{id} AND status IN ('PENDING','AVAILABLE','DISCARDED'))"
            + " + (SELECT COUNT(*) FROM candidate c JOIN automatic_video_run a ON a.task_id=c.task_id"
            + " WHERE c.object_id=#{id} AND c.status='SAVED' AND a.state IN ('WAITING','COMPOSING'))"
            + " + (SELECT COUNT(*) FROM task_audio_input ai JOIN business_task atask ON atask.id=ai.task_id"
            + " WHERE ai.object_id=#{id} AND (atask.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','UNKNOWN')"
            + " OR EXISTS(SELECT 1 FROM automatic_video_run ar WHERE ar.task_id=atask.id AND ar.state IN ('WAITING','COMPOSING'))))"
            + " + (SELECT COUNT(*) FROM task_media_input mi JOIN task_step ms ON ms.id = mi.step_id"
            + " JOIN business_task mt ON mt.id = ms.task_id"
            + " WHERE mt.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','UNKNOWN')"
            + " AND (mi.input_object_id = #{id} OR JSON_CONTAINS(mi.reference_object_ids, CAST(#{id} AS JSON))))"
            + " + (SELECT COUNT(*) FROM task_media_input di JOIN task_step ds ON ds.id=di.step_id"
            + " JOIN business_task dt ON dt.id=ds.task_id JOIN candidate dc ON dc.step_id=di.source_step_id"
            + " AND dc.task_id=dt.id AND dc.user_id=dt.user_id WHERE dc.object_id=#{id}"
            + " AND dt.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED','UNKNOWN'))"
            + " + (SELECT COUNT(*) FROM user_account WHERE avatar_object_id = #{id})"
            + " + (SELECT COUNT(*) FROM creator WHERE avatar_object_id = #{id})"
            + " + (SELECT COUNT(*) FROM reference_comment WHERE author_avatar_object_id = #{id})"
            + " + (SELECT COUNT(*) FROM reference_video WHERE cover_object_id = #{id} OR media_object_id = #{id})")
    int referenceCount(@Param("id") long id);

    @Select("SELECT COALESCE(SUM(size_bytes), 0) FROM storage_object WHERE owner_user_id = #{owner} AND scope = 'PERSISTENT'")
    long persistentBytes(@Param("owner") long ownerUserId);
}
