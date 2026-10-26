package com.vimix.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.mapper.AdminMapper;
import com.vimix.admin.mapper.AdminUserDeletionMapper;
import com.vimix.account.mapper.VerificationMapper;
import com.vimix.account.model.AuthModels.Channel;
import com.vimix.account.model.AuthModels.Purpose;
import com.vimix.account.service.MessageChannelService;
import com.vimix.account.service.VerificationService;
import com.vimix.asset.mapper.AssetMapper;
import com.vimix.asset.mapper.StorageMapper;
import com.vimix.asset.model.StorageRows.ObjectRow;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GeneratedId;
import com.vimix.creator.mapper.CreatorMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

/** 只在本机显式启用，创建随机独立数据库；保留实际外键，不接触业务库的数据与结构。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_USAGE_TEST_JDBC_URL", matches = ".+")
class AdminUserDeletionMysqlTest {
    private Connection control;
    private String database;
    private boolean databaseCreated;
    private JdbcTemplate jdbc;
    private AdminUserDeletionMapper mapper;
    private AdminAuthService audit;
    private AdminUserDeletionService service;
    private TransactionTemplate transactions;
    private StorageMapper storage;
    private AssetMapper assets;
    private CreatorMapper creators;
    private VerificationMapper verification;
    private final AdminPrincipal admin = new AdminPrincipal(1, "隔离测试管理员", Set.of("users"));

    @BeforeEach
    void fixture() throws Exception {
        String original = System.getenv("VIMIX_USAGE_TEST_JDBC_URL");
        assertTrue(original.startsWith("jdbc:mysql://127.0.0.1:") || original.startsWith("jdbc:mysql://localhost:"));
        String username = System.getenv().getOrDefault("VIMIX_USAGE_TEST_DB_USER", "root");
        String password = System.getenv().getOrDefault("VIMIX_USAGE_TEST_DB_PASSWORD", "123456");
        var initial = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", original, username, password);
        control = initial.getConnection();
        database = "vimix_user_deletion_test_" + UUID.randomUUID().toString().replace("-", "");
        try (Statement statement = control.createStatement()) {
            statement.execute("CREATE DATABASE `" + database + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            databaseCreated = true;
        }
        int pathStart = original.indexOf('/', "jdbc:mysql://".length());
        assertTrue(pathStart > 0);
        int queryStart = original.indexOf('?');
        String testUrl = original.substring(0, pathStart + 1) + database
                + (queryStart < 0 ? "" : original.substring(queryStart));
        var source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", testUrl, username, password);
        try (Connection connection = source.getConnection()) {
            Path root = Files.isDirectory(Path.of("database/schema")) ? Path.of("database") : Path.of("../database");
            for (String file : new String[] { "schema/001_account_billing.sql", "schema/002_content_workbench.sql", "upgrade/024_audio_timeline_speech.sql", "upgrade/023_unified_creative_state.sql",
                    "upgrade/005_source_accounts.sql", "upgrade/020_generation_review.sql", "upgrade/026_generation_dependencies.sql" }) {
                ScriptUtils.executeSqlScript(connection,
                        new EncodedResource(new FileSystemResource(root.resolve(file)), StandardCharsets.UTF_8));
            }
        }
        var config = new Configuration(new Environment("isolated-user-deletion-test",
                new SpringManagedTransactionFactory(), source));
        config.setMapUnderscoreToCamelCase(true);
        config.setArgNameBasedConstructorAutoMapping(true);
        config.addMapper(AdminUserDeletionMapper.class);
        config.addMapper(AdminMapper.class);
        config.addMapper(StorageMapper.class);
        config.addMapper(AssetMapper.class);
        config.addMapper(CreatorMapper.class);
        config.addMapper(VerificationMapper.class);
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        mapper = session.getMapper(AdminUserDeletionMapper.class);
        storage = session.getMapper(StorageMapper.class);
        assets = session.getMapper(AssetMapper.class);
        creators = session.getMapper(CreatorMapper.class);
        verification = session.getMapper(VerificationMapper.class);
        audit = new AdminAuthService(session.getMapper(AdminMapper.class), mock(PasswordEncoder.class),
                Clock.fixed(Instant.parse("2026-10-20T00:00:00Z"), ZoneOffset.UTC));
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        service = new AdminUserDeletionService(mapper, audit, transactions);
        jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO user_account (id, account_name, nickname, created_at, updated_at)"
                + " VALUES (7, 'delete-test', '待清理测试用户', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))");
        jdbc.update("INSERT INTO credit_account (user_id, updated_at) VALUES (7, UTC_TIMESTAMP(3))");
        jdbc.update("INSERT INTO user_setting (user_id, updated_at) VALUES (7, UTC_TIMESTAMP(3))");
        jdbc.update("INSERT INTO user_session VALUES (REPEAT('a',64), 7, UTC_TIMESTAMP(3),"
                + " DATE_ADD(UTC_TIMESTAMP(3), INTERVAL 1 DAY), UTC_TIMESTAMP(3))");
        jdbc.update("INSERT INTO user_model_preference (user_id, kind, updated_at) VALUES (7, 'TEXT', UTC_TIMESTAMP(3))");
        jdbc.update("INSERT INTO source_account_policy (user_id, updated_at) VALUES (7, UTC_TIMESTAMP(3))");
        jdbc.update("INSERT INTO source_connection (user_id, platform, status, credential_cipher, created_at)"
                + " VALUES (7, 'douyin', 'PENDING', '', UTC_TIMESTAMP(3))");
        jdbc.update("INSERT INTO creator_tag (user_id, name) VALUES (7, '测试标签')");
        jdbc.update("INSERT INTO verification_code (channel,target,purpose,user_id,code_hash,created_at,expires_at)"
                + " VALUES ('EMAIL','example@example.test','BIND',7,REPEAT('b',64),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
    }

    @AfterEach
    void cleanup() throws Exception {
        if (control == null) return;
        try (Connection connection = control) {
            if (databaseCreated) {
                assertTrue(database.matches("vimix_user_deletion_test_[0-9a-f]{32}"));
                try (Statement statement = connection.createStatement()) {
                    statement.execute("DROP DATABASE `" + database + "`");
                }
            }
        }
    }

    @Test
    void actualForeignKeysAllowNewUserAndDefaultsToBeDeletedAndAuditPersists() {
        service.delete(admin, 7, "清理测试账号");
        for (String table : new String[] { "user_account", "credit_account", "user_setting", "user_session",
                "user_model_preference", "source_account_policy", "source_connection", "creator_tag", "verification_code" }) {
            assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class));
        }
        assertEquals("清理测试账号", jdbc.queryForObject("SELECT reason FROM audit_log WHERE action='USER_DELETE'", String.class));
        assertEquals("7", jdbc.queryForObject("SELECT target_id FROM audit_log WHERE action='USER_DELETE'", String.class));
        // 物理删除后可重新使用原账号名，不保留逻辑删除行。
        jdbc.update("INSERT INTO user_account (account_name,nickname,created_at,updated_at)"
                + " VALUES ('delete-test','新用户',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
    }

    @Test
    void ordersAndEvenZeroAmountLedgerHistoryBlockDeletionAndPreserveAllDependencies() {
        jdbc.update("INSERT INTO purchase_order (order_no,user_id,order_type,sku_version_id,sku_name,amount_minor,"
                + "currency,channel,status,expires_at,created_at,updated_at) VALUES ('delete-test-order',7,'CREDIT_PACKAGE',"
                + "1,'测试积分包',100,'CNY','DEV','CLOSED',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        jdbc.update("INSERT INTO credit_ledger (event_key,user_id,entry_type,amount_micro,balance_after_micro,"
                + "available_after_micro,operator,created_at) VALUES ('delete-test-ledger',7,'ADJUST',0,0,0,'test',UTC_TIMESTAMP(3))");
        var error = assertThrows(BusinessException.class, () -> service.delete(admin, 7, "清理"));
        assertEquals(ErrorCode.CONFLICT, error.code());
        assertTrue(error.getMessage().contains("订单记录"));
        assertTrue(error.getMessage().contains("账本记录"));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM purchase_order", Long.class));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM credit_ledger", Long.class));
        assertDefaultsPreserved();
    }

    @Test
    void actualCreativeAndUnconstrainedFileOwnershipAreChecked() {
        jdbc.update("INSERT INTO project (user_id,mode,title,status,created_at,updated_at)"
                + " VALUES (7,'REFERENCE','测试创作','DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        jdbc.update("INSERT INTO storage_object (owner_user_id,scope,sha256,size_bytes,mime_type,storage_key,created_at)"
                + " VALUES (7,'PERSISTENT',REPEAT('c',64),1,'image/png','test-file',UTC_TIMESTAMP(3))");
        var error = assertThrows(BusinessException.class, () -> service.delete(admin, 7, "清理"));
        assertEquals(ErrorCode.CONFLICT, error.code());
        assertTrue(error.getMessage().contains("创作项目"));
        assertTrue(error.getMessage().contains("文件"));
        assertDefaultsPreserved();
    }

    @Test
    void aNewForeignKeyReferenceCannotProduceSqlLeakOrPartiallyDeleteDefaults() {
        jdbc.execute("CREATE TABLE deletion_test_reference (user_id BIGINT PRIMARY KEY,"
                + " FOREIGN KEY (user_id) REFERENCES user_account(id)) ENGINE=InnoDB");
        jdbc.update("INSERT INTO deletion_test_reference VALUES (7)");
        var error = assertThrows(BusinessException.class, () -> service.delete(admin, 7, "清理"));
        assertEquals(ErrorCode.CONFLICT, error.code());
        assertFalse(error.getMessage().contains("deletion_test_reference"));
        assertFalse(error.getMessage().contains("DELETE"));
        assertDefaultsPreserved();
    }

    @Test
    void failureAfterActualAuditInsertionRollsBackUserCleanupAndAuditTogether() {
        AdminAuthService failingAudit = spy(audit);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("测试审计后事务失败");
        }).when(failingAudit).audit(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString());
        var failingService = new AdminUserDeletionService(mapper, failingAudit, transactions);
        assertThrows(IllegalStateException.class, () -> failingService.delete(admin, 7, "清理"));
        assertDefaultsPreserved();
    }

    @Test
    void deleteLocksOutAllFourUnconstrainedWritersAndNoneCanInsertAfterCommit() throws Exception {
        Instant now = Instant.parse("2026-10-20T00:00:00Z");
        CountDownLatch started = new CountDownLatch(4);
        List<Future<Integer>> waiting = new ArrayList<>();
        try (var executor = Executors.newFixedThreadPool(4)) {
            transactions.executeWithoutResult(status -> {
                mapper.lockUser(7).orElseThrow();
                waiting.add(executor.submit(() -> {
                    started.countDown();
                    return storage.insert(new GeneratedId(), storageRow(), now);
                }));
                waiting.add(executor.submit(() -> {
                    started.countDown();
                    return assets.insertUpload(new GeneratedId(), 7, "IMAGE", "测试图片.png", 1, now);
                }));
                waiting.add(executor.submit(() -> {
                    started.countDown();
                    return creators.insertTag(7, "并发标签");
                }));
                waiting.add(executor.submit(() -> {
                    started.countDown();
                    return verification.insert(new GeneratedId(), "EMAIL", "concurrent@example.test", "BIND", 7L,
                            "d".repeat(64), now, now.plusSeconds(300));
                }));
                assertTrue(assertDoesNotThrow(() -> started.await(5, TimeUnit.SECONDS)));
                for (Future<Integer> future : waiting) {
                    assertThrows(TimeoutException.class, () -> future.get(150, TimeUnit.MILLISECONDS));
                }
                service.delete(admin, 7, "并发删除测试");
            });
            for (Future<Integer> future : waiting) assertEquals(0, future.get(5, TimeUnit.SECONDS));
        }
        for (String table : new String[] { "storage_object", "upload_session", "creator_tag", "verification_code" }) {
            assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class));
        }
        // 未登录注册验证码没有所属用户，仍允许生成。
        assertEquals(1, verification.insert(new GeneratedId(), "EMAIL", "new@example.test", "REGISTER", null,
                "e".repeat(64), now, now.plusSeconds(300)));
    }

    @Test
    void earlierStorageCommitHoldsParentShareLockAndDeletionThenSeesItsHistory() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        List<Future<BusinessException>> deletion = new ArrayList<>();
        try (var executor = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(status -> {
                assertEquals(1, storage.insert(new GeneratedId(), storageRow(), Instant.parse("2026-10-20T00:00:00Z")));
                deletion.add(executor.submit(() -> {
                    started.countDown();
                    return assertThrows(BusinessException.class, () -> service.delete(admin, 7, "并发删除测试"));
                }));
                assertTrue(assertDoesNotThrow(() -> started.await(5, TimeUnit.SECONDS)));
                assertThrows(TimeoutException.class, () -> deletion.getFirst().get(150, TimeUnit.MILLISECONDS));
            });
            BusinessException error = deletion.getFirst().get(5, TimeUnit.SECONDS);
            assertEquals(ErrorCode.CONFLICT, error.code());
            assertTrue(error.getMessage().contains("文件"));
        }
        assertDefaultsPreserved();
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM storage_object", Long.class));
    }

    @Test
    void failedMessageDeliveryDoesNotLimitRetryOrDeleteUnrelatedVerification() {
        jdbc.update("INSERT INTO verification_policy VALUES (1,6,300,60,5,UTC_TIMESTAMP(3))");
        MessageChannelService channels = mock(MessageChannelService.class);
        when(channels.deliver(any(), anyString(), anyString(), anyString()))
                .thenThrow(new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE)).thenReturn("SMTP");
        var verificationService = new VerificationService(verification, channels,
                Clock.fixed(Instant.parse("2026-10-20T00:00:00Z"), ZoneOffset.UTC), transactions);
        assertThrows(BusinessException.class,
                () -> verificationService.send(Channel.EMAIL, "retry@example.test", Purpose.BIND, 7L));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM verification_code WHERE target='retry@example.test'", Long.class));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM verification_code WHERE target='example@example.test'", Long.class));
        assertEquals("SMTP", verificationService.send(Channel.EMAIL, "retry@example.test", Purpose.BIND, 7L).delivery());
        assertEquals(ErrorCode.CODE_TOO_FREQUENT, assertThrows(BusinessException.class,
                () -> verificationService.send(Channel.EMAIL, "retry@example.test", Purpose.BIND, 7L)).code());
        verify(channels, times(2)).deliver(any(), anyString(), anyString(), anyString());
    }

    @Test
    void failedResendPreservesPreviouslyDeliveredCodeUntilItsOriginalExpiry() {
        jdbc.update("INSERT INTO verification_policy VALUES (1,6,300,60,5,UTC_TIMESTAMP(3))");
        AtomicReference<Instant> time = new AtomicReference<>(Instant.parse("2026-10-20T00:00:00.123Z"));
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(invocation -> time.get());
        MessageChannelService channels = mock(MessageChannelService.class);
        AtomicReference<String> previousCode = new AtomicReference<>();
        when(channels.deliver(any(), anyString(), anyString(), anyString())).thenAnswer(invocation -> {
            previousCode.set(invocation.getArgument(3));
            return "SMTP";
        }).thenThrow(new BusinessException(ErrorCode.CHANNEL_UNAVAILABLE));
        var verificationService = new VerificationService(verification, channels, clock, transactions);
        verificationService.send(Channel.EMAIL, "resend@example.test", Purpose.BIND, 7L);
        long originalId = verification.latest("EMAIL", "resend@example.test", "BIND").orElseThrow().id();
        time.set(time.get().plusSeconds(61));
        assertThrows(BusinessException.class,
                () -> verificationService.send(Channel.EMAIL, "resend@example.test", Purpose.BIND, 7L));
        var previous = verification.latest("EMAIL", "resend@example.test", "BIND").orElseThrow();
        assertEquals(originalId, previous.id());
        assertTrue(previous.usable(time.get()));
        verificationService.verify(Channel.EMAIL, "resend@example.test", Purpose.BIND, previousCode.get());
        assertNotNull(verification.latest("EMAIL", "resend@example.test", "BIND").orElseThrow().consumedAt());
    }

    private static ObjectRow storageRow() {
        return new ObjectRow(0, 7, "PERSISTENT", "f".repeat(64), 1, "image/png", "concurrency/test.png", null, null, null, null);
    }

    private void assertDefaultsPreserved() {
        for (String table : new String[] { "user_account", "credit_account", "user_setting", "user_session",
                "source_account_policy", "source_connection", "creator_tag", "verification_code" }) {
            assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class));
        }
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log", Long.class));
    }
}
