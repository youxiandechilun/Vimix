package com.vimix.workbench.mapper;

import com.vimix.workbench.model.UserTaskModels.UserTaskRow;
import com.vimix.workbench.model.UserTaskModels.TaskListQuery;
import com.vimix.workbench.model.UserTaskModels.UserTaskStepRow;
import com.vimix.workbench.model.UserTaskModels.UserTaskStepContent;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 用户任务查询与计数共享相同的租户和筛选条件。 */
@Mapper
public interface UserTaskMapper {
    String STUDIO_OPERATION = "CASE sa.operation WHEN 'SCRIPT_CREATE' THEN '创作剧本' WHEN 'SCRIPT_RECOMMEND' THEN '推荐剧本设定' WHEN 'ORIGINAL_ASSET_DESCRIPTION' THEN '优化描述' WHEN 'ASSET_DESCRIPTION' THEN '优化描述'"
            + " WHEN 'ORIGINAL_ASSETS' THEN '识别角色、场景与物品' WHEN 'ASSETS' THEN '识别角色、场景与物品'"
            + " WHEN 'ORIGINAL_ASSET_COVERAGE' THEN '核对素材完整性' WHEN 'ASSET_AUDIT' THEN '补全设定'"
            + " WHEN 'VIDEO_PROMPT' THEN '编写视频正文'"
            + " WHEN 'ORIGINAL_STORYBOARD_CALIBRATION' THEN '校准全片素材与场景'"
            + " WHEN 'ORIGINAL_STORYBOARD_REORDER' THEN '重排问题镜头' ELSE '编排分镜' END";
    String STUDIO_TARGET = "NULLIF(JSON_UNQUOTE(JSON_EXTRACT(sa.source_document,'$.targetAsset.name')),'')";
    String TITLE = "CASE WHEN sa.task_id IS NOT NULL THEN CONCAT(" + STUDIO_OPERATION
            + ",CASE WHEN " + STUDIO_TARGET + " IS NOT NULL THEN CONCAT(' · '," + STUDIO_TARGET + ") ELSE '' END"
            + ",' · ',COALESCE(NULLIF(p.title,''),'当前项目')) WHEN sp.plan_id IS NOT NULL"
            + " THEN COALESCE(NULLIF(pv.title,''),NULLIF(p.title,''))"
            + " ELSE COALESCE(NULLIF(p.title,''),NULLIF(r.title,''),NULLIF(c.nickname,'')) END";
    String STATUS = "CASE WHEN t.status='SUCCEEDED' AND av.state IN ('WAITING','COMPOSING') THEN 'RUNNING'"
            + " WHEN t.status='SUCCEEDED' AND av.state='FAILED' THEN 'PARTIAL' ELSE t.status END";
    String FROM = " FROM user_task_entry entry JOIN business_task t ON t.id = entry.task_id AND t.user_id = entry.user_id"
            + " LEFT JOIN reference_video r ON r.id = t.reference_video_id AND r.user_id = t.user_id"
            + " LEFT JOIN project p ON p.id = t.project_id AND p.user_id = t.user_id"
            + " LEFT JOIN project_studio_ai sa ON sa.task_id=t.id AND sa.project_id=p.id"
            + " LEFT JOIN plan_version pv ON pv.id=t.plan_version_id AND pv.project_id=p.id"
            + " LEFT JOIN project_studio_plan sp ON sp.plan_id=pv.id"
            + " LEFT JOIN agent_unit u ON u.unit_id = (SELECT x.unit_id FROM agent_unit x"
            + " WHERE x.task_id = t.id AND x.user_id = t.user_id ORDER BY x.created_at DESC, x.unit_id DESC LIMIT 1)"
            + " LEFT JOIN creator c ON c.id = COALESCE(p.creator_id, r.creator_id, u.creator_id) AND c.user_id = t.user_id"
            + " LEFT JOIN automatic_video_run av ON av.task_id=t.id AND av.user_id=t.user_id";
    String FILTER = " WHERE t.user_id = #{userId}"
            + "<if test='q.status != null'> AND (" + STATUS + ") = #{q.status}</if>"
            + "<if test='q.type != null'> AND t.task_type = #{q.type}</if>"
            + "<if test='q.keyword != null'> AND LOCATE(#{q.keyword}, COALESCE(" + TITLE + ",'')) &gt; 0</if>"
            + "<if test='q.creatorId != null'> AND c.id = #{q.creatorId}</if>"
            + "<if test='q.createdFrom != null'> AND t.created_at &gt;= #{q.createdFrom}</if>"
            + "<if test='q.createdTo != null'> AND t.created_at &lt; #{q.createdTo}</if>";
    String USAGE = " LEFT JOIN billing_authorization a ON a.id = t.authorization_id AND a.user_id = t.user_id"
            + " LEFT JOIN (SELECT authorization_id, COUNT(*) AS call_count,"
            + " SUM(CASE WHEN integrity != 'COMPLETE' OR uncached_input_tokens IS NULL OR output_tokens IS NULL"
            + " OR cache_read_tokens IS NULL OR cache_write_tokens IS NULL OR uncached_input_tokens &lt; 0"
            + " OR output_tokens &lt; 0 OR cache_read_tokens &lt; 0 OR cache_write_tokens &lt; 0 THEN 1 ELSE 0 END) AS incomplete,"
            + " SUM(uncached_input_tokens + cache_read_tokens + cache_write_tokens) AS input_tokens,"
            + " SUM(output_tokens) AS output_tokens FROM usage_call WHERE authorization_id IN"
            + " (SELECT id FROM billing_authorization WHERE user_id = #{userId}) GROUP BY authorization_id) metering"
            + " ON metering.authorization_id = a.id";
    String COMPLETE_USAGE = "t.status != 'UNKNOWN' AND metering.call_count &gt; 0 AND metering.incomplete = 0"
            + " AND NOT EXISTS (SELECT 1 FROM sdk_billing_call b WHERE b.authorization_id = a.id"
            + " AND b.status IN ('RESERVED','UNKNOWN'))";
    String ANALYSIS = " LEFT JOIN video_analysis saved ON saved.id = u.saved_analysis_id AND saved.user_id = t.user_id"
            + " AND saved.reference_video_id = r.id AND saved.task_id = t.id"
            + " LEFT JOIN video_analysis original ON original.id = (SELECT v.id FROM video_analysis v"
            + " WHERE v.task_id = t.id AND v.user_id = t.user_id AND v.reference_video_id = r.id"
            + " ORDER BY v.version_no ASC, v.id ASC LIMIT 1)";
    String COLUMNS = "SELECT t.id, t.task_type, (" + STATUS + ") AS status, " + TITLE + " AS title,"
            + " CASE WHEN t.status='SUCCEEDED' AND av.state IN ('WAITING','COMPOSING') THEN 'COMPOSE' ELSE s.step_type END AS step_type,"
            + " s.status AS step_status, t.progress_done, t.progress_total,"
            + " CASE WHEN t.status='SUCCEEDED' AND av.state='FAILED' THEN 'COMPOSE_FAILED'"
            + " WHEN s.error_code IN ('RESULT_DOWNLOAD_PENDING','RESULT_DOWNLOAD_FAILED') THEN s.error_code ELSE t.error_code END AS error_code,"
            + " COALESCE(av.error_message,t.error_message) AS internal_error_message,"
            + " u.progress_text AS unit_progress_text,"
            + " t.reference_video_id, p.id AS project_id, t.created_at, t.updated_at, c.id AS creator_id, c.nickname AS creator_name,"
            + " CASE WHEN " + COMPLETE_USAGE + " THEN metering.input_tokens ELSE NULL END AS input_tokens,"
            + " CASE WHEN " + COMPLETE_USAGE + " THEN metering.output_tokens ELSE NULL END AS output_tokens,"
            + " (t.status != 'CANCELLED' AND ((u.unit_id IS NOT NULL AND u.status IN ('STARTING','RUNNING'))"
            + " OR (u.unit_id IS NULL AND t.task_type = 'CHAT' AND t.status = 'RUNNING' AND t.sdk_unit_id IS NULL))) AS can_cancel,"
            + " CASE WHEN saved.id IS NOT NULL THEN CASE WHEN saved.deleted_at IS NULL THEN saved.id END"
            + " WHEN original.deleted_at IS NULL THEN original.id END AS analysis_id,"
            + " (p.id IS NOT NULL AND p.workspace='WORKBENCH' AND t.task_type != 'STUDIO'"
            + " AND NOT EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=t.plan_version_id)"
            + " AND (EXISTS(SELECT 1 FROM project_message m WHERE m.id=t.message_id AND m.project_id=p.id)"
            + " OR (t.task_type='VIDEO_REVIEW' AND EXISTS(SELECT 1 FROM generation_quality_review q"
            + " JOIN business_task parent ON parent.id=q.task_id AND parent.user_id=t.user_id AND parent.project_id=p.id"
            + " JOIN project_message m ON m.id=parent.message_id AND m.project_id=p.id"
            + " WHERE q.review_task_id=t.id AND q.user_id=t.user_id"
            + " AND NOT EXISTS(SELECT 1 FROM project_studio_plan sp WHERE sp.plan_id=parent.plan_version_id))))) AS has_conversation";
    String STEP = " LEFT JOIN task_step s ON s.id = (SELECT x.id FROM task_step x WHERE x.task_id = t.id"
            + " ORDER BY CASE x.status WHEN 'RUNNING' THEN 0 WHEN 'UNKNOWN' THEN 1 WHEN 'FAILED' THEN 2"
            + " WHEN 'QUEUED' THEN 3 ELSE 4 END, x.step_no LIMIT 1)";

    @Select("<script>" + COLUMNS + FROM + USAGE + STEP + ANALYSIS + FILTER
            + " ORDER BY t.created_at DESC, t.id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<UserTaskRow> listFiltered(@Param("userId") long userId, @Param("q") TaskListQuery query,
            @Param("limit") int limit, @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*)" + FROM + FILTER + "</script>")
    long countFiltered(@Param("userId") long userId, @Param("q") TaskListQuery query);

    @Select("<script>" + COLUMNS + FROM + USAGE + STEP + ANALYSIS + " WHERE t.user_id = #{userId} AND t.id = #{id}</script>")
    Optional<UserTaskRow> findOwned(@Param("userId") long userId, @Param("id") long id);

    @Select("SELECT s.id, s.step_no, s.step_type, s.status, s.error_code, s.error_message AS internal_error_message,"
            + " (s.provider_task_id IS NOT NULL AND TRIM(s.provider_task_id) != '') AS provider_task_recorded,"
            + " s.started_at, s.finished_at FROM task_step s JOIN business_task t ON t.id = s.task_id"
            + " JOIN user_task_entry entry ON entry.task_id = t.id AND entry.user_id = t.user_id"
            + " WHERE t.user_id = #{userId} AND t.id = #{id} ORDER BY s.step_no, s.id")
    List<UserTaskStepRow> stepsOwned(@Param("userId") long userId, @Param("id") long id);

    /** Human-readable input content comes from the frozen plan, never provider exception text. */
    @Select("SELECT s.id AS step_id, CASE WHEN ps.id IS NOT NULL THEN"
            + " CONCAT(COALESCE(NULLIF(ps.subtitle,''),CONCAT('镜头 ',ps.shot_no)),' · ',LEFT(ps.visual,240))"
            + " WHEN sa.task_id IS NOT NULL THEN CONCAT(" + STUDIO_OPERATION
            + ",COALESCE(CONCAT(' · '," + STUDIO_TARGET + "),'')) ELSE NULL END AS summary"
            + " FROM task_step s JOIN business_task t ON t.id=s.task_id"
            + " JOIN user_task_entry entry ON entry.task_id=t.id AND entry.user_id=t.user_id"
            + " LEFT JOIN plan_shot ps ON ps.id=s.shot_id AND ps.plan_version_id=t.plan_version_id"
            + " LEFT JOIN project_studio_ai sa ON sa.task_id=t.id AND sa.project_id=t.project_id"
            + " WHERE t.user_id=#{userId} AND t.id=#{id} ORDER BY s.step_no,s.id")
    List<UserTaskStepContent> stepContentsOwned(@Param("userId") long userId, @Param("id") long id);

    @Insert("INSERT INTO user_task_entry (task_id, user_id) VALUES (#{taskId}, #{userId})")
    int insertEntry(@Param("userId") long userId, @Param("taskId") long taskId);

    /** 只移除列表条目；待核实任务的执行与计费记录保留，执行中的任务仍受状态条件保护。 */
    @Delete("DELETE entry FROM user_task_entry entry JOIN business_task t"
            + " ON t.id = entry.task_id AND t.user_id = entry.user_id"
            + " WHERE entry.user_id = #{userId} AND entry.task_id = #{id}"
            + " AND t.status IN ('SUCCEEDED','FAILED','PARTIAL','CANCELLED','UNKNOWN')"
            + " AND NOT EXISTS(SELECT 1 FROM automatic_video_run av WHERE av.task_id=t.id AND av.user_id=t.user_id"
            + " AND t.status='SUCCEEDED' AND av.state IN ('WAITING','COMPOSING'))")
    int deleteRemovableEntry(@Param("userId") long userId, @Param("id") long id);

    default List<UserTaskRow> list(long userId, String status, String type, int limit, long offset) {
        return listFiltered(userId, new TaskListQuery(status, type, null, null, null, null), limit, offset);
    }

    default long count(long userId, String status, String type) {
        return countFiltered(userId, new TaskListQuery(status, type, null, null, null, null));
    }
}
