package com.vimix.admin.mapper;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 显式启用的本机 MySQL 集成检查。只创建连接私有临时表，不读取或改动同名持久表。
 * VIMIX_DASHBOARD_TEST_JDBC_URL 指向本机已有 schema；连接关闭自动清理临时数据。
 */
@EnabledIfEnvironmentVariable(named = "VIMIX_DASHBOARD_TEST_JDBC_URL", matches = ".+")
class AdminDashboardMapperMysqlTest {

    private static final Instant START = Instant.parse("2026-10-12T16:00:00Z");
    private static final Instant END = Instant.parse("2026-10-19T16:00:00Z");
    private SqlSession session;
    private AdminDashboardMapper mapper;

    @BeforeEach
    void temporaryTables() throws Exception {
        String url = System.getenv("VIMIX_DASHBOARD_TEST_JDBC_URL");
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:") || url.startsWith("jdbc:mysql://localhost:"),
                "临时数据检查仅允许显式指定的本机 MySQL");
        var source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url,
                System.getenv().getOrDefault("VIMIX_DASHBOARD_TEST_DB_USER", "root"),
                System.getenv().getOrDefault("VIMIX_DASHBOARD_TEST_DB_PASSWORD", "123456"));
        var config = new Configuration(new Environment("temporary-dashboard-test", new JdbcTransactionFactory(), source));
        config.setMapUnderscoreToCamelCase(true);
        config.setArgNameBasedConstructorAutoMapping(true);
        config.addMapper(AdminDashboardMapper.class);
        session = new SqlSessionFactoryBuilder().build(config).openSession();
        Connection connection = session.getConnection();
        try (Statement sql = connection.createStatement()) {
            sql.execute("SET time_zone = '+00:00'");
            sql.execute("CREATE TEMPORARY TABLE user_account (status VARCHAR(16), is_dev BOOLEAN, created_at DATETIME(3))");
            sql.execute("CREATE TEMPORARY TABLE purchase_order (status VARCHAR(24), currency VARCHAR(8),"
                    + " amount_minor BIGINT, is_dev BOOLEAN, created_at DATETIME(3), credited_at DATETIME(3))");
            sql.execute("CREATE TEMPORARY TABLE business_task (status VARCHAR(20), task_type VARCHAR(12),"
                    + " is_dev BOOLEAN, created_at DATETIME(3))");
            sql.execute("CREATE TEMPORARY TABLE model_config (kind VARCHAR(8), enabled BOOLEAN, is_dev BOOLEAN)");
        }
        mapper = session.getMapper(AdminDashboardMapper.class);
    }

    @AfterEach
    void close() {
        if (session != null) {
            session.close();
        }
    }

    private void fixture(String sql) throws Exception {
        try (Statement statement = session.getConnection().createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    @Test
    void utcBoundariesBecomeShanghaiDaysAndDevFilterAppliesToTotalsAndTrends() throws Exception {
        fixture("INSERT INTO user_account VALUES ('ACTIVE',0,'2026-10-12 15:59:59.999'),"
                + "('ACTIVE',0,'2026-10-12 16:00:00.000'),('DISABLED',0,'2026-10-13 15:59:59.999'),"
                + "('ACTIVE',1,'2026-10-13 16:00:00.000'),('ACTIVE',0,'2026-10-19 16:00:00.000')");
        var totals = mapper.users(START, END, false);
        assertEquals(4, totals.total());
        assertEquals(3, totals.active());
        assertEquals(2, totals.newUsers());
        var trend = mapper.userTrend(START, END, false);
        assertEquals(1, trend.size());
        assertEquals(LocalDate.of(2026, 10, 13), trend.getFirst().date());
        assertEquals(2, trend.getFirst().count());
        assertEquals(3, mapper.users(START, END, true).newUsers());
        assertEquals(2, mapper.userTrend(START, END, true).size());
    }

    @Test
    void revenueUsesCreditedDateCnyAndFinalStateIncludingOlderCreatedOrders() throws Exception {
        fixture("INSERT INTO purchase_order VALUES"
                + " ('CREDITED','CNY',1499,0,'2026-10-01 00:00:00','2026-10-12 16:00:00'),"
                + " ('CREDITED','USD',9900,0,'2026-10-13 00:00:00','2026-10-13 00:00:00'),"
                + " ('PAID','CNY',3000,0,'2026-10-13 00:00:00','2026-10-13 00:00:00'),"
                + " ('CREDITED','CNY',2000,1,'2026-10-13 00:00:00','2026-10-13 00:00:00'),"
                + " ('CREDITED','CNY',8000,0,'2026-10-13 00:00:00','2026-10-19 16:00:00')");
        var totals = mapper.orders(START, END, false);
        assertEquals(3, totals.orders());
        assertEquals(1, totals.creditedOrders());
        assertEquals(1499, totals.creditedAmountMinor());
        var trend = mapper.orderTrend(START, END, false);
        assertEquals(1, trend.size());
        assertEquals(LocalDate.of(2026, 10, 13), trend.getFirst().date());
        assertEquals(3, trend.getFirst().orders());
        assertEquals(1499, mapper.creditedTrend(START, END, false).getFirst().creditedAmountMinor());
        assertEquals(3499, mapper.orders(START, END, true).creditedAmountMinor());
        assertEquals(3, mapper.orderStatuses(START, END, false).stream().mapToLong(r -> r.count()).sum());
    }

    @Test
    void taskFinalStatesAndModelGroupsUseActualAggregatesWithDevExclusion() throws Exception {
        fixture("INSERT INTO business_task VALUES ('SUCCEEDED','CHAT',0,'2026-10-13 00:00:00'),"
                + "('FAILED','COMPOSE',0,'2026-10-13 00:00:00'),('PARTIAL','GENERATE',0,'2026-10-13 00:00:00'),"
                + "('CANCELLED','CHAT',0,'2026-10-13 00:00:00'),('UNKNOWN','GENERATE',0,'2026-10-13 00:00:00'),"
                + "('QUEUED','REDO_SHOT',0,'2026-10-13 00:00:00'),('RUNNING','CHAT',0,'2026-10-13 00:00:00'),"
                + "('SUCCEEDED','CHAT',1,'2026-10-13 00:00:00'),('FAILED','CHAT',0,'2026-10-19 16:00:00')");
        var tasks = mapper.tasks(START, END, false);
        assertEquals(7, tasks.total());
        assertEquals(1, tasks.succeeded());
        assertEquals(1, tasks.failed());
        assertEquals(2, tasks.running());
        assertEquals(4, tasks.completed());
        assertEquals(7, mapper.taskTrend(START, END, false).getFirst().total());
        assertEquals(7, mapper.taskTypes(START, END, false).stream().mapToLong(r -> r.count()).sum());
        assertEquals(7, mapper.taskStatuses(START, END, false).stream().mapToLong(r -> r.count()).sum());
        assertEquals(8, mapper.tasks(START, END, true).total());
        fixture("INSERT INTO model_config VALUES ('TEXT',1,0),('TEXT',0,0),('VIDEO',1,1),('IMAGE',1,0)");
        assertEquals(3, mapper.models(false).total());
        assertEquals(2, mapper.models(false).enabled());
        assertEquals(2, mapper.modelKinds(false).size());
        assertEquals(4, mapper.models(true).total());
        assertEquals(3, mapper.modelKinds(true).size());
    }
}
