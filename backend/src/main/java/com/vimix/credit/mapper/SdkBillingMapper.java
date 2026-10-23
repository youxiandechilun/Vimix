package com.vimix.credit.mapper;

import com.vimix.credit.model.CreditModels.UsageRow;
import com.vimix.credit.model.SdkBillingModels.CallRow;
import com.vimix.credit.model.SdkBillingModels.Outcome;
import com.vimix.credit.model.SdkBillingModels.UnitRouteRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface SdkBillingMapper {
    String COLUMNS = "charge_id, unit_id, authorization_id, user_id, account, purpose, project_id, session_id, run_id,"
            + " route_id, kind, model, adapter, reserved_micros, reserved_point_micro, context_window, max_output_tokens,"
            + " status, revision, charged_micros, reference, reason, response_id, charge_json, outcome_json, created_at";

    @Select("SELECT " + COLUMNS + " FROM sdk_billing_call WHERE charge_id = #{id}")
    Optional<CallRow> find(@Param("id") String id);

    @Select("SELECT billing_model_code AS model_code, billing_model AS model, billing_adapter AS adapter,"
            + " billing_context_window AS context_window, billing_max_output_tokens AS max_output_tokens"
            + " FROM agent_unit WHERE unit_id = #{id}")
    Optional<UnitRouteRow> unitRoute(@Param("id") String unitId);

    @Insert("INSERT INTO sdk_billing_call (" + COLUMNS + ", updated_at) VALUES (#{c.chargeId}, #{c.unitId},"
            + " #{c.authorizationId}, #{c.userId}, #{c.account}, #{c.purpose}, #{c.projectId}, #{c.sessionId}, #{c.runId},"
            + " #{c.routeId}, #{c.kind}, #{c.model}, #{c.adapter}, #{c.reservedMicros}, #{c.reservedPointMicro},"
            + " #{c.contextWindow}, #{c.maxOutputTokens}, #{c.status}, #{c.revision}, #{c.chargedMicros}, #{c.reference},"
            + " #{c.reason}, #{c.responseId}, #{c.chargeJson}, #{c.outcomeJson}, #{now}, #{now})")
    int insert(@Param("c") CallRow call, @Param("now") Instant now);

    @Select("SELECT COALESCE(SUM(reserved_point_micro), 0) FROM sdk_billing_call WHERE authorization_id = #{authId}"
            + " AND status IN ('RESERVED','UNKNOWN')")
    BigDecimal reserved(@Param("authId") long authorizationId);

    @Update("UPDATE sdk_billing_call SET status = #{status}, revision = #{o.revision}, charged_micros = #{o.chargedMicros},"
            + " reference = #{o.reference}, reason = #{o.reason}, response_id = #{o.responseId}, outcome_json = #{json}, updated_at = #{now}"
            + " WHERE charge_id = #{id} AND revision < #{o.revision}")
    int outcome(@Param("id") String chargeId, @Param("status") String status, @Param("o") Outcome outcome,
            @Param("json") String outcomeJson, @Param("now") Instant now);

    @Insert("INSERT INTO usage_call (authorization_id, business_request_id, model_code, protocol, mapping_version,"
            + " price_version_id, integrity, created_at) VALUES (#{authId}, #{id}, #{modelCode}, #{protocol},"
            + " 'sdk-billing-v1', #{priceId}, 'MISSING', #{now})")
    int placeholder(@Param("authId") long authorizationId, @Param("id") String chargeId,
            @Param("modelCode") String modelCode, @Param("protocol") String protocol,
            @Param("priceId") long priceId, @Param("now") Instant now);

    @Update("UPDATE usage_call SET uncached_input_tokens = #{u.uncachedInputTokens}, output_tokens = #{u.outputTokens},"
            + " cache_read_tokens = #{u.cacheReadTokens}, cache_write_tokens = #{u.cacheWriteTokens},"
            + " exact_points = #{u.exactPoints}, integrity = #{u.integrity}, provider_request_id = #{responseId}"
            + " WHERE authorization_id = #{u.authorizationId} AND business_request_id = #{u.businessRequestId}"
            + " AND mapping_version = 'sdk-billing-v1'")
    int usage(@Param("u") UsageRow usage, @Param("responseId") String responseId);

    /** 管理员原始证据入口已更新同一 usage 行；标明由人工决定，SDK 迟到投递不得覆盖。 */
    @Update("UPDATE sdk_billing_call SET status = 'RECONCILED', updated_at = #{now}"
            + " WHERE authorization_id = #{authId} AND charge_id = #{requestId} AND status IN ('RESERVED','UNKNOWN')")
    int reconciled(@Param("authId") long authorizationId, @Param("requestId") String requestId,
            @Param("now") Instant now);

    @Update("UPDATE sdk_billing_call SET status = 'WAIVED', updated_at = #{now}"
            + " WHERE authorization_id = #{authId} AND status IN ('RESERVED','UNKNOWN')")
    int waive(@Param("authId") long authorizationId, @Param("now") Instant now);
}
