package com.vimix.modelcfg.mapper;

import com.vimix.common.web.GeneratedId;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.PreferenceRow;
import com.vimix.modelcfg.model.ModelRows.PriceRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ModelMapper {

    String COLUMNS = "id, code, display_name, kind, protocol, provider, base_url, api_key_env, model_id, accepts_images,"
            + " reasoning_efforts, context_window, max_output_tokens, input_types, max_duration_seconds, supports_cancel,"
            + " usage_mapping_version, enabled, is_default, is_dev, updated_at, connection_id";
    String PRICE_COLUMNS = "id, model_config_id, version_no, rate_uncached_input, rate_output, rate_cache_read,"
            + " rate_cache_write, unit_price_micro, cost_evidence, effective_at, enabled, created_at";

    @Select("SELECT " + COLUMNS + " FROM model_config WHERE id = #{id}")
    Optional<ModelRow> find(@Param("id") long id);

    /** 创建引用时由服务事务持有共享锁，直到引用写入完成。 */
    @Select("SELECT " + COLUMNS + " FROM model_config WHERE id = #{id} FOR SHARE")
    Optional<ModelRow> lock(@Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM model_config WHERE id = #{id} FOR UPDATE")
    Optional<ModelRow> lockForUpdate(@Param("id") long id);

    /** 免费本机语音必须核对实际连接，不信任 model_config 中兼容保留的 URL 镜像。 */
    @Select("SELECT base_url FROM model_connection WHERE id = #{id}")
    Optional<String> connectionBaseUrl(@Param("id") long id);

    @Select("SELECT base_url FROM model_connection WHERE id = #{id} FOR SHARE")
    Optional<String> lockConnectionBaseUrl(@Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM model_config WHERE code = #{code}")
    Optional<ModelRow> findByCode(@Param("code") String code);

    @Select("<script>SELECT " + COLUMNS + " FROM model_config<where><if test='kind != null'>kind = #{kind}</if>"
            + "<if test='enabledOnly'> AND enabled = 1</if></where> ORDER BY kind, id</script>")
    List<ModelRow> list(@Param("kind") String kind, @Param("enabledOnly") boolean enabledOnly);

    @Insert("INSERT INTO model_config (code, display_name, kind, protocol, provider, base_url, api_key_env, model_id,"
            + " accepts_images, reasoning_efforts, context_window, max_output_tokens, input_types, max_duration_seconds,"
            + " supports_cancel, usage_mapping_version, enabled, is_default, is_dev, created_at, updated_at, connection_id) VALUES"
            + " (#{m.code}, #{m.displayName}, #{m.kind}, #{m.protocol}, #{m.provider}, #{m.baseUrl}, #{m.apiKeyEnv},"
            + " #{m.modelId}, #{m.acceptsImages}, #{m.reasoningEfforts}, #{m.contextWindow}, #{m.maxOutputTokens},"
            + " #{m.inputTypes}, #{m.maxDurationSeconds}, #{m.supportsCancel}, #{m.usageMappingVersion}, #{m.enabled},"
            + " 0, #{m.isDev}, #{now}, #{now}, #{m.connectionId})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("m") ModelRow model, @Param("now") Instant now);

    @Update("UPDATE model_config SET display_name = #{m.displayName}, protocol = #{m.protocol}, provider = #{m.provider},"
            + " base_url = #{m.baseUrl}, api_key_env = #{m.apiKeyEnv}, model_id = #{m.modelId},"
            + " accepts_images = #{m.acceptsImages}, reasoning_efforts = #{m.reasoningEfforts},"
            + " context_window = #{m.contextWindow}, max_output_tokens = #{m.maxOutputTokens},"
            + " input_types = #{m.inputTypes}, max_duration_seconds = #{m.maxDurationSeconds},"
            + " supports_cancel = #{m.supportsCancel}, usage_mapping_version = #{m.usageMappingVersion},"
            + " connection_id = #{m.connectionId}, updated_at = #{now} WHERE id = #{m.id}")
    int update(@Param("m") ModelRow model, @Param("now") Instant now);

    @Update("UPDATE model_config SET enabled = #{enabled}, updated_at = #{now}"
            + " WHERE id = #{id}")
    int setEnabled(@Param("id") long id, @Param("enabled") boolean enabled, @Param("now") Instant now);

    @Select("SELECT " + PRICE_COLUMNS + " FROM model_price_version WHERE id = #{id}")
    Optional<PriceRow> price(@Param("id") long id);

    @Select("SELECT " + PRICE_COLUMNS + " FROM model_price_version WHERE id = #{id} FOR SHARE")
    Optional<PriceRow> lockPrice(@Param("id") long id);

    @Select("SELECT " + PRICE_COLUMNS + " FROM model_price_version WHERE model_config_id = #{modelId} AND enabled = 1"
            + " AND effective_at <= #{now} ORDER BY version_no DESC LIMIT 1")
    Optional<PriceRow> currentPrice(@Param("modelId") long modelId, @Param("now") Instant now);

    @Select("SELECT " + PRICE_COLUMNS + " FROM model_price_version WHERE model_config_id = #{modelId} ORDER BY version_no DESC")
    List<PriceRow> prices(@Param("modelId") long modelId);

    @Select("SELECT COALESCE(MAX(version_no), 0) FROM model_price_version WHERE model_config_id = #{modelId}")
    int maxPriceVersion(@Param("modelId") long modelId);

    @Insert("INSERT INTO model_price_version (model_config_id, version_no, rate_uncached_input, rate_output, rate_cache_read,"
            + " rate_cache_write, unit_price_micro, cost_evidence, effective_at, enabled, created_by, created_at) VALUES"
            + " (#{p.modelConfigId}, #{p.versionNo}, #{p.rateUncachedInput}, #{p.rateOutput}, #{p.rateCacheRead},"
            + " #{p.rateCacheWrite}, #{p.unitPriceMicro}, #{p.costEvidence}, #{p.effectiveAt}, 1, #{adminId}, #{now})")
    int insertPrice(@Param("p") PriceRow price, @Param("adminId") long adminId, @Param("now") Instant now);

    @Select("SELECT user_id, kind, model_config_id, reasoning_effort FROM user_model_preference WHERE user_id = #{userId}")
    List<PreferenceRow> preferences(@Param("userId") long userId);

    /** A default never replaces an explicit choice saved concurrently by the user. */
    @Insert("INSERT IGNORE INTO user_model_preference(user_id,kind,model_config_id,reasoning_effort,updated_at)"
            + " SELECT id,#{kind},#{modelId},NULL,#{now} FROM user_account WHERE id=#{userId}")
    int initializePreference(@Param("userId") long userId,@Param("kind") String kind,@Param("modelId") Long modelId,@Param("now") Instant now);

    @Update("UPDATE user_model_preference SET model_config_id=#{modelId},reasoning_effort=NULL,updated_at=#{now}"
            + " WHERE user_id=#{userId} AND kind='SPEECH' AND model_config_id IS NULL")
    int initializeEmptySpeechPreference(@Param("userId") long userId,@Param("modelId") long modelId,@Param("now") Instant now);

    @Delete("DELETE FROM user_model_preference WHERE user_id = #{userId} AND kind = #{kind}")
    int deletePreference(@Param("userId") long userId, @Param("kind") String kind);

    @Insert("INSERT INTO user_model_preference (user_id, kind, model_config_id, reasoning_effort, updated_at)"
            + " VALUES (#{userId}, #{kind}, #{modelId}, #{effort}, #{now}) ON DUPLICATE KEY UPDATE"
            + " model_config_id = VALUES(model_config_id), reasoning_effort = VALUES(reasoning_effort), updated_at = VALUES(updated_at)")
    int upsertPreference(@Param("userId") long userId, @Param("kind") String kind, @Param("modelId") Long modelId,
            @Param("effort") String effort, @Param("now") Instant now);
}
