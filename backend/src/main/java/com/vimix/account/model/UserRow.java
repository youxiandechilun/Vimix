package com.vimix.account.model;

import java.time.Instant;

public record UserRow(
        long id,
        String accountName,
        String passwordHash,
        String nickname,
        Long avatarObjectId,
        String email,
        Instant emailVerifiedAt,
        String phone,
        Instant phoneVerifiedAt,
        String status,
        boolean isDev,
        Instant createdAt) {

    public boolean hasPassword() {
        return passwordHash != null;
    }

    public boolean hasVerifiedEmail() {
        return email != null && emailVerifiedAt != null;
    }

    public boolean hasVerifiedPhone() {
        return phone != null && phoneVerifiedAt != null;
    }

    public int loginMethodCount() {
        int count = 0;
        if (hasPassword() && (accountName != null || hasVerifiedEmail() || hasVerifiedPhone())) {
            count++;
        }
        if (hasVerifiedEmail()) {
            count++;
        }
        if (hasVerifiedPhone()) {
            count++;
        }
        return count;
    }
}
