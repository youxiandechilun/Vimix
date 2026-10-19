package com.vimix.membership.mapper;

import com.vimix.common.web.GeneratedId;
import com.vimix.membership.model.MembershipRows.CycleRow;
import com.vimix.membership.model.MembershipRows.EntitlementRow;
import com.vimix.membership.model.MembershipRows.PlanVersionRow;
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
public interface MembershipMapper {

    String VERSION_COLUMNS = "v.id, v.plan_id, p.code AS plan_code, p.name AS plan_name, p.level_rank, p.is_base,"
            + " p.badge_color, v.version_no, v.price_minor, v.currency, v.period_days, v.creator_limit,"
            + " v.asset_image_limit, v.asset_video_limit, v.asset_audio_limit, v.asset_text_limit, v.max_image_bytes,"
            + " v.max_video_bytes, v.max_audio_bytes, v.max_video_seconds, v.max_audio_seconds, v.storage_bytes,"
            + " v.work_retention_days, v.work_permanent, v.recovery_days, v.cycle_grant_micro, v.purchasable, v.enabled";
    String ENT_COLUMNS = "id, user_id, plan_version_id, order_id, starts_at, ends_at, status, upgraded_from_id, created_at";

    @Select("SELECT " + VERSION_COLUMNS + " FROM membership_plan_version v JOIN membership_plan p ON p.id = v.plan_id"
            + " WHERE v.id = #{id} FOR SHARE")
    Optional<PlanVersionRow> version(@Param("id") long id);

    @Select("SELECT " + VERSION_COLUMNS + " FROM membership_plan_version v JOIN membership_plan p ON p.id = v.plan_id"
            + " WHERE p.is_base = 1 AND v.enabled = 1 ORDER BY v.version_no DESC LIMIT 1 FOR SHARE")
    Optional<PlanVersionRow> baseVersion();

    /** 每个套餐当前最新的启用版本。 */
    @Select("SELECT " + VERSION_COLUMNS + " FROM membership_plan_version v JOIN membership_plan p ON p.id = v.plan_id"
            + " WHERE v.enabled = 1 AND v.version_no = (SELECT MAX(x.version_no) FROM membership_plan_version x"
            + " WHERE x.plan_id = v.plan_id AND x.enabled = 1) ORDER BY p.level_rank")
    List<PlanVersionRow> currentVersions();

    @Select("SELECT " + VERSION_COLUMNS + " FROM membership_plan_version v JOIN membership_plan p ON p.id = v.plan_id"
            + " ORDER BY p.level_rank, v.version_no DESC")
    List<PlanVersionRow> allVersions();

    @Select("SELECT " + ENT_COLUMNS + " FROM membership_entitlement WHERE user_id = #{userId} AND status = 'ACTIVE'"
            + " AND starts_at <= #{now} AND ends_at > #{now} ORDER BY starts_at DESC LIMIT 1")
    Optional<EntitlementRow> activeAt(@Param("userId") long userId, @Param("now") Instant now);

    @Select("SELECT " + ENT_COLUMNS + " FROM membership_entitlement WHERE user_id = #{userId} AND status = 'ACTIVE'"
            + " ORDER BY ends_at DESC LIMIT 1")
    Optional<EntitlementRow> latest(@Param("userId") long userId);

    @Select("SELECT " + ENT_COLUMNS + " FROM membership_entitlement WHERE user_id = #{userId} ORDER BY starts_at DESC")
    List<EntitlementRow> history(@Param("userId") long userId);

    @Select("SELECT " + ENT_COLUMNS + " FROM membership_entitlement WHERE order_id = #{orderId}")
    Optional<EntitlementRow> byOrder(@Param("orderId") long orderId);

    @Select("SELECT " + ENT_COLUMNS + " FROM membership_entitlement WHERE status = 'ACTIVE' AND starts_at <= #{now}"
            + " AND ends_at > #{now} AND NOT EXISTS (SELECT 1 FROM membership_cycle c WHERE c.entitlement_id"
            + " = membership_entitlement.id) LIMIT #{limit}")
    List<EntitlementRow> startedWithoutCycle(@Param("now") Instant now, @Param("limit") int limit);

    @Insert("INSERT INTO membership_entitlement (user_id, plan_version_id, order_id, starts_at, ends_at, status,"
            + " upgraded_from_id, created_at) VALUES (#{userId}, #{versionId}, #{orderId}, #{startsAt}, #{endsAt},"
            + " 'ACTIVE', #{upgradedFrom}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertEntitlement(@Param("key") GeneratedId key, @Param("userId") long userId,
            @Param("versionId") long versionId, @Param("orderId") Long orderId, @Param("startsAt") Instant startsAt,
            @Param("endsAt") Instant endsAt, @Param("upgradedFrom") Long upgradedFrom, @Param("now") Instant now);

    @Update("UPDATE membership_entitlement SET status = #{status}, ends_at = #{endsAt} WHERE id = #{id} AND status = 'ACTIVE'")
    int closeEntitlement(@Param("id") long id, @Param("status") String status, @Param("endsAt") Instant endsAt);

    @Select("SELECT id, entitlement_id, cycle_no, starts_at, ends_at, target_grant_micro, granted_total_micro"
            + " FROM membership_cycle WHERE entitlement_id = #{entitlementId} ORDER BY cycle_no")
    List<CycleRow> cycles(@Param("entitlementId") long entitlementId);

    @Insert("INSERT IGNORE INTO membership_cycle (entitlement_id, cycle_no, starts_at, ends_at, target_grant_micro,"
            + " granted_total_micro) VALUES (#{entitlementId}, #{cycleNo}, #{startsAt}, #{endsAt}, #{target}, #{granted})")
    int insertCycle(@Param("entitlementId") long entitlementId, @Param("cycleNo") int cycleNo,
            @Param("startsAt") Instant startsAt, @Param("endsAt") Instant endsAt, @Param("target") long target,
            @Param("granted") long granted);

    @Update("UPDATE membership_cycle SET granted_total_micro = #{granted} WHERE entitlement_id = #{entitlementId}"
            + " AND cycle_no = #{cycleNo} AND granted_total_micro = #{expected}")
    int updateGranted(@Param("entitlementId") long entitlementId, @Param("cycleNo") int cycleNo,
            @Param("expected") long expected, @Param("granted") long granted);
}
