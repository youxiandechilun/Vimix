package com.vimix.workbench.mapper;

import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.model.ImageDesignModels.Row;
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
public interface ImageDesignMapper {
    String COLUMNS = "id, project_id, plan_version_id, design_json, created_at";

    @Select("SELECT d.id,d.project_id,d.plan_version_id,d.design_json,d.created_at FROM image_design d"
            + " JOIN plan_version p ON p.id=d.plan_version_id WHERE d.project_id=#{projectId} ORDER BY p.version_no DESC,d.id DESC LIMIT 100")
    List<Row> list(@Param("projectId") long projectId);

    @Select("SELECT d.id,d.project_id,d.plan_version_id,d.design_json,d.created_at FROM image_design d"
            + " JOIN plan_version p ON p.id=d.plan_version_id WHERE d.project_id=#{projectId} ORDER BY p.version_no DESC,d.id DESC LIMIT #{limit} OFFSET #{offset}")
    List<Row> page(@Param("projectId") long projectId, @Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM image_design WHERE project_id=#{projectId}")
    long count(@Param("projectId") long projectId);

    @Select("SELECT " + COLUMNS + " FROM image_design WHERE id = #{id}")
    Optional<Row> find(@Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM image_design WHERE plan_version_id=#{planId} AND replaced_by IS NULL")
    Optional<Row> currentByPlan(@Param("planId") long planId);

    @Update("UPDATE image_design SET replaced_by = #{newId} WHERE id = #{id} AND replaced_by IS NULL")
    int replaceCurrent(@Param("id") long id, @Param("newId") long newId);

    @Insert("INSERT INTO image_design(project_id, plan_version_id, design_json, created_at)"
            + " VALUES(#{projectId}, #{planId}, #{body}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("projectId") long projectId, @Param("planId") long planId,
            @Param("body") String body, @Param("now") Instant now);

    @Insert("INSERT IGNORE INTO agent_image_inspection(unit_id, asset_id) VALUES(#{unitId}, #{assetId})")
    int inspected(@Param("unitId") String unitId, @Param("assetId") long assetId);

    @Select("SELECT asset_id FROM agent_image_inspection WHERE unit_id = #{unitId}")
    List<Long> inspectedAssets(@Param("unitId") String unitId);

    @Insert("INSERT INTO image_design(project_id, plan_version_id, design_json, created_at)"
            + " SELECT #{projectId},#{targetPlanId},design_json,#{now} FROM image_design WHERE plan_version_id=#{sourcePlanId}")
    int copyForPlan(@Param("sourcePlanId") long sourcePlanId, @Param("targetPlanId") long targetPlanId,
            @Param("projectId") long projectId, @Param("now") Instant now);

    @Update("UPDATE image_design td JOIN plan_version tp ON tp.id=td.plan_version_id"
            + " JOIN plan_version sp ON sp.project_id=#{sourceId} AND sp.version_no=tp.version_no"
            + " JOIN image_design sd ON sd.plan_version_id=sp.id JOIN image_design sn ON sn.id=sd.replaced_by"
            + " JOIN plan_version np ON np.id=sn.plan_version_id"
            + " JOIN plan_version nt ON nt.project_id=#{targetId} AND nt.version_no=np.version_no"
            + " JOIN image_design tn ON tn.plan_version_id=nt.id SET td.replaced_by=tn.id WHERE td.project_id=#{targetId}")
    int copyReplacementLinks(@Param("sourceId") long sourceId, @Param("targetId") long targetId);

    @Update("UPDATE plan_version p JOIN image_design d ON d.plan_version_id=p.id SET p.status='SUPERSEDED'"
            + " WHERE d.project_id=#{projectId} AND d.replaced_by IS NOT NULL AND p.output_kind<>'VIDEO'")
    int supersedeCopiedHistory(@Param("projectId") long projectId);
}
