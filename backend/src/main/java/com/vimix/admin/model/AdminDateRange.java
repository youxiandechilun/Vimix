package com.vimix.admin.model;

import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** 管理端日期筛选按北京时间自然日解释，传给数据库的边界仍为 UTC 时间点。 */
public record AdminDateRange(Instant startInclusive, Instant endExclusive) {
    private static final ZoneId DISPLAY_ZONE = ZoneId.of("Asia/Shanghai");

    public static AdminDateRange of(LocalDate startDate, LocalDate endDate) {
        if (startDate != null && endDate != null && startDate.isAfter(endDate)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "开始日期不能晚于结束日期");
        }
        if (!supported(startDate) || !supported(endDate)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "日期需使用 1000 至 9999 年内的有效日期");
        }
        if (LocalDate.of(9999, 12, 31).equals(endDate)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "结束日期需早于 9999 年 12 月 31 日");
        }
        try {
            return new AdminDateRange(startDate == null ? null : startDate.atStartOfDay(DISPLAY_ZONE).toInstant(),
                    endDate == null ? null : endDate.plusDays(1).atStartOfDay(DISPLAY_ZONE).toInstant());
        } catch (DateTimeException | ArithmeticException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "日期超出支持范围，请重新选择");
        }
    }

    private static boolean supported(LocalDate date) {
        return date == null || date.getYear() >= 1000 && date.getYear() <= 9999;
    }
}
