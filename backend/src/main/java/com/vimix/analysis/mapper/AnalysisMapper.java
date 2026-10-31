package com.vimix.analysis.mapper;

import com.vimix.analysis.model.AnalysisModels.AnalysisRow;
import com.vimix.analysis.model.AnalysisModels.CreatorTranscriptRow;
import com.vimix.analysis.model.AnalysisModels.RuleRow;
import com.vimix.analysis.model.AnalysisModels.RuleVersionRow;
import com.vimix.common.web.GeneratedId;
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
public interface AnalysisMapper {

    String COLUMNS = "id, reference_video_id, user_id, version_no, status, content_type, summary, report_json, model_code,"
            + " task_id, edited_by_user, is_dev, created_at";
    String VERSION_COLUMNS = "id, rule_id, version_no, status, body_json, skill_markdown, sample_count, author, is_dev, created_at";
    String RULE_COLUMNS = "id, user_id, creator_id, reference_video_id, series_name, current_version_id, created_at";
    String TRANSCRIPT_COLUMNS = "a.reference_video_id, a.id AS analysis_id, r.title, a.version_no, a.report_json";

    record RuleReferenceSource(long id, String title) { }

    @Select("SELECT id, title FROM reference_video WHERE user_id=#{userId} AND id=#{videoId}")
    Optional<RuleReferenceSource> ruleReferenceSource(@Param("userId") long userId, @Param("videoId") long videoId);

    @Select("SELECT " + COLUMNS + " FROM video_analysis WHERE id = #{id} AND user_id = #{userId}")
    Optional<AnalysisRow> find(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM video_analysis WHERE id = #{id} AND user_id = #{userId} AND deleted_at IS NULL")
    Optional<AnalysisRow> findVisible(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT id FROM reference_video WHERE id = #{id} AND user_id = #{userId} FOR UPDATE")
    Optional<Long> lockReference(@Param("userId") long userId, @Param("id") long id);

    @Update("UPDATE video_analysis SET deleted_at = #{now} WHERE user_id = #{userId} AND id = #{id} AND deleted_at IS NULL")
    int deleteVersion(@Param("userId") long userId, @Param("id") long id, @Param("now") Instant now);

    @Update("UPDATE video_analysis SET deleted_at = #{now} WHERE user_id = #{userId}"
            + " AND reference_video_id = #{videoId} AND deleted_at IS NULL")
    int deleteVersions(@Param("userId") long userId, @Param("videoId") long videoId, @Param("now") Instant now);

    /** 已有画布只可读取该用户、该参考视频、该项目真实绑定的历史依据。 */
    @Select("SELECT " + COLUMNS + " FROM video_analysis WHERE user_id = #{userId} AND reference_video_id = #{videoId}"
            + " AND id IN (SELECT b.analysis_id FROM project_element_binding b JOIN project p ON p.id = b.project_id"
            + " WHERE p.id = #{projectId} AND p.user_id = #{userId} AND p.reference_video_id = #{videoId})"
            + " ORDER BY version_no DESC LIMIT 1")
    Optional<AnalysisRow> latestProjectBinding(@Param("userId") long userId, @Param("videoId") long videoId,
            @Param("projectId") long projectId);

    @Select("SELECT " + COLUMNS + " FROM video_analysis WHERE reference_video_id = #{videoId} AND user_id = #{userId}"
            + " AND deleted_at IS NULL ORDER BY version_no DESC")
    List<AnalysisRow> versions(@Param("userId") long userId, @Param("videoId") long referenceVideoId);

    @Select("<script>SELECT a.id, a.reference_video_id, a.user_id, a.version_no, a.status, a.content_type, a.summary,"
            + " a.report_json, a.model_code, a.task_id, a.edited_by_user, a.is_dev, a.created_at FROM video_analysis a"
            + " JOIN reference_video r ON r.id = a.reference_video_id WHERE a.user_id = #{userId} AND r.creator_id = #{creatorId}"
            + " AND a.deleted_at IS NULL AND a.version_no = (SELECT MAX(x.version_no) FROM video_analysis x"
            + " WHERE x.reference_video_id = a.reference_video_id AND x.deleted_at IS NULL)"
            + " ORDER BY a.id DESC</script>")
    List<AnalysisRow> latestByCreator(@Param("userId") long userId, @Param("creatorId") long creatorId);

    /** 按最新报告ID做有界游标读取；真实ASR证据由业务层统一提取，不在数据库执行JSON解析。 */
    @Select("<script>SELECT " + TRANSCRIPT_COLUMNS
            + " FROM video_analysis a JOIN reference_video r ON r.id = a.reference_video_id"
            + " WHERE a.user_id = #{userId} AND r.user_id = #{userId} AND r.creator_id = #{creatorId}"
            + " AND a.version_no = (SELECT MAX(x.version_no) FROM video_analysis x"
            + " WHERE x.reference_video_id = a.reference_video_id AND x.user_id = #{userId} AND x.deleted_at IS NULL)"
            + " AND a.deleted_at IS NULL"
            + " AND a.status IN ('COMPLETE', 'PARTIAL')"
            + " <if test='beforeId != null'>AND a.id &lt; #{beforeId}</if>"
            + " ORDER BY a.id DESC LIMIT #{limit}</script>")
    List<CreatorTranscriptRow> latestTranscriptCandidates(@Param("userId") long userId,
            @Param("creatorId") long creatorId, @Param("beforeId") Long beforeId, @Param("limit") int limit);

    @Select("<script>SELECT " + TRANSCRIPT_COLUMNS
            + " FROM video_analysis a JOIN reference_video r ON r.id = a.reference_video_id"
            + " WHERE a.user_id = #{userId} AND r.user_id = #{userId} AND a.id IN"
            + " <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + " ORDER BY a.id</script>")
    List<CreatorTranscriptRow> selectedTranscripts(@Param("userId") long userId, @Param("ids") List<Long> ids);

    @Select("SELECT COALESCE(MAX(version_no), 0) FROM video_analysis WHERE reference_video_id = #{videoId}")
    int maxVersion(@Param("videoId") long referenceVideoId);

    @Insert("INSERT INTO video_analysis (reference_video_id, user_id, version_no, status, content_type, summary, report_json,"
            + " model_code, task_id, edited_by_user, is_dev, created_at) VALUES (#{a.referenceVideoId}, #{a.userId},"
            + " #{a.versionNo}, #{a.status}, #{a.contentType}, #{a.summary}, #{a.reportJson}, #{a.modelCode}, #{a.taskId},"
            + " #{a.editedByUser}, #{a.isDev}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("a") AnalysisRow analysis, @Param("now") Instant now);

    @Select("SELECT " + RULE_COLUMNS + " FROM creator_rule"
            + " WHERE user_id = #{userId} AND creator_id = #{creatorId} ORDER BY series_name")
    List<RuleRow> rules(@Param("userId") long userId, @Param("creatorId") long creatorId);

    @Select("SELECT " + RULE_COLUMNS + " FROM creator_rule"
            + " WHERE user_id = #{userId} ORDER BY creator_id, series_name")
    List<RuleRow> allRules(@Param("userId") long userId);

    @Select("SELECT " + RULE_COLUMNS + " FROM creator_rule WHERE id = #{id}"
            + " AND user_id = #{userId}")
    Optional<RuleRow> rule(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT " + RULE_COLUMNS + " FROM creator_rule WHERE id = #{id}"
            + " AND user_id = #{userId} FOR UPDATE")
    Optional<RuleRow> ruleForUpdate(@Param("userId") long userId, @Param("id") long id);

    @Update("UPDATE creator_rule SET series_name = #{name} WHERE id = #{id} AND user_id = #{userId}")
    int renameRule(@Param("userId") long userId, @Param("id") long id, @Param("name") String name);

    @Select("SELECT " + RULE_COLUMNS + " FROM creator_rule"
            + " WHERE creator_id = #{creatorId} AND series_name = #{series}")
    Optional<RuleRow> ruleBySeries(@Param("creatorId") long creatorId, @Param("series") String seriesName);

    @Select("SELECT " + RULE_COLUMNS + " FROM creator_rule"
            + " WHERE user_id = #{userId} AND creator_id = #{creatorId} AND series_name = #{series} FOR UPDATE")
    Optional<RuleRow> ruleBySeriesForUpdate(@Param("userId") long userId, @Param("creatorId") long creatorId,
            @Param("series") String seriesName);

    @Insert("INSERT IGNORE INTO creator_rule (user_id, creator_id, series_name, created_at) VALUES (#{userId}, #{creatorId},"
            + " #{series}, #{now})")
    int insertRule(@Param("userId") long userId, @Param("creatorId") long creatorId, @Param("series") String seriesName,
            @Param("now") Instant now);

    @Select("SELECT " + RULE_COLUMNS + " FROM creator_rule WHERE user_id=#{userId}"
            + " AND reference_video_id=#{videoId} ORDER BY series_name")
    List<RuleRow> referenceRules(@Param("userId") long userId, @Param("videoId") long videoId);

    @Select("SELECT " + RULE_COLUMNS + " FROM creator_rule WHERE user_id=#{userId}"
            + " AND reference_video_id=#{videoId} AND series_name=#{series} FOR UPDATE")
    Optional<RuleRow> referenceRuleForUpdate(@Param("userId") long userId, @Param("videoId") long videoId,
            @Param("series") String seriesName);

    @Select("SELECT " + RULE_COLUMNS + " FROM creator_rule WHERE user_id=#{userId}"
            + " AND reference_video_id=#{videoId} AND series_name=#{series}")
    Optional<RuleRow> referenceRuleByName(@Param("userId") long userId, @Param("videoId") long videoId,
            @Param("series") String seriesName);

    @Insert("INSERT IGNORE INTO creator_rule (user_id, reference_video_id, series_name, created_at)"
            + " VALUES (#{userId}, #{videoId}, #{series}, #{now})")
    int insertReferenceRule(@Param("userId") long userId, @Param("videoId") long videoId,
            @Param("series") String seriesName, @Param("now") Instant now);

    @Update("UPDATE creator_rule SET current_version_id = #{versionId} WHERE id = #{id}")
    int setCurrentVersion(@Param("id") long ruleId, @Param("versionId") long versionId);

    @Select("SELECT " + VERSION_COLUMNS + " FROM creator_rule_version WHERE rule_id = #{ruleId} ORDER BY version_no DESC")
    List<RuleVersionRow> ruleVersions(@Param("ruleId") long ruleId);

    @Select("SELECT " + VERSION_COLUMNS + " FROM creator_rule_version WHERE id = #{id}")
    Optional<RuleVersionRow> ruleVersion(@Param("id") long id);

    /** 父规则行锁内使用当前读，不能沿用取锁前 CreatorService 普通查询建立的 RR 快照。 */
    @Select("SELECT version_no FROM creator_rule_version WHERE rule_id = #{ruleId}"
            + " ORDER BY version_no DESC LIMIT 1 FOR UPDATE")
    Integer latestRuleVersionForUpdate(@Param("ruleId") long ruleId);

    @Insert("INSERT INTO creator_rule_version (rule_id, version_no, status, body_json, skill_markdown, sample_count, author,"
            + " is_dev, created_at) VALUES (#{v.ruleId}, #{v.versionNo}, #{v.status}, #{v.bodyJson}, #{v.skillMarkdown},"
            + " #{v.sampleCount}, #{v.author}, #{v.isDev}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertRuleVersion(@Param("key") GeneratedId key, @Param("v") RuleVersionRow version, @Param("now") Instant now);

    @Update("UPDATE creator_rule_version SET status = 'SUPERSEDED' WHERE rule_id = #{ruleId} AND status = 'ADOPTED' AND id <> #{keepId}")
    int supersedeAdopted(@Param("ruleId") long ruleId, @Param("keepId") long keepId);

    @Update("UPDATE creator_rule_version SET status = 'ADOPTED' WHERE id = #{id}")
    int adopt(@Param("id") long id);

    @Insert("INSERT IGNORE INTO rule_version_sample (rule_version_id, analysis_id) VALUES (#{versionId}, #{analysisId})")
    int insertSample(@Param("versionId") long versionId, @Param("analysisId") long analysisId);

    @Select("SELECT analysis_id FROM rule_version_sample WHERE rule_version_id = #{versionId}")
    List<Long> samples(@Param("versionId") long versionId);

    /** 用户只能新选可见样本；原规则样本和已接受 Agent 任务仍保留历史依据。 */
    @Select("SELECT COUNT(*) > 0 FROM video_analysis a JOIN reference_video r ON r.id=a.reference_video_id"
            + " WHERE a.id=#{analysisId} AND a.user_id=#{userId} AND r.user_id=#{userId} AND r.creator_id=#{creatorId}"
            + " AND (#{historical} OR a.deleted_at IS NULL OR EXISTS (SELECT 1 FROM rule_version_sample s"
            + " JOIN creator_rule_version v ON v.id=s.rule_version_id WHERE v.rule_id=#{ruleId} AND s.analysis_id=a.id))")
    boolean availableRuleSample(@Param("userId") long userId, @Param("creatorId") long creatorId,
            @Param("ruleId") long ruleId, @Param("analysisId") long analysisId, @Param("historical") boolean historical);

    @Select("SELECT COUNT(*) > 0 FROM video_analysis a JOIN reference_video r ON r.id=a.reference_video_id"
            + " WHERE a.id=#{analysisId} AND a.user_id=#{userId} AND r.user_id=#{userId} AND r.id=#{videoId}"
            + " AND (#{historical} OR a.deleted_at IS NULL OR EXISTS (SELECT 1 FROM rule_version_sample s"
            + " JOIN creator_rule_version v ON v.id=s.rule_version_id WHERE v.rule_id=#{ruleId} AND s.analysis_id=a.id))")
    boolean availableReferenceRuleSample(@Param("userId") long userId, @Param("videoId") long videoId,
            @Param("ruleId") long ruleId, @Param("analysisId") long analysisId, @Param("historical") boolean historical);
}
