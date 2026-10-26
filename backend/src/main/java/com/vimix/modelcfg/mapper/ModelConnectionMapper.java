package com.vimix.modelcfg.mapper;

import com.vimix.common.web.GeneratedId;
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
public interface ModelConnectionMapper {
    record ConnectionRow(long id, String displayName, String baseUrl, String apiKeyEnv, String secretCiphertext,
            Instant updatedAt) { }

    String COLUMNS = "id, display_name, base_url, api_key_env, secret_ciphertext, updated_at";

    @Select("SELECT " + COLUMNS + " FROM model_connection ORDER BY id")
    List<ConnectionRow> list();

    @Select("SELECT " + COLUMNS + " FROM model_connection WHERE id = #{id}")
    Optional<ConnectionRow> find(long id);

    @Select("SELECT " + COLUMNS + " FROM model_connection WHERE id = #{id} FOR UPDATE")
    Optional<ConnectionRow> lock(long id);

    @Select("SELECT " + COLUMNS + " FROM model_connection WHERE id = #{id} FOR SHARE")
    Optional<ConnectionRow> share(long id);

    /** 供应商变更先锁父记录，再按固定顺序锁其模型，与新授权的模型共享锁串行。 */
    @Select("SELECT id FROM model_config WHERE connection_id = #{id} ORDER BY id FOR UPDATE")
    List<Long> lockModels(long id);

    /** 调整供应商地址不能把既有零价模型变成远程免费调用。调用方已持有连接和模型锁。 */
    @Select("SELECT COUNT(*) FROM model_config m JOIN model_price_version p ON p.model_config_id=m.id"
            + " WHERE m.connection_id=#{id} AND p.enabled=1 AND p.effective_at<=#{now} AND p.unit_price_micro=0"
            + " AND p.version_no=(SELECT MAX(v.version_no) FROM model_price_version v"
            + " WHERE v.model_config_id=m.id AND v.enabled=1 AND v.effective_at<=#{now})")
    long zeroPriceModelCount(@Param("id") long id, @Param("now") Instant now);

    @Insert("INSERT INTO model_connection (display_name, base_url, created_at, updated_at) VALUES (#{name}, #{url}, #{now}, #{now})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    int insert(@Param("key") GeneratedId key, @Param("name") String name, @Param("url") String url, @Param("now") Instant now);

    @Update("UPDATE model_connection SET display_name = #{name}, base_url = #{url}, api_key_env = #{env},"
            + " secret_ciphertext = #{secret}, updated_at = #{now} WHERE id = #{id}")
    int update(@Param("id") long id, @Param("name") String name, @Param("url") String url,
            @Param("env") String env, @Param("secret") String secret, @Param("now") Instant now);

    @Select("SELECT COUNT(*) FROM model_config WHERE connection_id = #{id}")
    long modelCount(long id);

    @Select("SELECT COUNT(*) FROM model_connection WHERE secret_ciphertext IS NOT NULL AND secret_ciphertext <> ''")
    long storedSecrets();

    @Update("UPDATE model_config SET provider = #{name}, base_url = #{url}, api_key_env = #{env}, updated_at = #{now}"
            + " WHERE connection_id = #{id}")
    int refreshModels(@Param("id") long id, @Param("name") String name, @Param("url") String url,
            @Param("env") String env, @Param("now") Instant now);

    @Delete("DELETE FROM model_connection WHERE id = #{id}")
    int delete(long id);
}
