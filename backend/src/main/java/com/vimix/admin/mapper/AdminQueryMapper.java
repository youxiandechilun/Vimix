package com.vimix.admin.mapper;

import com.vimix.common.web.GeneratedId;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 后台查询与配置写入（只读汇总与套餐／积分包版本）。 */
@Mapper
public interface AdminQueryMapper {

    record TaskAdminRow(long id, long userId, String userName, String taskType, String status, Long projectId,
            Long authorizationId, String sdkUnitId, String errorCode, String errorMessage, boolean isDev,
            Instant createdAt, Instant updatedAt) {
    }

    record UsageEvidenceRow(long id, String businessRequestId, String providerRequestId, String modelCode, String protocol,
            String mappingVersion, Long priceVersionId, Long rawInput, Long rawOutput, Long rawCacheRead, Long rawCacheWrite,
            Long uncachedInputTokens, Long outputTokens, Long cacheReadTokens, Long cacheWriteTokens,
            java.math.BigDecimal exactPoints, String integrity, Instant createdAt) {
    }

    @Select("SELECT id, business_request_id, provider_request_id, model_code, protocol, mapping_version, price_version_id,"
            + " raw_input, raw_output, raw_cache_read, raw_cache_write, uncached_input_tokens, output_tokens, cache_read_tokens,"
            + " cache_write_tokens, exact_points, integrity, created_at FROM usage_call WHERE authorization_id = #{authId} ORDER BY id")
    List<UsageEvidenceRow> usageEvidence(@Param("authId") long authorizationId);

    record CreditStatRow(String entryType, long amountMicro, long count) {
    }

    record CostRow(long authorizationId, long userId, String purpose, String modelCode, String status, long maxMicro,
            long settledTextMicro, long settledMediaMicro, int usageCalls, int pendingUsage, int mediaUnits,
            int unknownMedia, boolean isDev, Instant createdAt) {
    }

    @Select("<script>SELECT t.id, t.user_id, u.nickname AS user_name, t.task_type, t.status, t.project_id, t.authorization_id,"
            + " t.sdk_unit_id, t.error_code, t.error_message, t.is_dev, t.created_at, t.updated_at FROM business_task t"
            + " JOIN user_account u ON u.id = t.user_id<where><if test='status != null'>t.status = #{status}</if>"
            + "<if test='type != null'> AND t.task_type = #{type}</if></where> ORDER BY t.id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<TaskAdminRow> tasks(@Param("status") String status, @Param("type") String type, @Param("limit") int limit,
            @Param("offset") int offset);

    @Select("<script>SELECT COUNT(*) FROM business_task t<where><if test='status != null'>t.status = #{status}</if>"
            + "<if test='type != null'> AND t.task_type = #{type}</if></where></script>")
    long taskCount(@Param("status") String status, @Param("type") String type);

    @Select("SELECT entry_type, COALESCE(SUM(amount_micro), 0) AS amount_micro, COUNT(*) AS count FROM credit_ledger"
            + " GROUP BY entry_type ORDER BY entry_type")
    List<CreditStatRow> creditStats();

    @Select("SELECT a.id AS authorization_id, a.user_id, a.purpose, COALESCE(m.code,h.code,'') AS model_code, a.status, a.max_micro,"
            + " a.settled_text_micro, a.settled_media_micro,"
            + " (SELECT COUNT(*) FROM usage_call c WHERE c.authorization_id = a.id) AS usage_calls,"
            + " (SELECT COUNT(*) FROM usage_call c WHERE c.authorization_id = a.id AND c.integrity <> 'COMPLETE') AS pending_usage,"
            + " (SELECT COUNT(*) FROM media_delivery_unit d WHERE d.authorization_id = a.id) AS media_units,"
            + " (SELECT COUNT(*) FROM media_delivery_unit d WHERE d.authorization_id = a.id AND d.status = 'UNKNOWN') AS unknown_media,"
            + " a.is_dev, a.created_at FROM billing_authorization a LEFT JOIN model_config m ON m.id = a.model_config_id"
            + " LEFT JOIN model_billing_identity h ON h.model_config_id = a.model_config_id"
            + " ORDER BY a.id DESC LIMIT #{limit} OFFSET #{offset}")
    List<CostRow> costs(@Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM billing_authorization")
    long costCount();

    @Insert("INSERT INTO membership_plan (code, name, level_rank, is_base, badge_color, created_at) VALUES (#{code}, #{name},"
            + " #{rank}, 0, #{color}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertPlan(@Param("key") GeneratedId key, @Param("code") String code, @Param("name") String name,
            @Param("rank") int rank, @Param("color") String color, @Param("now") Instant now);

    @Select("SELECT COALESCE(MAX(version_no), 0) FROM membership_plan_version WHERE plan_id = #{planId}")
    int maxPlanVersion(@Param("planId") long planId);

    @Insert("INSERT INTO membership_plan_version (plan_id, version_no, price_minor, currency, period_days, creator_limit,"
            + " asset_image_limit, asset_video_limit, asset_audio_limit, asset_text_limit, max_image_bytes, max_video_bytes,"
            + " max_audio_bytes, max_video_seconds, max_audio_seconds, storage_bytes, work_retention_days, work_permanent,"
            + " recovery_days, cycle_grant_micro, purchasable, enabled, created_at) VALUES (#{p.planId}, #{version},"
            + " #{p.priceMinor}, #{p.currency}, #{p.periodDays}, #{p.creatorLimit}, #{p.assetImageLimit}, #{p.assetVideoLimit},"
            + " #{p.assetAudioLimit}, #{p.assetTextLimit}, #{p.maxImageBytes}, #{p.maxVideoBytes}, #{p.maxAudioBytes},"
            + " #{p.maxVideoSeconds}, #{p.maxAudioSeconds}, #{p.storageBytes}, #{p.workRetentionDays}, #{p.workPermanent},"
            + " #{p.recoveryDays}, #{p.cycleGrantMicro}, #{p.purchasable}, 1, #{now})")
    int insertPlanVersion(@Param("p") com.vimix.membership.model.MembershipRows.PlanVersionRow plan,
            @Param("version") int version, @Param("now") Instant now);

    @Update("UPDATE membership_plan_version SET enabled = #{enabled} WHERE id = #{id}")
    int setPlanVersionEnabled(@Param("id") long id, @Param("enabled") boolean enabled);

    @Insert("INSERT INTO credit_package (code, name, created_at) VALUES (#{code}, #{name}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertPackage(@Param("key") GeneratedId key, @Param("code") String code, @Param("name") String name,
            @Param("now") Instant now);

    @Select("SELECT COALESCE(MAX(version_no), 0) FROM credit_package_version WHERE package_id = #{packageId}")
    int maxPackageVersion(@Param("packageId") long packageId);

    @Insert("INSERT INTO credit_package_version (package_id, version_no, price_minor, currency, credit_micro, enabled, created_at)"
            + " VALUES (#{packageId}, #{version}, #{price}, #{currency}, #{credit}, 1, #{now})")
    int insertPackageVersion(@Param("packageId") long packageId, @Param("version") int version, @Param("price") long priceMinor,
            @Param("currency") String currency, @Param("credit") long creditMicro, @Param("now") Instant now);

    @Update("UPDATE credit_package_version SET enabled = #{enabled} WHERE id = #{id}")
    int setPackageVersionEnabled(@Param("id") long id, @Param("enabled") boolean enabled);
}
