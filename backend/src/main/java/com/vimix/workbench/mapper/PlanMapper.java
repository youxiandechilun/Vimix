package com.vimix.workbench.mapper;

import com.vimix.common.web.GeneratedId;
import com.vimix.workbench.model.WorkbenchRows.PlanRow;
import com.vimix.workbench.model.WorkbenchRows.ShotAssetRow;
import com.vimix.workbench.model.WorkbenchRows.ShotRow;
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
public interface PlanMapper {

    @Select("SELECT i.shot_id,i.asset_key,i.identity_source_shot_id,i.aspect_ratio FROM project_studio_asset_plan_item i"
            + " JOIN plan_shot s ON s.id=i.shot_id WHERE s.plan_version_id=#{planId} ORDER BY s.shot_no")
    List<com.vimix.workbench.model.CreationStudioModels.AssetPlanRow> studioAssetItems(@Param("planId") long planId);

    String COLUMNS = "id, project_id, version_no, status, title, topic, script_text, voice_plan, subtitle_plan, keep_notes,"
            + " change_notes, author, is_dev, created_at, confirmed_at, output_kind, aspect_ratio";
    String SHOT_COLUMNS = "id, plan_version_id, shot_no, duration_ms, visual, copy_text, subtitle, audio_note,"
            + " generation_method, prompt, source_range, needs_update, execution_json";

    @Select("SELECT " + COLUMNS + " FROM plan_version WHERE id = #{id}")
    Optional<PlanRow> find(@Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM plan_version WHERE id = #{id} FOR UPDATE")
    Optional<PlanRow> lock(@Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM plan_version WHERE project_id = #{projectId} AND output_kind='VIDEO' AND NOT EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=plan_version.id) ORDER BY version_no DESC")
    List<PlanRow> versions(@Param("projectId") long projectId);

    @Select("SELECT " + COLUMNS + " FROM plan_version WHERE project_id = #{projectId} ORDER BY version_no DESC")
    List<PlanRow> allVersions(@Param("projectId") long projectId);

    @Select("SELECT " + COLUMNS + " FROM plan_version WHERE project_id = #{projectId} AND output_kind = 'VIDEO' AND NOT EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=plan_version.id) ORDER BY version_no DESC LIMIT 1")
    Optional<PlanRow> latest(@Param("projectId") long projectId);

    /** 保存持有项目行锁后读取当前最新版本，不使用外层事务可能已有的旧快照。 */
    @Select("SELECT " + COLUMNS + " FROM plan_version WHERE project_id = #{projectId} AND output_kind = 'VIDEO' AND NOT EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=plan_version.id) ORDER BY version_no DESC LIMIT 1 FOR UPDATE")
    Optional<PlanRow> latestForUpdate(@Param("projectId") long projectId);

    @Select("SELECT COALESCE(MAX(version_no), 0) FROM plan_version WHERE project_id = #{projectId}")
    int maxVersion(@Param("projectId") long projectId);

    @Insert("INSERT INTO plan_version (project_id, version_no, status, title, topic, script_text, voice_plan, subtitle_plan,"
            + " keep_notes, change_notes, author, is_dev, created_at, output_kind, aspect_ratio) VALUES (#{p.projectId}, #{p.versionNo}, 'DRAFT',"
            + " #{p.title}, #{p.topic}, #{p.scriptText}, #{p.voicePlan}, #{p.subtitlePlan}, #{p.keepNotes}, #{p.changeNotes},"
            + " #{p.author}, #{p.isDev}, #{now}, #{p.outputKind}, #{p.aspectRatio})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("p") PlanRow plan, @Param("now") Instant now);

    @Insert("INSERT INTO project_studio_plan(plan_id) VALUES(#{id})")
    int markStudio(@Param("id") long id);

    @Select("SELECT EXISTS(SELECT 1 FROM project_studio_plan WHERE plan_id=#{id})")
    boolean isStudio(@Param("id") long id);

    @Update("UPDATE plan_version SET status = 'CONFIRMED', confirmed_at = #{now} WHERE id = #{id} AND status = 'DRAFT'")
    int confirm(@Param("id") long id, @Param("now") Instant now);

    @Update("UPDATE plan_version SET status = 'SUPERSEDED' WHERE project_id = #{projectId} AND output_kind = 'VIDEO' AND id <> #{keepId} AND status = 'DRAFT' AND NOT EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=plan_version.id)")
    int supersedeDrafts(@Param("projectId") long projectId, @Param("keepId") long keepId);

    @Update("UPDATE plan_version SET status='SUPERSEDED' WHERE id=#{id} AND status='DRAFT' AND output_kind<>'VIDEO'")
    int supersedeImageDraft(@Param("id") long id);

    @Select("SELECT EXISTS(SELECT 1 FROM image_design WHERE plan_version_id=#{id} AND replaced_by IS NULL)")
    boolean currentImageDesign(@Param("id") long id);

    @Select("SELECT " + SHOT_COLUMNS + " FROM plan_shot WHERE plan_version_id = #{planId} ORDER BY shot_no")
    List<ShotRow> shots(@Param("planId") long planVersionId);

    @Select("SELECT " + SHOT_COLUMNS + " FROM plan_shot WHERE id = #{id}")
    Optional<ShotRow> shot(@Param("id") long id);

    @Insert("INSERT INTO plan_shot (plan_version_id, shot_no, duration_ms, visual, copy_text, subtitle, audio_note,"
            + " generation_method, prompt, source_range, needs_update, execution_json) VALUES (#{s.planVersionId}, #{s.shotNo}, #{s.durationMs},"
            + " #{s.visual}, #{s.copyText}, #{s.subtitle}, #{s.audioNote}, #{s.generationMethod}, #{s.prompt},"
            + " #{s.sourceRange}, #{s.needsUpdate}, #{s.executionJson})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertShot(@Param("key") GeneratedId key, @Param("s") ShotRow shot);

    @Select("<script>SELECT shot_id, asset_id, role FROM plan_shot_asset WHERE shot_id IN"
            + "<foreach item='id' collection='shotIds' open='(' separator=',' close=')'>#{id}</foreach>"
            + " ORDER BY shot_id, reference_order, asset_id</script>")
    List<ShotAssetRow> shotAssets(@Param("shotIds") List<Long> shotIds);

    @Insert("INSERT IGNORE INTO plan_shot_asset (shot_id, asset_id, role) VALUES (#{shotId}, #{assetId}, #{role})")
    int insertShotAsset(@Param("shotId") long shotId, @Param("assetId") long assetId, @Param("role") String role);

    @Insert("INSERT IGNORE INTO plan_shot_asset (shot_id, asset_id, role, reference_order)"
            + " VALUES (#{shotId}, #{assetId}, #{role}, #{referenceOrder})")
    int insertShotAssetOrdered(@Param("shotId") long shotId, @Param("assetId") long assetId,
            @Param("role") String role, @Param("referenceOrder") int referenceOrder);
}
