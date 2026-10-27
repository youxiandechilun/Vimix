package com.vimix.credit.mapper;

import com.vimix.credit.model.CreditModels.AllocationRow;
import com.vimix.credit.model.CreditModels.AuthorizationRow;
import com.vimix.credit.model.CreditModels.MediaUnitRow;
import com.vimix.credit.model.CreditModels.UsageRow;
import com.vimix.common.web.GeneratedId;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 授权、预占分配、逐请求用量与媒体交付单位。 */
@Mapper
public interface BillingMapper {

    /** 计费身份按配置 ID 固定；模型物理删除后仍可记录迟到或重投的媒体结果。 */
    @Select("SELECT code FROM model_config WHERE id = #{modelId} UNION ALL"
            + " SELECT code FROM model_billing_identity WHERE model_config_id = #{modelId} LIMIT 1")
    Optional<String> modelCode(@Param("modelId") long modelId);

    String AUTH_COLUMNS = "id, user_id, idempotency_key, purpose, project_id, message_id, plan_version_id, model_config_id,"
            + " price_version_id, max_micro, media_units, media_unit_price_micro, status, settled_text_micro,"
            + " settled_media_micro, exact_text_points, is_dev, created_at";

    @Select("SELECT " + AUTH_COLUMNS + " FROM billing_authorization WHERE user_id = #{userId} AND idempotency_key = #{key}")
    Optional<AuthorizationRow> findByKey(@Param("userId") long userId, @Param("key") String key);

    @Select("SELECT " + AUTH_COLUMNS + " FROM billing_authorization WHERE id = #{id}")
    Optional<AuthorizationRow> find(@Param("id") long id);

    @Select("SELECT " + AUTH_COLUMNS + " FROM billing_authorization WHERE id = #{id} FOR UPDATE")
    Optional<AuthorizationRow> lock(@Param("id") long id);

    @Insert("INSERT INTO billing_authorization (user_id, idempotency_key, purpose, project_id, message_id, plan_version_id,"
            + " model_config_id, price_version_id, max_micro, media_units, media_unit_price_micro, status, is_dev,"
            + " created_at, updated_at) VALUES (#{a.userId}, #{a.idempotencyKey}, #{a.purpose}, #{a.projectId},"
            + " #{a.messageId}, #{a.planVersionId}, #{a.modelConfigId}, #{a.priceVersionId}, #{a.maxMicro},"
            + " #{a.mediaUnits}, #{a.mediaUnitPriceMicro}, 'RESERVED', #{a.isDev}, #{now}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("a") AuthorizationRow draft, @Param("now") Instant now);

    @Update("UPDATE billing_authorization SET status = #{status}, settled_text_micro = #{text},"
            + " settled_media_micro = #{media}, exact_text_points = #{exact}, updated_at = #{now} WHERE id = #{id}")
    int updateSettlement(@Param("id") long id, @Param("status") String status, @Param("text") long settledText,
            @Param("media") long settledMedia, @Param("exact") BigDecimal exactText, @Param("now") Instant now);

    @Update("UPDATE billing_authorization SET status = #{status}, updated_at = #{now} WHERE id = #{id}")
    int updateStatus(@Param("id") long id, @Param("status") String status, @Param("now") Instant now);

    @Select("SELECT a.id, a.authorization_id, a.batch_id, a.reserved_micro, a.settled_micro, a.released_micro"
            + " FROM reservation_allocation a JOIN credit_batch b ON b.id = a.batch_id"
            + " WHERE a.authorization_id = #{authId} ORDER BY b.credited_at, b.id FOR UPDATE")
    List<AllocationRow> lockAllocations(@Param("authId") long authorizationId);

    /** Closed authorization evidence. Caller holds the authorization lock; avoid taking old batch locks before a new account reservation. */
    @Select("SELECT id, authorization_id, batch_id, reserved_micro, settled_micro, released_micro"
            + " FROM reservation_allocation WHERE authorization_id = #{authId} ORDER BY id")
    List<AllocationRow> allocations(@Param("authId") long authorizationId);

    @Insert("INSERT INTO reservation_allocation (authorization_id, batch_id, reserved_micro)"
            + " VALUES (#{authId}, #{batchId}, #{amount})")
    int insertAllocation(@Param("authId") long authorizationId, @Param("batchId") long batchId,
            @Param("amount") long amountMicro);

    @Update("UPDATE reservation_allocation SET settled_micro = settled_micro + #{settled},"
            + " released_micro = released_micro + #{released} WHERE id = #{id}")
    int adjustAllocation(@Param("id") long id, @Param("settled") long settled, @Param("released") long released);

    @Insert("INSERT IGNORE INTO usage_call (authorization_id, business_request_id, provider_request_id, model_code, protocol,"
            + " mapping_version, price_version_id, raw_input, raw_output, raw_cache_read, raw_cache_write,"
            + " uncached_input_tokens, output_tokens, cache_read_tokens, cache_write_tokens, exact_points, integrity, created_at)"
            + " VALUES (#{authId}, #{u.businessRequestId}, #{providerRequestId}, #{u.modelCode}, #{u.protocol},"
            + " #{mappingVersion}, #{priceVersionId}, #{rawInput}, #{rawOutput}, #{rawCacheRead}, #{rawCacheWrite},"
            + " #{u.uncachedInputTokens}, #{u.outputTokens}, #{u.cacheReadTokens}, #{u.cacheWriteTokens},"
            + " #{u.exactPoints}, #{u.integrity}, #{now})")
    int insertUsage(@Param("authId") long authorizationId, @Param("u") UsageRow usage,
            @Param("providerRequestId") String providerRequestId, @Param("mappingVersion") String mappingVersion,
            @Param("priceVersionId") long priceVersionId, @Param("rawInput") Long rawInput,
            @Param("rawOutput") Long rawOutput, @Param("rawCacheRead") Long rawCacheRead,
            @Param("rawCacheWrite") Long rawCacheWrite, @Param("now") Instant now);

    @Select("SELECT id, authorization_id, business_request_id, model_code, protocol, uncached_input_tokens, output_tokens,"
            + " cache_read_tokens, cache_write_tokens, exact_points, integrity, created_at FROM usage_call"
            + " WHERE authorization_id = #{authId} ORDER BY id")
    List<UsageRow> usages(@Param("authId") long authorizationId);

    /** 先锁授权后读取当前计量，避免调用方先前的RR快照遗漏并发完成。 */
    @Select("SELECT id, authorization_id, business_request_id, model_code, protocol, uncached_input_tokens, output_tokens,"
            + " cache_read_tokens, cache_write_tokens, exact_points, integrity, created_at FROM usage_call"
            + " WHERE authorization_id = #{authId} ORDER BY id FOR UPDATE")
    List<UsageRow> lockUsages(@Param("authId") long authorizationId);

    /** 对账：补录有证据的 usage，保留原请求键与价格版本，只改写计量与完整性。 */
    @Update("UPDATE usage_call SET raw_input = #{rawInput}, raw_output = #{rawOutput}, raw_cache_read = #{rawCacheRead},"
            + " raw_cache_write = #{rawCacheWrite}, uncached_input_tokens = #{u.uncachedInputTokens}, output_tokens = #{u.outputTokens},"
            + " cache_read_tokens = #{u.cacheReadTokens}, cache_write_tokens = #{u.cacheWriteTokens}, exact_points = #{u.exactPoints},"
            + " integrity = #{u.integrity} WHERE id = #{u.id} AND authorization_id = #{u.authorizationId} AND integrity <> 'COMPLETE'")
    int resolveUsage(@Param("u") UsageRow usage, @Param("rawInput") Long rawInput, @Param("rawOutput") Long rawOutput,
            @Param("rawCacheRead") Long rawCacheRead, @Param("rawCacheWrite") Long rawCacheWrite);

    /** 对账：缺证据的待核项由平台承担（不向用户扣费）。 */
    @Update("UPDATE usage_call SET integrity = 'WAIVED' WHERE authorization_id = #{authId} AND integrity NOT IN ('COMPLETE','WAIVED')")
    int waiveUsages(@Param("authId") long authorizationId);

    @Update("UPDATE media_delivery_unit SET status = 'WAIVED', updated_at = #{now} WHERE authorization_id = #{authId}"
            + " AND status = 'UNKNOWN'")
    int waiveMediaUnits(@Param("authId") long authorizationId, @Param("now") Instant now);

    @Insert("INSERT IGNORE INTO media_delivery_unit (authorization_id, unit_key, task_step_id, model_code, unit_price_micro,"
            + " status, created_at, updated_at) VALUES (#{authId}, #{unitKey}, #{stepId}, #{modelCode}, #{price},"
            + " #{status}, #{now}, #{now})")
    int insertMediaUnit(@Param("authId") long authorizationId, @Param("unitKey") String unitKey,
            @Param("stepId") Long stepId, @Param("modelCode") String modelCode, @Param("price") long priceMicro,
            @Param("status") String status, @Param("now") Instant now);

    @Update("UPDATE media_delivery_unit SET status = #{status}, updated_at = #{now} WHERE unit_key = #{unitKey}"
            + " AND authorization_id = #{authId} AND status = 'UNKNOWN'")
    int resolveMediaUnit(@Param("authId") long authorizationId, @Param("unitKey") String unitKey,
            @Param("status") String status, @Param("now") Instant now);

    @Select("SELECT id, authorization_id, unit_key, model_code, unit_price_micro, status FROM media_delivery_unit"
            + " WHERE authorization_id = #{authId} ORDER BY id")
    List<MediaUnitRow> mediaUnits(@Param("authId") long authorizationId);

    @Select("SELECT id, authorization_id, unit_key, model_code, unit_price_micro, status FROM media_delivery_unit"
            + " WHERE authorization_id = #{authId} ORDER BY id FOR UPDATE")
    List<MediaUnitRow> lockMediaUnits(@Param("authId") long authorizationId);

    @Select("SELECT id, authorization_id, unit_key, model_code, unit_price_micro, status FROM media_delivery_unit"
            + " WHERE unit_key = #{unitKey} FOR UPDATE")
    Optional<MediaUnitRow> lockMediaUnit(@Param("unitKey") String unitKey);

    @Select("SELECT " + AUTH_COLUMNS + " FROM billing_authorization WHERE status IN ('AWAITING_USAGE','RECONCILING')"
            + " ORDER BY id LIMIT #{limit}")
    List<AuthorizationRow> pendingReconciliation(@Param("limit") int limit);
}
