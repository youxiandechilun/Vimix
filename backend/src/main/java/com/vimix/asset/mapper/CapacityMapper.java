package com.vimix.asset.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 容量计量：博主数、各类素材保有量、进行中的上传预占。 */
@Mapper
public interface CapacityMapper {

    @Select("SELECT COUNT(*) FROM creator WHERE user_id = #{userId}")
    int creatorCount(@Param("userId") long userId);

    @Select("SELECT COUNT(*) FROM asset WHERE user_id = #{userId} AND asset_type = #{type}")
    int assetCount(@Param("userId") long userId, @Param("type") String assetType);

    @Select("SELECT COUNT(*) FROM upload_session WHERE user_id = #{userId} AND asset_type = #{type}"
            + " AND status = 'UPLOADING'")
    int uploadingCount(@Param("userId") long userId, @Param("type") String assetType);

    @Select("SELECT COALESCE(SUM(declared_bytes), 0) FROM upload_session WHERE user_id = #{userId} AND status = 'UPLOADING'")
    long uploadingBytes(@Param("userId") long userId);

    @Select("SELECT COALESCE(SUM(o.size_bytes), 0) FROM storage_object o WHERE o.owner_user_id = #{userId}"
            + " AND o.scope = 'PERSISTENT'")
    long storageBytes(@Param("userId") long userId);

    /** 锁定用户行，串行化同一用户的并发容量核验。 */
    @Select("SELECT id FROM user_account WHERE id = #{userId} FOR UPDATE")
    Long lockUser(@Param("userId") long userId);
}
