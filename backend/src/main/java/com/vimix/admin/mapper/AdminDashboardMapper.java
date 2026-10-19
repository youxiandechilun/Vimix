package com.vimix.admin.mapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 首页专用聚合投影，不读取分页列表、不执行任何业务写入。DATETIME 列按 UTC 存储。 */
@Mapper
public interface AdminDashboardMapper {

    record UserTotals(long total, long active, long newUsers) {
    }

    record UserDaily(LocalDate date, long count) {
    }

    record OrderTotals(long orders, long creditedOrders, long creditedAmountMinor) {
    }

    record OrderDaily(LocalDate date, long orders, long creditedAmountMinor) {
    }

    record TaskTotals(long total, long succeeded, long failed, long running, long completed) {
    }

    record TaskDaily(LocalDate date, long total, long succeeded, long failed) {
    }

    record ModelTotals(long total, long enabled) {
    }

    record GroupCount(String code, long count) {
    }

    @Select("""
            <script>
            SELECT COUNT(*) AS total, COALESCE(SUM(status = 'ACTIVE'), 0) AS active,
              COALESCE(SUM(created_at >= #{start} AND created_at &lt; #{end}), 0) AS new_users
            FROM user_account
            <where><if test='!includeDev'>is_dev = 0</if></where>
            </script>
            """)
    UserTotals users(@Param("start") Instant start, @Param("end") Instant end,
            @Param("includeDev") boolean includeDev);

    @Select("""
            <script>
            SELECT DATE(DATE_ADD(created_at, INTERVAL 8 HOUR)) AS date, COUNT(*) AS count
            FROM user_account WHERE created_at >= #{start} AND created_at &lt; #{end}
            <if test='!includeDev'>AND is_dev = 0</if>
            GROUP BY date ORDER BY date
            </script>
            """)
    List<UserDaily> userTrend(@Param("start") Instant start, @Param("end") Instant end,
            @Param("includeDev") boolean includeDev);

    @Select("""
            <script>
            SELECT COALESCE(SUM(created_at >= #{start} AND created_at &lt; #{end}), 0) AS orders,
              COALESCE(SUM(status = 'CREDITED' AND currency = 'CNY'
                AND credited_at >= #{start} AND credited_at &lt; #{end}), 0) AS credited_orders,
              COALESCE(SUM(CASE WHEN status = 'CREDITED' AND currency = 'CNY'
                AND credited_at >= #{start} AND credited_at &lt; #{end} THEN amount_minor ELSE 0 END), 0)
                AS credited_amount_minor
            FROM purchase_order
            WHERE ((created_at >= #{start} AND created_at &lt; #{end})
              OR (credited_at >= #{start} AND credited_at &lt; #{end}))
            <if test='!includeDev'>AND is_dev = 0</if>
            </script>
            """)
    OrderTotals orders(@Param("start") Instant start, @Param("end") Instant end,
            @Param("includeDev") boolean includeDev);

    @Select("""
            <script>
            SELECT DATE(DATE_ADD(created_at, INTERVAL 8 HOUR)) AS date, COUNT(*) AS orders,
              0 AS credited_amount_minor
            FROM purchase_order WHERE created_at >= #{start} AND created_at &lt; #{end}
            <if test='!includeDev'>AND is_dev = 0</if>
            GROUP BY date ORDER BY date
            </script>
            """)
    List<OrderDaily> orderTrend(@Param("start") Instant start, @Param("end") Instant end,
            @Param("includeDev") boolean includeDev);

    @Select("""
            <script>
            SELECT DATE(DATE_ADD(credited_at, INTERVAL 8 HOUR)) AS date, 0 AS orders,
              SUM(amount_minor) AS credited_amount_minor
            FROM purchase_order WHERE credited_at >= #{start} AND credited_at &lt; #{end}
              AND status = 'CREDITED' AND currency = 'CNY'
            <if test='!includeDev'>AND is_dev = 0</if>
            GROUP BY date ORDER BY date
            </script>
            """)
    List<OrderDaily> creditedTrend(@Param("start") Instant start, @Param("end") Instant end,
            @Param("includeDev") boolean includeDev);

    @Select("""
            <script>
            SELECT status AS code, COUNT(*) AS count FROM purchase_order
            WHERE created_at >= #{start} AND created_at &lt; #{end}
            <if test='!includeDev'>AND is_dev = 0</if>
            GROUP BY status ORDER BY count DESC, code
            </script>
            """)
    List<GroupCount> orderStatuses(@Param("start") Instant start, @Param("end") Instant end,
            @Param("includeDev") boolean includeDev);

    @Select("""
            <script>
            SELECT COUNT(*) AS total, COALESCE(SUM(status = 'SUCCEEDED'), 0) AS succeeded,
              COALESCE(SUM(status = 'FAILED'), 0) AS failed,
              COALESCE(SUM(status IN ('QUEUED', 'RUNNING')), 0) AS running,
              COALESCE(SUM(status IN ('SUCCEEDED', 'FAILED', 'PARTIAL', 'CANCELLED')), 0) AS completed
            FROM business_task WHERE created_at >= #{start} AND created_at &lt; #{end}
            <if test='!includeDev'>AND is_dev = 0</if>
            </script>
            """)
    TaskTotals tasks(@Param("start") Instant start, @Param("end") Instant end,
            @Param("includeDev") boolean includeDev);

    @Select("""
            <script>
            SELECT DATE(DATE_ADD(created_at, INTERVAL 8 HOUR)) AS date, COUNT(*) AS total,
              COALESCE(SUM(status = 'SUCCEEDED'), 0) AS succeeded,
              COALESCE(SUM(status = 'FAILED'), 0) AS failed
            FROM business_task WHERE created_at >= #{start} AND created_at &lt; #{end}
            <if test='!includeDev'>AND is_dev = 0</if>
            GROUP BY date ORDER BY date
            </script>
            """)
    List<TaskDaily> taskTrend(@Param("start") Instant start, @Param("end") Instant end,
            @Param("includeDev") boolean includeDev);

    @Select("""
            <script>
            SELECT task_type AS code, COUNT(*) AS count FROM business_task
            WHERE created_at >= #{start} AND created_at &lt; #{end}
            <if test='!includeDev'>AND is_dev = 0</if>
            GROUP BY task_type ORDER BY count DESC, code
            </script>
            """)
    List<GroupCount> taskTypes(@Param("start") Instant start, @Param("end") Instant end,
            @Param("includeDev") boolean includeDev);

    @Select("""
            <script>
            SELECT status AS code, COUNT(*) AS count FROM business_task
            WHERE created_at >= #{start} AND created_at &lt; #{end}
            <if test='!includeDev'>AND is_dev = 0</if>
            GROUP BY status ORDER BY count DESC, code
            </script>
            """)
    List<GroupCount> taskStatuses(@Param("start") Instant start, @Param("end") Instant end,
            @Param("includeDev") boolean includeDev);

    @Select("""
            <script>
            SELECT COUNT(*) AS total, COALESCE(SUM(enabled = 1), 0) AS enabled FROM model_config
            <where><if test='!includeDev'>is_dev = 0</if></where>
            </script>
            """)
    ModelTotals models(@Param("includeDev") boolean includeDev);

    @Select("""
            <script>
            SELECT kind AS code, COUNT(*) AS count FROM model_config
            <where><if test='!includeDev'>is_dev = 0</if></where>
            GROUP BY kind ORDER BY count DESC, code
            </script>
            """)
    List<GroupCount> modelKinds(@Param("includeDev") boolean includeDev);
}
