package com.vimix.admin.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 首页只读统计。无相应功能权限时，整个分区为 null。 */
public final class DashboardModels {

    private DashboardModels() {
    }

    public record Dashboard(Meta meta, Users users, Commerce commerce, Tasks tasks, Models models) {
    }

    /** 日期窗口为上海自然日，包含今日；时间点仍输出 UTC。 */
    public record Meta(int days, LocalDate startDate, LocalDate endDate, String timeZone, boolean includeDev,
            Instant generatedAt) {
    }

    /** total/active 为当前账号总量/正常账号总量，newUsers/trend 为窗口内注册量。 */
    public record Users(long total, long active, long newUsers, List<UserDay> trend) {
    }

    public record UserDay(LocalDate date, long count) {
    }

    /** orders/statuses 按创建日；到账量按到账日，仅统计 CREDITED 状态的 CNY 订单，金额单位为分。 */
    public record Commerce(long orders, long creditedOrders, long creditedAmountMinor, String currency,
            List<OrderDay> orderTrend, List<CodeCount> statuses) {
    }

    public record OrderDay(LocalDate date, long orders, long creditedAmountMinor) {
    }

    /**
     * 任务均按创建日落在窗口中统计；running 包含 QUEUED/RUNNING。
     * successRate 为百分比，分母为 SUCCEEDED/FAILED/PARTIAL/CANCELLED；无确定终态时为 null。
     */
    public record Tasks(long total, long succeeded, long failed, long running, BigDecimal successRate,
            List<TaskDay> trend, List<CodeCount> types, List<CodeCount> statuses) {
    }

    public record TaskDay(LocalDate date, long total, long succeeded, long failed) {
    }

    /** 当前配置数量；enabled 仅表示配置启用，并不表示供应商可用性。 */
    public record Models(long total, long enabled, List<CodeCount> byKind) {
    }

    public record CodeCount(String code, long count) {
    }
}
