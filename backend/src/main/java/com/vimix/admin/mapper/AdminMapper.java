package com.vimix.admin.mapper;

import com.vimix.admin.model.AdminRows.AdminRow;
import com.vimix.admin.model.AdminRows.AuditRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AdminMapper {

    @Select("SELECT id, username, password_hash, display_name, permissions, status FROM admin_user WHERE username = #{username}")
    Optional<AdminRow> findByUsername(@Param("username") String username);

    @Select("SELECT a.id, a.username, a.password_hash, a.display_name, a.permissions, a.status FROM admin_session s"
            + " JOIN admin_user a ON a.id = s.admin_id WHERE s.token_hash = #{hash} AND s.expires_at > #{now}"
            + " AND a.status = 'ACTIVE'")
    Optional<AdminRow> findBySession(@Param("hash") String hash, @Param("now") Instant now);

    @Insert("INSERT INTO admin_session (token_hash, admin_id, created_at, expires_at) VALUES (#{hash}, #{adminId}, #{now}, #{expiresAt})")
    int insertSession(@Param("hash") String hash, @Param("adminId") long adminId, @Param("now") Instant now,
            @Param("expiresAt") Instant expiresAt);

    @Delete("DELETE FROM admin_session WHERE token_hash = #{hash}")
    int deleteSession(@Param("hash") String hash);

    @Insert("INSERT INTO audit_log (admin_id, action, target_type, target_id, reason, detail, created_at)"
            + " VALUES (#{adminId}, #{action}, #{targetType}, #{targetId}, #{reason}, #{detail}, #{now})")
    int insertAudit(@Param("adminId") Long adminId, @Param("action") String action, @Param("targetType") String targetType,
            @Param("targetId") String targetId, @Param("reason") String reason, @Param("detail") String detail,
            @Param("now") Instant now);

    @Select("SELECT l.id, l.admin_id, a.display_name AS admin_name, l.action, l.target_type, l.target_id, l.reason,"
            + " l.detail, l.created_at FROM audit_log l LEFT JOIN admin_user a ON a.id = l.admin_id"
            + " ORDER BY l.id DESC LIMIT #{limit} OFFSET #{offset}")
    List<AuditRow> audits(@Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM audit_log")
    long auditCount();
}
