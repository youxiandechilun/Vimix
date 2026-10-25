package com.vimix.admin.mapper;

import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 删除目录条目前锁定父记录；所有关联查询明确区分会员套餐与创作方案。 */
@Mapper
public interface AdminCatalogDeletionMapper {
    record PlanTarget(long id, long planId, String name, int versionNo, boolean isBase, boolean enabled) { }
    record PackageTarget(long id, long packageId, String name, int versionNo) { }
    record ModelTarget(long id, String code, String name, boolean isDefault) { }
    record PlanReferences(boolean orders, boolean entitlements, boolean works) { }

    String TASK_USES_MODEL = "(t.model_config_id = #{id} OR t.price_version_id IN"
            + " (SELECT id FROM model_price_version WHERE model_config_id = #{id})"
            + " OR t.authorization_id IN (SELECT id FROM billing_authorization WHERE model_config_id = #{id})"
            + " OR t.id IN (SELECT ta.task_id FROM task_authorization ta JOIN billing_authorization a"
            + " ON a.id = ta.authorization_id WHERE a.model_config_id = #{id}))";

    /** 基础套餐可能属于不同套餐族，先统一锁其父行，避免并发删光全部启用版本。 */
    @Select("SELECT id FROM membership_plan WHERE is_base = 1 ORDER BY id FOR UPDATE")
    List<Long> lockBasePlans();

    @Select("SELECT v.id, v.plan_id, p.name, v.version_no, p.is_base, v.enabled FROM membership_plan_version v"
            + " JOIN membership_plan p ON p.id = v.plan_id WHERE v.id = #{id} FOR UPDATE")
    Optional<PlanTarget> lockPlan(@Param("id") long id);

    @Select("SELECT EXISTS(SELECT 1 FROM purchase_order WHERE order_type = 'MEMBERSHIP' AND sku_version_id = #{id}) AS orders,"
            + " EXISTS(SELECT 1 FROM membership_entitlement WHERE plan_version_id = #{id}) AS entitlements,"
            + " EXISTS(SELECT 1 FROM final_work WHERE retention_plan_version_id = #{id}) AS works")
    PlanReferences planReferences(@Param("id") long id);

    @Select("SELECT COUNT(*) FROM membership_plan_version v JOIN membership_plan p ON p.id = v.plan_id"
            + " WHERE p.is_base = 1 AND v.enabled = 1 AND v.id <> #{id}")
    int otherEnabledBaseVersions(@Param("id") long id);

    @Delete("DELETE FROM membership_plan_version WHERE id = #{id}")
    int deletePlanVersion(@Param("id") long id);

    @Select("SELECT v.id, v.package_id, p.name, v.version_no FROM credit_package_version v"
            + " JOIN credit_package p ON p.id = v.package_id WHERE v.id = #{id} FOR UPDATE")
    Optional<PackageTarget> lockPackage(@Param("id") long id);

    @Select("SELECT EXISTS(SELECT 1 FROM purchase_order WHERE order_type = 'CREDIT_PACKAGE' AND sku_version_id = #{id})")
    boolean packageHasOrders(@Param("id") long id);

    @Delete("DELETE FROM credit_package_version WHERE id = #{id}")
    int deletePackageVersion(@Param("id") long id);

    @Select("SELECT id, code, display_name AS name, is_default FROM model_config WHERE id = #{id} FOR UPDATE")
    Optional<ModelTarget> lockModel(@Param("id") long id);

    /** 只检查实际执行依赖；待核账务与可按原任务号查询的媒体分别判断。 */
    @Select("SELECT EXISTS(SELECT 1 FROM billing_authorization a WHERE a.model_config_id = #{id}"
            + " AND a.status IN ('RESERVED','RUNNING'))"
            + " OR EXISTS(SELECT 1 FROM business_task t WHERE t.status IN ('QUEUED','RUNNING','CANCEL_REQUESTED')"
            + " AND " + TASK_USES_MODEL + ")"
            + " OR EXISTS(SELECT 1 FROM agent_unit u JOIN business_task t ON t.id = u.task_id"
            + " WHERE u.status IN ('STARTING','RUNNING') AND " + TASK_USES_MODEL + ")"
            + " OR EXISTS(SELECT 1 FROM task_step s WHERE s.provider_code = CONCAT('model:', #{id})"
            + " AND s.status IN ('QUEUED','PENDING','RUNNING'))")
    boolean modelHasActiveWork(@Param("id") long id);

    /** 无原任务号的未知请求无法自动查询；只保留其账务，不把它误报为仍在执行。 */
    @Select("SELECT EXISTS(SELECT 1 FROM task_step s WHERE s.provider_code = CONCAT('model:', #{id})"
            + " AND s.status = 'UNKNOWN' AND NULLIF(TRIM(s.provider_task_id), '') IS NOT NULL AND EXISTS"
            + " (SELECT 1 FROM task_authorization ta JOIN billing_authorization a ON a.id = ta.authorization_id"
            + " WHERE ta.task_id = s.task_id AND a.model_config_id = #{id} AND a.status NOT IN ('SETTLED','RELEASED')))"
            + " OR EXISTS(SELECT 1 FROM media_delivery_unit d JOIN billing_authorization a ON a.id = d.authorization_id"
            + " JOIN task_step s ON s.id = d.task_step_id WHERE a.model_config_id = #{id} AND d.status = 'UNKNOWN'"
            + " AND a.status NOT IN ('SETTLED','RELEASED') AND NULLIF(TRIM(s.provider_task_id), '') IS NOT NULL)")
    boolean modelHasRecoverableUnknownWork(@Param("id") long id);

    /** Agent 超时仅表示没有收到终态，仍保留模型依赖等待原单元确认。 */
    @Select("SELECT EXISTS(SELECT 1 FROM business_task t WHERE t.status = 'UNKNOWN'"
            + " AND t.error_code = 'UNIT_STALE' AND " + TASK_USES_MODEL + ")")
    boolean modelHasUnconfirmedAgentWork(@Param("id") long id);

    @Insert("INSERT INTO model_billing_identity (model_config_id, code, display_name, kind, protocol, model_id, captured_at)"
            + " SELECT id, code, display_name, kind, protocol, model_id, UTC_TIMESTAMP(3) FROM model_config WHERE id = #{id}")
    int preserveModelIdentity(@Param("id") long id);

    /** 保留失效选择并停用，不能清掉选择后悄悄改用另一个默认模型。 */
    @Update("UPDATE repeat_config SET enabled = 0, updated_at = UTC_TIMESTAMP(3)"
            + " WHERE image_model_id = #{id} OR video_model_id = #{id}")
    int disableRepeatModels(@Param("id") long id);

    @Delete("DELETE FROM model_config WHERE id = #{id}")
    int deleteModel(@Param("id") long id);
}
