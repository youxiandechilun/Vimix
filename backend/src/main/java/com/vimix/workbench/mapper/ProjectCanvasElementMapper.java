package com.vimix.workbench.mapper;

import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ProjectCanvasElementMapper {
    record ElementRow(long projectId, String elementId, String elementType, String name, String description,
            String assetIdsJson, Long planVersionId, String shotNosJson, String author, Instant createdAt, Instant updatedAt) { }

    @Select("SELECT project_id,element_id,element_type,name,description,asset_ids_json,plan_version_id,shot_nos_json,"
            + "author,created_at,updated_at FROM project_canvas_element WHERE project_id=#{projectId} ORDER BY created_at,element_id")
    List<ElementRow> list(@Param("projectId") long projectId);

    @Insert("INSERT INTO project_canvas_element(project_id,element_id,element_type,name,description,asset_ids_json,"
            + "plan_version_id,shot_nos_json,author,created_at,updated_at) VALUES(#{r.projectId},#{r.elementId},"
            + "#{r.elementType},#{r.name},#{r.description},#{r.assetIdsJson},#{r.planVersionId},#{r.shotNosJson},"
            + "#{r.author},#{now},#{now}) ON DUPLICATE KEY UPDATE element_type=VALUES(element_type),name=VALUES(name),"
            + "description=VALUES(description),asset_ids_json=VALUES(asset_ids_json),plan_version_id=VALUES(plan_version_id),"
            + "shot_nos_json=VALUES(shot_nos_json),author=VALUES(author),updated_at=VALUES(updated_at)")
    int upsert(@Param("r") ElementRow row, @Param("now") Instant now);

    @Select("SELECT DISTINCT a.asset_id FROM plan_shot_asset a JOIN plan_shot s ON s.id=a.shot_id"
            + " JOIN plan_version p ON p.id=s.plan_version_id WHERE p.project_id=#{projectId}")
    List<Long> referencedAssets(@Param("projectId") long projectId);
}
