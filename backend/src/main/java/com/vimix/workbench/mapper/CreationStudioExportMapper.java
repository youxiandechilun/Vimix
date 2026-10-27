package com.vimix.workbench.mapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** Read-only, owner-scoped keyset pages for a local project archive. */
@Mapper
public interface CreationStudioExportMapper {
    record MediaRow(long id,long userId,long projectId,String kind,String title,Long objectId,
            String status,boolean isDev,Instant expiresAt,boolean permanent,Long movedAssetId) { }

    @Select("SELECT c.id,c.user_id,c.project_id,c.kind,c.title,c.object_id,c.status,c.is_dev,c.expires_at,"
            + "FALSE AS permanent,NULL AS moved_asset_id FROM candidate c"
            + " JOIN business_task t ON t.id=c.task_id AND t.user_id=c.user_id AND t.project_id=c.project_id"
            + " WHERE c.user_id=#{userId} AND c.project_id=#{projectId} AND c.id>#{afterId} ORDER BY c.id LIMIT #{limit}")
    List<MediaRow> candidates(@Param("userId") long userId,@Param("projectId") long projectId,
            @Param("afterId") long afterId,@Param("limit") int limit);

    @Select("SELECT w.id,w.user_id,w.project_id,w.work_type AS kind,w.title,w.object_id,w.status,w.is_dev,w.expires_at,"
            + "w.permanent,w.moved_asset_id FROM final_work w WHERE w.user_id=#{userId} AND w.project_id=#{projectId}"
            + " AND w.id>#{afterId} ORDER BY w.id LIMIT #{limit}")
    List<MediaRow> works(@Param("userId") long userId,@Param("projectId") long projectId,
            @Param("afterId") long afterId,@Param("limit") int limit);

    @Select("SELECT text_content FROM candidate WHERE id=#{id} AND user_id=#{userId} AND project_id=#{projectId}"
            + " AND OCTET_LENGTH(text_content)<=2097152")
    Optional<String> candidateText(@Param("userId") long userId,@Param("projectId") long projectId,@Param("id") long id);

    @Select("SELECT text_content FROM final_work WHERE id=#{id} AND user_id=#{userId} AND project_id=#{projectId}"
            + " AND OCTET_LENGTH(text_content)<=2097152")
    Optional<String> workText(@Param("userId") long userId,@Param("projectId") long projectId,@Param("id") long id);
}
