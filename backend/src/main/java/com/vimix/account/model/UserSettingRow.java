package com.vimix.account.model;

/** 用户通用设置；显示时区为空时前端按 Asia/Shanghai 展示。 */
public record UserSettingRow(String displayTimezone, String downloadDir, boolean notifyInApp, boolean notifyEmail,
        boolean notifySms, int cacheLimitMb) {
}
