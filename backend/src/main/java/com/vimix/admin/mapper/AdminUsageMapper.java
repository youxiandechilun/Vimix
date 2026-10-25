package com.vimix.admin.mapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 一条授权一条使用记录；各计量源单独聚合，避免文本请求与媒体单位连接后重复计数。 */
@Mapper
public interface AdminUsageMapper {
    record SummaryRow(long id, long userId, String nickname, String accountName, String contentType,
            String purpose, String modelName, String modelCode, String status, int mediaTotal,
            long settledTextMicro, long settledMediaMicro, long maxMicro, boolean isDev, Instant createdAt) { }

    record UsageStatsRow(long authorizationId, long usageCalls, Long textTokens, long pendingCalls) { }
    record MediaStatsRow(long authorizationId, long delivered, long unknownMedia) { }

    record CallRow(long id, String businessRequestId, String providerRequestId, String modelCode,
            Long inputTokens, Long outputTokens, Long cacheReadTokens, Long cacheWriteTokens,
            BigDecimal exactPoints, String integrity, Instant createdAt) { }

    record MediaRow(long id, String modelCode, String status, long unitPriceMicro) { }

    record TaskRow(long id, String taskType, String status, String errorCode, String errorMessage,
            Instant createdAt, Instant updatedAt) { }

    String CONTENT_TYPE = "CASE WHEN COALESCE(m.kind,h.kind) IN ('TEXT','IMAGE','VIDEO','TRANSCRIPTION','SPEECH')"
            + " THEN COALESCE(m.kind,h.kind) ELSE 'OTHER' END";
    String FROM = " FROM billing_authorization a JOIN user_account u ON u.id = a.user_id"
            + " LEFT JOIN model_config m ON m.id = a.model_config_id"
            + " LEFT JOIN model_billing_identity h ON h.model_config_id = a.model_config_id";
    String FILTER = "<where><if test='type != null'>" + CONTENT_TYPE + " = #{type}</if>"
            + "<if test='keyword != null'> AND (u.nickname LIKE CONCAT('%', #{keyword}, '%') ESCAPE '!'"
            + " OR u.account_name LIKE CONCAT('%', #{keyword}, '%') ESCAPE '!')</if>"
            + "<if test='status != null'> AND a.status = #{status}</if>"
            + "<if test='start != null'> AND a.created_at &gt;= #{start}</if>"
            + "<if test='end != null'> AND a.created_at &lt; #{end}</if></where>";
    String COLUMNS = "SELECT a.id, a.user_id, u.nickname, u.account_name, " + CONTENT_TYPE + " AS content_type,"
            + " a.purpose, COALESCE(m.display_name, h.display_name, '历史模型') AS model_name, COALESCE(m.code, h.code, '') AS model_code,"
            + " a.status, a.media_units AS media_total, a.settled_text_micro, a.settled_media_micro, a.max_micro, a.is_dev, a.created_at";

    @Select("<script>" + COLUMNS + FROM + FILTER + " ORDER BY a.id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<SummaryRow> searchByDate(@Param("type") String type, @Param("keyword") String keyword,
            @Param("status") String status, @Param("start") Instant start, @Param("end") Instant end,
            @Param("limit") int limit, @Param("offset") int offset);

    @Select("<script>SELECT COUNT(*)" + FROM + FILTER + "</script>")
    long countByDate(@Param("type") String type, @Param("keyword") String keyword, @Param("status") String status,
            @Param("start") Instant start, @Param("end") Instant end);

    default List<SummaryRow> search(String type, String keyword, String status, int limit, int offset) {
        return searchByDate(type, keyword, status, null, null, limit, offset);
    }

    default long count(String type, String keyword, String status) {
        return countByDate(type, keyword, status, null, null);
    }

    @Select(COLUMNS + FROM + " WHERE a.id = #{id}")
    SummaryRow find(@Param("id") long id);

    /** 每页最多100条授权，单次按索引聚合；空页由服务跳过，不生成空IN。 */
    @Select("<script>SELECT authorization_id, COUNT(*) AS usage_calls,"
            + " CASE WHEN SUM(CASE WHEN uncached_input_tokens IS NULL OR output_tokens IS NULL"
            + " OR cache_read_tokens IS NULL OR cache_write_tokens IS NULL THEN 1 ELSE 0 END) > 0 THEN NULL"
            + " ELSE SUM(uncached_input_tokens + output_tokens + cache_read_tokens + cache_write_tokens) END AS text_tokens,"
            + " SUM(CASE WHEN integrity NOT IN ('COMPLETE','WAIVED') THEN 1 ELSE 0 END) AS pending_calls"
            + " FROM usage_call WHERE authorization_id IN <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + " GROUP BY authorization_id</script>")
    List<UsageStatsRow> usageStats(@Param("ids") List<Long> ids);

    @Select("<script>SELECT authorization_id, SUM(CASE WHEN status = 'DELIVERED' THEN 1 ELSE 0 END) AS delivered,"
            + " SUM(CASE WHEN status = 'UNKNOWN' THEN 1 ELSE 0 END) AS unknown_media FROM media_delivery_unit"
            + " WHERE authorization_id IN <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + " GROUP BY authorization_id</script>")
    List<MediaStatsRow> mediaStats(@Param("ids") List<Long> ids);

    @Select("SELECT id, business_request_id, provider_request_id, model_code, uncached_input_tokens AS input_tokens,"
            + " output_tokens, cache_read_tokens, cache_write_tokens, exact_points, integrity, created_at"
            + " FROM usage_call WHERE authorization_id = #{id} ORDER BY id")
    List<CallRow> calls(@Param("id") long id);

    @Select("SELECT id, model_code, status, unit_price_micro FROM media_delivery_unit WHERE authorization_id = #{id} ORDER BY id")
    List<MediaRow> media(@Param("id") long id);

    @Select("SELECT id, task_type, status, error_code, error_message, created_at, updated_at"
            + " FROM business_task WHERE authorization_id = #{id} ORDER BY id")
    List<TaskRow> directTasks(@Param("id") long id);

    @Select("SELECT DISTINCT t.id, t.task_type, t.status, t.error_code, t.error_message, t.created_at, t.updated_at"
            + " FROM task_authorization ta JOIN business_task t ON t.id = ta.task_id"
            + " WHERE ta.authorization_id = #{id} ORDER BY t.id")
    List<TaskRow> linkedTasks(@Param("id") long id);
}
