package com.vimix.admin.mapper;

import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 用户物理删除的数据边界；业务历史只查询，不在此清理。 */
@Mapper
public interface AdminUserDeletionMapper {

    record CreditBalance(long balanceMicro, long reservedMicro, long refundFrozenMicro) {
        public boolean hasFunds() {
            return balanceMicro != 0 || reservedMicro != 0 || refundFrozenMicro != 0;
        }
    }

    record References(boolean orders, boolean membership, boolean creditHistory, boolean billing,
            boolean works, boolean materials, boolean references) {
    }

    @Select("SELECT id FROM user_account WHERE id = #{userId} FOR UPDATE")
    Optional<Long> lockUser(@Param("userId") long userId);

    @Select("SELECT balance_micro, reserved_micro, refund_frozen_micro FROM credit_account"
            + " WHERE user_id = #{userId} FOR UPDATE")
    Optional<CreditBalance> lockCreditAccount(@Param("userId") long userId);

    @Select("SELECT EXISTS(SELECT 1 FROM purchase_order WHERE user_id = #{userId}) AS orders,"
            + " EXISTS(SELECT 1 FROM membership_entitlement WHERE user_id = #{userId}) AS membership,"
            + " (EXISTS(SELECT 1 FROM credit_batch WHERE user_id = #{userId})"
            + " OR EXISTS(SELECT 1 FROM credit_ledger WHERE user_id = #{userId})) AS credit_history,"
            + " EXISTS(SELECT 1 FROM billing_authorization WHERE user_id = #{userId}) AS billing,"
            + " (EXISTS(SELECT 1 FROM final_work WHERE user_id = #{userId})"
            + " OR EXISTS(SELECT 1 FROM project WHERE user_id = #{userId})"
            + " OR EXISTS(SELECT 1 FROM business_task WHERE user_id = #{userId})"
            + " OR EXISTS(SELECT 1 FROM candidate WHERE user_id = #{userId})"
            + " OR EXISTS(SELECT 1 FROM video_analysis WHERE user_id = #{userId})"
            + " OR EXISTS(SELECT 1 FROM creator_rule WHERE user_id = #{userId})"
            + " OR EXISTS(SELECT 1 FROM agent_unit WHERE user_id = #{userId})) AS works,"
            + " (EXISTS(SELECT 1 FROM asset WHERE user_id = #{userId})"
            + " OR EXISTS(SELECT 1 FROM asset_profile WHERE user_id = #{userId})"
            + " OR EXISTS(SELECT 1 FROM storage_object WHERE owner_user_id = #{userId})"
            + " OR EXISTS(SELECT 1 FROM upload_session WHERE user_id = #{userId})) AS materials,"
            + " (EXISTS(SELECT 1 FROM creator WHERE user_id = #{userId})"
            + " OR EXISTS(SELECT 1 FROM reference_video WHERE user_id = #{userId})"
            + " OR EXISTS(SELECT 1 FROM creator_sync_job WHERE user_id = #{userId})) AS `references`")
    References references(@Param("userId") long userId);

    @Delete("DELETE FROM credit_account WHERE user_id = #{userId}"
            + " AND balance_micro = 0 AND reserved_micro = 0 AND refund_frozen_micro = 0")
    int deleteEmptyCreditAccount(@Param("userId") long userId);

    @Delete("DELETE FROM source_account_policy WHERE user_id = #{userId}")
    int deleteSourcePolicy(@Param("userId") long userId);

    @Delete("DELETE FROM source_connection WHERE user_id = #{userId}")
    int deleteSourceConnections(@Param("userId") long userId);

    @Delete("DELETE FROM verification_code WHERE user_id = #{userId}")
    int deleteVerificationCodes(@Param("userId") long userId);

    @Delete("DELETE FROM notification WHERE user_id = #{userId}")
    int deleteNotifications(@Param("userId") long userId);

    @Delete("DELETE FROM creator_tag WHERE user_id = #{userId}")
    int deleteCreatorTags(@Param("userId") long userId);

    @Delete("DELETE FROM user_account WHERE id = #{userId}")
    int deleteUser(@Param("userId") long userId);
}
