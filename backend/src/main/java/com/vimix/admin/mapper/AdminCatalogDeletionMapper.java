package com.vimix.admin.mapper;

import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 删除目录条目前锁定父记录；所有关联查询明确区分会员套餐与创作方案。 */
@Mapper
public interface AdminCatalogDeletionMapper {
    record PlanTarget(long id, long planId, String name, int versionNo, boolean isBase, boolean enabled) { }
    record PackageTarget(long id, long packageId, String name, int versionNo) { }
    record ModelTarget(long id, String code, String name, boolean isDefault) { }
    record PlanReferences(boolean orders, boolean entitlements, boolean works) { }
    record ModelReferences(boolean authorizations, boolean tasks, boolean usages, boolean media,
            boolean analyses, boolean projects, boolean repeats, boolean steps) { }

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

    @Select("SELECT EXISTS(SELECT 1 FROM billing_authorization WHERE model_config_id = #{id} OR price_version_id IN"
            + " (SELECT id FROM model_price_version WHERE model_config_id = #{id})) AS authorizations,"
            + " EXISTS(SELECT 1 FROM business_task WHERE model_config_id = #{id} OR price_version_id IN"
            + " (SELECT id FROM model_price_version WHERE model_config_id = #{id})) AS tasks,"
            + " EXISTS(SELECT 1 FROM usage_call WHERE model_code = #{code} OR price_version_id IN"
            + " (SELECT id FROM model_price_version WHERE model_config_id = #{id})) AS usages,"
            + " EXISTS(SELECT 1 FROM media_delivery_unit WHERE model_code = #{code}) AS media,"
            + " EXISTS(SELECT 1 FROM video_analysis WHERE model_code = #{code}) AS analyses,"
            + " EXISTS(SELECT 1 FROM project WHERE text_model_id = #{id}) AS projects,"
            + " EXISTS(SELECT 1 FROM repeat_config WHERE image_model_id = #{id} OR video_model_id = #{id}) AS repeats,"
            + " EXISTS(SELECT 1 FROM task_step WHERE provider_code = CONCAT('model:', #{id})) AS steps")
    ModelReferences modelReferences(@Param("id") long id, @Param("code") String code);

    @Delete("DELETE FROM user_model_preference WHERE model_config_id = #{id}")
    int deleteModelPreferences(@Param("id") long id);

    @Delete("DELETE FROM model_price_version WHERE model_config_id = #{id}")
    int deleteModelPrices(@Param("id") long id);

    @Delete("DELETE FROM model_config WHERE id = #{id}")
    int deleteModel(@Param("id") long id);
}
