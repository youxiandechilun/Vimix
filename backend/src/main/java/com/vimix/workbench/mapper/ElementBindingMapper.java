package com.vimix.workbench.mapper;

import com.vimix.workbench.model.WorkbenchRows.ElementBindingRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ElementBindingMapper {

    @Select("SELECT id FROM project WHERE id=#{projectId} AND user_id=#{userId} FOR UPDATE")
    Optional<Long> lockProject(@Param("userId") long userId, @Param("projectId") long projectId);

    @Select("SELECT project_id, element_id, analysis_id, element_type, action, asset_id, profile_id, text_value, updated_at"
            + " FROM project_element_binding WHERE project_id = #{projectId} ORDER BY element_id")
    List<ElementBindingRow> list(@Param("projectId") long projectId);

    @Insert("INSERT INTO project_element_binding (project_id, element_id, analysis_id, element_type, action, asset_id,"
            + " profile_id, text_value, updated_at) VALUES (#{b.projectId}, #{b.elementId}, #{b.analysisId}, #{b.elementType},"
            + " #{b.action}, #{b.assetId}, #{b.profileId}, #{b.textValue}, #{now})"
            + " ON DUPLICATE KEY UPDATE analysis_id = VALUES(analysis_id), element_type = VALUES(element_type),"
            + " action = VALUES(action), asset_id = VALUES(asset_id), profile_id = VALUES(profile_id),"
            + " text_value = VALUES(text_value), updated_at = VALUES(updated_at)")
    int upsert(@Param("b") ElementBindingRow binding, @Param("now") Instant now);

    @Delete("DELETE FROM project_element_binding WHERE project_id = #{projectId} AND element_id = #{elementId}")
    int delete(@Param("projectId") long projectId, @Param("elementId") String elementId);

    @Select("SELECT id FROM project WHERE user_id = #{userId} AND mode = 'REFERENCE' AND reference_video_id = #{referenceId}"
            + " ORDER BY updated_at DESC, id DESC LIMIT 1")
    Long latestReferenceProject(@Param("userId") long userId, @Param("referenceId") long referenceId);
}
