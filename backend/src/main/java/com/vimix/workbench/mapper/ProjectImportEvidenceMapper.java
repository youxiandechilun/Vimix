package com.vimix.workbench.mapper;

import org.apache.ibatis.annotations.*;

/** Imported evidence is an owned copy of source evidence, never a newly executed analysis unit. */
@Mapper
public interface ProjectImportEvidenceMapper {
    @Select("SELECT e.evidence_json FROM project_import_analysis_evidence e JOIN video_analysis a ON a.id=e.analysis_id AND a.user_id=e.user_id AND a.reference_video_id=e.reference_video_id"
            +" WHERE e.user_id=#{userId} AND e.analysis_id=#{analysisId} AND e.reference_video_id=#{referenceId} AND a.task_id IS NULL"
            +" AND e.evidence_sha256=SHA2(e.evidence_json,256) AND EXISTS(SELECT 1 FROM project_import_origin o JOIN project p ON p.id=o.target_project_id AND p.user_id=o.target_user_id"
            +" JOIN project_import_request r ON r.id=o.request_id AND r.source_user_id=o.source_user_id AND r.target_user_id=o.target_user_id AND r.result_json IS NOT NULL"
            +" WHERE o.target_user_id=e.user_id AND CAST(JSON_UNQUOTE(JSON_EXTRACT(o.mapping_json,CONCAT('$.analyses.\"',e.source_analysis_id,'\"'))) AS UNSIGNED)=e.analysis_id)")
    String find(@Param("userId") long userId,@Param("analysisId") long analysisId,@Param("referenceId") long referenceId);
}
