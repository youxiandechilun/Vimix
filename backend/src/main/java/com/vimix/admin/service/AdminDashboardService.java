package com.vimix.admin.service;

import com.vimix.admin.mapper.AdminDashboardMapper;
import com.vimix.admin.mapper.AdminDashboardMapper.GroupCount;
import com.vimix.admin.mapper.AdminDashboardMapper.OrderDaily;
import com.vimix.admin.mapper.AdminDashboardMapper.TaskDaily;
import com.vimix.admin.mapper.AdminDashboardMapper.UserDaily;
import com.vimix.admin.model.DashboardModels.CodeCount;
import com.vimix.admin.model.DashboardModels.Commerce;
import com.vimix.admin.model.DashboardModels.Dashboard;
import com.vimix.admin.model.DashboardModels.Meta;
import com.vimix.admin.model.DashboardModels.Models;
import com.vimix.admin.model.DashboardModels.OrderDay;
import com.vimix.admin.model.DashboardModels.TaskDay;
import com.vimix.admin.model.DashboardModels.Tasks;
import com.vimix.admin.model.DashboardModels.UserDay;
import com.vimix.admin.model.DashboardModels.Users;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 首页数据使用数据库聚合；权限判断在查询之前执行，避免泄漏未授权统计。 */
@Service
public class AdminDashboardService {

    private static final ZoneId DISPLAY_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<Integer> ALLOWED_DAYS = Set.of(7, 14, 30);

    private final AdminDashboardMapper mapper;
    private final Clock clock;

    public AdminDashboardService(AdminDashboardMapper mapper, Clock clock) {
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Dashboard overview(AdminPrincipal admin, int days, boolean includeDev) {
        if (!ALLOWED_DAYS.contains(days)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "统计天数仅支持 7、14 或 30 天");
        }
        Instant now = clock.instant();
        LocalDate last = now.atZone(DISPLAY_ZONE).toLocalDate();
        LocalDate first = last.minusDays(days - 1L);
        Instant start = first.atStartOfDay(DISPLAY_ZONE).toInstant();
        Instant end = last.plusDays(1).atStartOfDay(DISPLAY_ZONE).toInstant();
        List<LocalDate> dates = first.datesUntil(last.plusDays(1)).toList();
        Meta meta = new Meta(days, first, last, DISPLAY_ZONE.getId(), includeDev, now);
        return new Dashboard(meta,
                permitted(admin, "users") ? users(start, end, includeDev, dates) : null,
                permitted(admin, "credits") ? commerce(start, end, includeDev, dates) : null,
                permitted(admin, "tasks") ? tasks(start, end, includeDev, dates) : null,
                permitted(admin, "models") ? models(includeDev) : null);
    }

    private boolean permitted(AdminPrincipal admin, String permission) {
        return admin.permissions().contains(permission);
    }

    private Users users(Instant start, Instant end, boolean includeDev, List<LocalDate> dates) {
        var totals = mapper.users(start, end, includeDev);
        Map<LocalDate, UserDaily> rows = byDate(mapper.userTrend(start, end, includeDev), UserDaily::date);
        List<UserDay> trend = dates.stream().map(date -> new UserDay(date,
                rows.containsKey(date) ? rows.get(date).count() : 0)).toList();
        return new Users(totals.total(), totals.active(), totals.newUsers(), trend);
    }

    private Commerce commerce(Instant start, Instant end, boolean includeDev, List<LocalDate> dates) {
        var totals = mapper.orders(start, end, includeDev);
        Map<LocalDate, OrderDaily> rows = byDate(mapper.orderTrend(start, end, includeDev), OrderDaily::date);
        Map<LocalDate, OrderDaily> credited = byDate(mapper.creditedTrend(start, end, includeDev), OrderDaily::date);
        List<OrderDay> trend = dates.stream().map(date -> {
            OrderDaily row = rows.get(date);
            OrderDaily income = credited.get(date);
            return new OrderDay(date, row == null ? 0 : row.orders(), income == null ? 0 : income.creditedAmountMinor());
        }).toList();
        return new Commerce(totals.orders(), totals.creditedOrders(), totals.creditedAmountMinor(), "CNY", trend,
                groups(mapper.orderStatuses(start, end, includeDev)));
    }

    private Tasks tasks(Instant start, Instant end, boolean includeDev, List<LocalDate> dates) {
        var totals = mapper.tasks(start, end, includeDev);
        Map<LocalDate, TaskDaily> rows = byDate(mapper.taskTrend(start, end, includeDev), TaskDaily::date);
        List<TaskDay> trend = dates.stream().map(date -> {
            TaskDaily row = rows.get(date);
            return new TaskDay(date, row == null ? 0 : row.total(), row == null ? 0 : row.succeeded(),
                    row == null ? 0 : row.failed());
        }).toList();
        BigDecimal successRate = totals.completed() == 0 ? null
                : BigDecimal.valueOf(totals.succeeded()).multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(totals.completed()), 1, RoundingMode.HALF_UP);
        return new Tasks(totals.total(), totals.succeeded(), totals.failed(), totals.running(), successRate, trend,
                groups(mapper.taskTypes(start, end, includeDev)), groups(mapper.taskStatuses(start, end, includeDev)));
    }

    private Models models(boolean includeDev) {
        var totals = mapper.models(includeDev);
        return new Models(totals.total(), totals.enabled(), groups(mapper.modelKinds(includeDev)));
    }

    private static <T> Map<LocalDate, T> byDate(List<T> rows, Function<T, LocalDate> date) {
        return rows.stream().collect(Collectors.toMap(date, Function.identity()));
    }

    private static List<CodeCount> groups(List<GroupCount> rows) {
        return rows.stream().map(row -> new CodeCount(row.code(), row.count())).toList();
    }
}
