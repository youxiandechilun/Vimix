package com.vimix.workbench.mapper;

import com.vimix.workbench.model.CreationStudioModels.Row;
import com.vimix.workbench.model.CreationStudioModels.AssetPlanRow;
import java.util.List;
import java.time.Instant;
import java.util.Optional;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CreationStudioMapper {
    @Update("UPDATE project_studio_plan SET workshop='MEDIA' WHERE plan_id=#{planId}")
    int markMedia(@Param("planId") long planId);

    @Select("SELECT DISTINCT p.id FROM plan_version p JOIN plan_shot s ON s.plan_version_id=p.id"
            + " JOIN project_studio_asset_plan_item i ON i.shot_id=s.id WHERE p.project_id=#{projectId} ORDER BY p.id DESC LIMIT 50")
    List<Long> assetPlanIds(@Param("projectId") long projectId);

    @Select("SELECT project_id, revision, document_json, updated_at FROM project_studio_document WHERE project_id=#{projectId}")
    Optional<Row> find(@Param("projectId") long projectId);

    /** 所有写者先取得项目行锁，再用当前读读取文档，避免旧事务快照。 */
    @Select("SELECT project_id, revision, document_json, updated_at FROM project_studio_document WHERE project_id=#{projectId} FOR UPDATE")
    Optional<Row> lock(@Param("projectId") long projectId);

    @Insert("INSERT INTO project_studio_document(project_id,revision,document_json,updated_at) VALUES(#{projectId},1,#{document},#{now})")
    int insert(@Param("projectId") long projectId, @Param("document") String document, @Param("now") Instant now);

    @Update("UPDATE project_studio_document SET revision=revision+1,document_json=#{document},updated_at=#{now}"
            + " WHERE project_id=#{projectId} AND revision=#{revision}")
    int update(@Param("projectId") long projectId, @Param("revision") long revision,
            @Param("document") String document, @Param("now") Instant now);

    @Insert("INSERT INTO project_studio_asset_plan_item(shot_id,asset_key,identity_source_shot_id,aspect_ratio)"
            + " VALUES(#{r.shotId},#{r.assetKey},#{r.identitySourceShotId},#{r.aspectRatio})")
    int insertAssetPlan(@Param("r") AssetPlanRow row);

    @Select("SELECT i.shot_id,i.asset_key,i.identity_source_shot_id,i.aspect_ratio FROM project_studio_asset_plan_item i"
            + " JOIN plan_shot s ON s.id=i.shot_id WHERE s.plan_version_id=#{planId} ORDER BY s.shot_no")
    List<AssetPlanRow> assetPlanItems(@Param("planId") long planId);
}
