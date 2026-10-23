package com.vimix.modelcfg.mapper;

import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 导入先锁服务连接，再读取其模型身份，同连接的批量导入顺序执行。 */
@Mapper
public interface ModelCatalogImportMapper {
    @Select("SELECT id FROM model_config WHERE connection_id = #{connectionId} AND BINARY model_id = #{modelId}"
            + " AND kind = #{kind} AND protocol = #{protocol} ORDER BY id LIMIT 1 FOR UPDATE")
    Optional<Long> findExisting(@Param("connectionId") long connectionId, @Param("modelId") String modelId,
            @Param("kind") String kind, @Param("protocol") String protocol);
}
