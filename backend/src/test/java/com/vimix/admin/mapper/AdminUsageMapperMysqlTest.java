package com.vimix.admin.mapper;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import com.vimix.admin.service.AdminUsageService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.credit.mapper.OrderMapper;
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

/** 显式启用本机MySQL校验；全部数据位于连接私有临时表，连接关闭即清理。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_USAGE_TEST_JDBC_URL", matches = ".+")
class AdminUsageMapperMysqlTest {
    private SqlSession session;
    private AdminUsageMapper mapper;

    @BeforeEach
    void fixture() throws Exception {
        String url = System.getenv("VIMIX_USAGE_TEST_JDBC_URL");
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:") || url.startsWith("jdbc:mysql://localhost:"));
        var source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url,
                System.getenv().getOrDefault("VIMIX_USAGE_TEST_DB_USER", "root"),
                System.getenv().getOrDefault("VIMIX_USAGE_TEST_DB_PASSWORD", "123456"));
        var config = new Configuration(new Environment("temporary-usage-test", new JdbcTransactionFactory(), source));
        config.setMapUnderscoreToCamelCase(true);
        config.setArgNameBasedConstructorAutoMapping(true);
        config.addMapper(AdminUsageMapper.class);
        config.addMapper(OrderMapper.class);
        session = new SqlSessionFactoryBuilder().build(config).openSession();
        execute("SET time_zone = '+00:00'");
        execute("CREATE TEMPORARY TABLE user_account (id BIGINT, nickname VARCHAR(64), account_name VARCHAR(64))");
        execute("CREATE TEMPORARY TABLE model_config (id BIGINT, kind VARCHAR(8), code VARCHAR(64), display_name VARCHAR(64))");
        execute("CREATE TEMPORARY TABLE model_billing_identity (model_config_id BIGINT, kind VARCHAR(8), code VARCHAR(64), display_name VARCHAR(64))");
        execute("CREATE TEMPORARY TABLE billing_authorization (id BIGINT, user_id BIGINT, model_config_id BIGINT,"
                + " purpose VARCHAR(16), status VARCHAR(20), media_units INT, settled_text_micro BIGINT,"
                + " settled_media_micro BIGINT, max_micro BIGINT, is_dev BOOLEAN, created_at DATETIME(3))");
        execute("CREATE TEMPORARY TABLE usage_call (id BIGINT, authorization_id BIGINT, business_request_id VARCHAR(120),"
                + " provider_request_id VARCHAR(120), model_code VARCHAR(64), uncached_input_tokens BIGINT, output_tokens BIGINT,"
                + " cache_read_tokens BIGINT, cache_write_tokens BIGINT, exact_points DECIMAL(38,18), integrity VARCHAR(12), created_at DATETIME(3))");
        execute("CREATE TEMPORARY TABLE media_delivery_unit (id BIGINT, authorization_id BIGINT, model_code VARCHAR(64), status VARCHAR(12), unit_price_micro BIGINT)");
        execute("CREATE TEMPORARY TABLE business_task (id BIGINT PRIMARY KEY, authorization_id BIGINT, task_type VARCHAR(12), status VARCHAR(20),"
                + " error_code VARCHAR(40), error_message VARCHAR(500), created_at DATETIME(3), updated_at DATETIME(3),"
                + " KEY idx_task_authorization (authorization_id, id))");
        execute("CREATE TEMPORARY TABLE task_authorization (task_id BIGINT, authorization_id BIGINT, media_kind VARCHAR(8),"
                + " KEY idx_task_auth_authorization (authorization_id, task_id))");
        execute("CREATE TEMPORARY TABLE purchase_order (id BIGINT, order_no VARCHAR(40), user_id BIGINT, order_type VARCHAR(16),"
                + " sku_version_id BIGINT, sku_name VARCHAR(64), amount_minor BIGINT, currency CHAR(3), credit_micro BIGINT,"
                + " channel VARCHAR(32), merchant_id VARCHAR(64), provider_tx_id VARCHAR(100), status VARCHAR(24),"
                + " return_context VARCHAR(200), is_dev BOOLEAN, expires_at DATETIME(3), paid_at DATETIME(3),"
                + " credited_at DATETIME(3), created_at DATETIME(3))");
        execute("INSERT INTO user_account VALUES (1,'测试昵称','demo%account'),(2,'另一个用户','other')");
        execute("INSERT INTO model_config VALUES (1,'TEXT','text-model','文字模型'),(2,'IMAGE','image-model','图片模型'),(3,'VIDEO','video-model','视频模型')");
        execute("INSERT INTO billing_authorization VALUES (1,1,1,'ANALYSIS','SETTLED',0,1500000,0,2000000,1,'2026-10-19 00:00:00'),"
                + "(2,1,2,'GENERATION','SETTLED',3,0,9007199254740993,9007199254740993,1,'2026-10-19 00:00:00'),"
                + "(3,2,3,'GENERATION','RECONCILING',1,0,0,1000000,0,'2026-10-19 00:00:00')");
        mapper = session.getMapper(AdminUsageMapper.class);
    }

    @AfterEach
    void close() { if (session != null) session.close(); }

    private void execute(String sql) throws Exception {
        try (Statement statement = session.getConnection().createStatement()) { statement.execute(sql); }
    }

    @Test
    void usageAggregationNeverMultipliesCallsByMediaAndIncompleteUsageStaysNull() throws Exception {
        execute("INSERT INTO usage_call VALUES (1,1,'r1',NULL,'text-model',10,20,3,2,0.5,'COMPLETE','2026-10-19 00:00:00'),"
                + "(2,1,'r2',NULL,'text-model',1,2,3,4,1,'COMPLETE','2026-10-19 00:00:00')");
        execute("INSERT INTO media_delivery_unit VALUES (1,1,'text-model','DELIVERED',0),(2,1,'text-model','UNKNOWN',0)");
        var row = mapper.find(1);
        assertEquals("TEXT", row.contentType()); // 视频分析仍是文字模型调用。
        var usage = mapper.usageStats(List.of(1L)).getFirst();
        var media = mapper.mediaStats(List.of(1L)).getFirst();
        assertEquals(2, usage.usageCalls());
        assertEquals(45L, usage.textTokens());
        assertEquals(1, media.delivered());
        assertEquals(1, media.unknownMedia());
        assertEquals(2, mapper.calls(1).size());
        execute("UPDATE usage_call SET output_tokens = NULL, integrity = 'MISSING' WHERE id = 2");
        session.clearCache();
        assertNull(mapper.usageStats(List.of(1L)).getFirst().textTokens());
        assertEquals(1, mapper.usageStats(List.of(1L)).getFirst().pendingCalls());
        assertTrue(mapper.usageStats(List.of(2L)).isEmpty());
        assertEquals(9007199254740993L, mapper.find(2).settledMediaMicro());
    }

    @Test
    void filtersAndCountAgreeAndGenerationTaskLinksAreIncludedOnce() throws Exception {
        assertEquals(1, mapper.count("IMAGE", "demo!%", "SETTLED"));
        var page = mapper.search("IMAGE", "demo!%", "SETTLED", 20, 0);
        assertEquals(1, page.size());
        assertEquals(2, page.getFirst().id());
        assertEquals(0, mapper.count("IMAGE", "other", "SETTLED"));
        assertEquals(1, mapper.search("VIDEO", null, "RECONCILING", 20, 0).size());
        execute("INSERT INTO business_task VALUES (7,NULL,'GENERATE','FAILED','MEDIA_ERROR','生成失败','2026-10-19 00:00:00','2026-10-19 00:01:00'),"
                + "(8,1,'ANALYSIS','SUCCEEDED',NULL,NULL,'2026-10-19 00:00:00','2026-10-19 00:01:00')");
        execute("INSERT INTO task_authorization VALUES (7,2,'IMAGE'),(7,2,'VIDEO')");
        assertEquals(1, mapper.linkedTasks(2).size());
        assertEquals("FAILED", mapper.linkedTasks(2).getFirst().status());
        assertEquals("生成失败", mapper.linkedTasks(2).getFirst().errorMessage());
        assertEquals(8, mapper.directTasks(1).getFirst().id());
        assertTrue(mapper.directTasks(3).isEmpty());
        assertTrue(mapper.linkedTasks(3).isEmpty());
    }

    @Test
    void detailMergesDirectAndMediaTaskLinksOnceInTaskOrder() throws Exception {
        execute("INSERT INTO business_task VALUES (9,2,'GENERATE','SUCCEEDED',NULL,NULL,'2026-10-19 00:00:00','2026-10-19 00:01:00'),"
                + "(7,2,'GENERATE','FAILED','MEDIA_ERROR','生成失败','2026-10-19 00:00:00','2026-10-19 00:01:00'),"
                + "(10,NULL,'GENERATE','RUNNING',NULL,NULL,'2026-10-19 00:00:00','2026-10-19 00:01:00'),"
                + "(11,3,'GENERATE','RUNNING',NULL,NULL,'2026-10-19 00:00:00','2026-10-19 00:01:00')");
        execute("INSERT INTO task_authorization VALUES (7,2,'IMAGE'),(7,2,'VIDEO'),(10,2,'IMAGE'),(11,3,'VIDEO')");
        assertEquals(List.of(7L, 9L), mapper.directTasks(2).stream().map(AdminUsageMapper.TaskRow::id).toList());
        assertEquals(List.of(7L, 10L), mapper.linkedTasks(2).stream().map(AdminUsageMapper.TaskRow::id).toList());
        var detail = new AdminUsageService(mapper).detail(new AdminPrincipal(1, "测试管理员", Set.of("credits")), 2);
        assertEquals(List.of(7L, 9L, 10L), detail.tasks().stream().map(t -> t.id()).toList());
        assertEquals("生成失败", detail.tasks().getFirst().errorMessage());
    }

    @Test
    void beijingDateBoundariesFilterTheEntireUsageAndOrderDatasetsBeforePaging() throws Exception {
        execute("INSERT INTO user_account VALUES (3,'日期边界用户','date-user')");
        String[] timestamps = { "2026-10-18 15:59:59.999", "2026-10-18 16:00:00.000",
                "2026-10-19 15:59:59.999", "2026-10-19 16:00:00.000" };
        for (int i = 0; i < timestamps.length; i++) {
            int id = 10 + i;
            execute("INSERT INTO billing_authorization VALUES (" + id + ",3,1,'ANALYSIS','SETTLED',0,0,0,1000000,1,'" + timestamps[i] + "')");
            execute("INSERT INTO purchase_order (id, order_no, user_id, order_type, sku_version_id, sku_name, amount_minor, currency,"
                    + " credit_micro, channel, status, is_dev, expires_at, created_at) VALUES (" + id + ",'date-" + id
                    + "',3,'CREDIT_PACKAGE',1,'测试积分包',100,'CNY',1000000,'DEV','CREDITED',1,'2026-10-20 00:00:00','" + timestamps[i] + "')");
        }
        Instant start = Instant.parse("2026-10-18T16:00:00Z");
        Instant end = Instant.parse("2026-10-19T16:00:00Z");
        assertEquals(2, mapper.countByDate("TEXT", "date-user", "SETTLED", start, end));
        assertEquals(12, mapper.searchByDate("TEXT", "date-user", "SETTLED", start, end, 1, 0).getFirst().id());
        assertEquals(11, mapper.searchByDate("TEXT", "date-user", "SETTLED", start, end, 1, 1).getFirst().id());
        assertEquals(3, mapper.countByDate("TEXT", "date-user", "SETTLED", start, null));
        assertEquals(3, mapper.countByDate("TEXT", "date-user", "SETTLED", null, end));
        OrderMapper orders = session.getMapper(OrderMapper.class);
        assertEquals(2, orders.countByDate(3L, "CREDITED", start, end));
        assertEquals(12, orders.searchByDate(3L, "CREDITED", start, end, 1, 0).getFirst().id());
        assertEquals(11, orders.searchByDate(3L, "CREDITED", start, end, 1, 1).getFirst().id());
        assertEquals(4, orders.count(3L, "CREDITED"));
    }
}
