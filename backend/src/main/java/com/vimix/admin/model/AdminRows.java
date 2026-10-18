package com.vimix.admin.model;

import java.time.Instant;

public final class AdminRows {

    private AdminRows() {
    }

    public record AdminRow(long id, String username, String passwordHash, String displayName, String permissions,
            String status) {
    }

    public record AuditRow(long id, Long adminId, String adminName, String action, String targetType, String targetId,
            String reason, String detail, Instant createdAt) {
    }
}
