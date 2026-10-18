package com.vimix.credit.mapper;

import com.vimix.credit.model.CreditModels.AccountRow;
import com.vimix.credit.model.CreditModels.BatchRow;
import com.vimix.credit.model.CreditModels.LedgerRow;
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

/** 积分账户、批次与不可变流水。锁顺序：账户 → 批次（按 credited_at, id）。 */
@Mapper
public interface CreditMapper {

    String BATCH_COLUMNS = "id, user_id, source_type, source_ref, total_micro, used_micro, reserved_micro,"
            + " refund_frozen_micro, credited_at, expires_at, is_dev";

    @Insert("INSERT IGNORE INTO credit_account (user_id, updated_at) VALUES (#{userId}, #{now})")
    int insertAccount(@Param("userId") long userId, @Param("now") Instant now);

    @Select("SELECT user_id, balance_micro, reserved_micro, refund_frozen_micro, version FROM credit_account"
            + " WHERE user_id = #{userId}")
    Optional<AccountRow> account(@Param("userId") long userId);

    @Select("SELECT user_id, balance_micro, reserved_micro, refund_frozen_micro, version FROM credit_account"
            + " WHERE user_id = #{userId} FOR UPDATE")
    Optional<AccountRow> lockAccount(@Param("userId") long userId);

    @Update("UPDATE credit_account SET balance_micro = balance_micro + #{balanceDelta},"
            + " reserved_micro = reserved_micro + #{reservedDelta}, refund_frozen_micro = refund_frozen_micro + #{frozenDelta},"
            + " version = version + 1, updated_at = #{now} WHERE user_id = #{userId}")
    int adjustAccount(@Param("userId") long userId, @Param("balanceDelta") long balanceDelta,
            @Param("reservedDelta") long reservedDelta, @Param("frozenDelta") long frozenDelta, @Param("now") Instant now);

    @Select("SELECT " + BATCH_COLUMNS + " FROM credit_batch WHERE user_id = #{userId}"
            + " AND (expires_at IS NULL OR expires_at > #{now}) AND used_micro + reserved_micro + refund_frozen_micro < total_micro"
            + " ORDER BY credited_at, id FOR UPDATE")
    List<BatchRow> lockSpendableBatches(@Param("userId") long userId, @Param("now") Instant now);

    @Select("<script>SELECT " + BATCH_COLUMNS + " FROM credit_batch WHERE id IN"
            + "<foreach item='id' collection='ids' open='(' separator=',' close=')'>#{id}</foreach>"
            + " ORDER BY credited_at, id FOR UPDATE</script>")
    List<BatchRow> lockBatches(@Param("ids") List<Long> ids);

    @Select("SELECT " + BATCH_COLUMNS + " FROM credit_batch WHERE user_id = #{userId} ORDER BY credited_at DESC, id DESC")
    List<BatchRow> batches(@Param("userId") long userId);

    @Select("SELECT " + BATCH_COLUMNS + " FROM credit_batch WHERE source_type = #{type} AND source_ref = #{ref}")
    Optional<BatchRow> findBatch(@Param("type") String sourceType, @Param("ref") String sourceRef);

    @Insert("INSERT INTO credit_batch (user_id, source_type, source_ref, total_micro, credited_at, is_dev)"
            + " VALUES (#{userId}, #{type}, #{ref}, #{total}, #{now}, #{isDev})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insertBatch(@Param("key") GeneratedId key, @Param("userId") long userId, @Param("type") String sourceType,
            @Param("ref") String sourceRef, @Param("total") long totalMicro, @Param("isDev") boolean isDev,
            @Param("now") Instant now);

    @Update("UPDATE credit_batch SET used_micro = used_micro + #{usedDelta}, reserved_micro = reserved_micro + #{reservedDelta},"
            + " refund_frozen_micro = refund_frozen_micro + #{frozenDelta} WHERE id = #{id}")
    int adjustBatch(@Param("id") long id, @Param("usedDelta") long usedDelta, @Param("reservedDelta") long reservedDelta,
            @Param("frozenDelta") long frozenDelta);

    @Insert("INSERT INTO credit_ledger (event_key, user_id, batch_id, entry_type, amount_micro, balance_after_micro,"
            + " available_after_micro, authorization_id, order_id, ref_event_id, operator, note, is_dev, created_at)"
            + " VALUES (#{eventKey}, #{userId}, #{batchId}, #{type}, #{amount}, #{balanceAfter}, #{availableAfter},"
            + " #{authorizationId}, #{orderId}, NULL, #{operator}, #{note}, #{isDev}, #{now})")
    int insertLedger(@Param("eventKey") String eventKey, @Param("userId") long userId, @Param("batchId") Long batchId,
            @Param("type") String type, @Param("amount") long amountMicro, @Param("balanceAfter") long balanceAfter,
            @Param("availableAfter") long availableAfter, @Param("authorizationId") Long authorizationId,
            @Param("orderId") Long orderId, @Param("operator") String operator, @Param("note") String note,
            @Param("isDev") boolean isDev, @Param("now") Instant now);

    @Select("SELECT COUNT(*) FROM credit_ledger WHERE event_key = #{eventKey}")
    int ledgerExists(@Param("eventKey") String eventKey);

    @Select("<script>SELECT l.id, l.event_key, l.entry_type, l.amount_micro, l.balance_after_micro, l.available_after_micro,"
            + " l.batch_id, b.source_type AS batch_source_type, l.authorization_id, l.order_id, l.note, l.is_dev, l.created_at"
            + " FROM credit_ledger l LEFT JOIN credit_batch b ON b.id = l.batch_id WHERE l.user_id = #{userId}"
            + "<if test='types != null and types.size() > 0'> AND l.entry_type IN"
            + "<foreach item='t' collection='types' open='(' separator=',' close=')'>#{t}</foreach></if>"
            + " ORDER BY l.id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<LedgerRow> ledger(@Param("userId") long userId, @Param("types") List<String> types,
            @Param("limit") int limit, @Param("offset") int offset);

    @Select("<script>SELECT COUNT(*) FROM credit_ledger WHERE user_id = #{userId}"
            + "<if test='types != null and types.size() > 0'> AND entry_type IN"
            + "<foreach item='t' collection='types' open='(' separator=',' close=')'>#{t}</foreach></if></script>")
    long ledgerCount(@Param("userId") long userId, @Param("types") List<String> types);
}
