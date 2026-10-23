package com.vimix.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.account.mapper.VerificationMapper;
import com.vimix.account.model.AuthModels.ChannelRow;
import com.vimix.account.service.MessageChannelCredentials;
import com.vimix.account.service.MessageChannelService;
import com.vimix.account.service.MessageSecretVault;
import com.vimix.admin.mapper.AdminMapper;
import com.vimix.admin.mapper.AdminQueryMapper;
import com.vimix.admin.service.AdminOpsService.ChannelInput;
import com.vimix.agent.service.AgentHostClient;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.credit.mapper.OrderMapper;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 实际执行迁移、MyBatis 与事务；测试库随机命名，结束后删除，不接触业务数据。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_MESSAGE_CHANNEL_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AdminMessageChannelMysqlTest {
    private final String database = "vimix_channel_test_" + UUID.randomUUID().toString().replace("-", "");
    private final AdminPrincipal admin = new AdminPrincipal(1, "测试管理员", Set.of("channels"));
    private final Clock clock = Clock.systemUTC();
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<String, Object> smtp = Map.of("host", "smtp.example.test", "port", 465,
            "security", "SSL", "username", "user@example.test");
    @TempDir static Path directory;
    private UnpooledDataSource control;
    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private VerificationMapper mapper;
    private MessageSecretVault vault;
    private MessageChannelCredentials credentials;
    private AdminAuthService audit;
    private MessageChannelService messages;
    private AdminOpsService service;

    @BeforeAll void fixture() throws Exception {
        String url = System.getenv("VIMIX_MESSAGE_CHANNEL_TEST_JDBC_URL");
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:") || url.startsWith("jdbc:mysql://localhost:"));
        String user = System.getenv().getOrDefault("VIMIX_MESSAGE_CHANNEL_TEST_DB_USER", "root");
        String password = System.getenv().getOrDefault("VIMIX_MESSAGE_CHANNEL_TEST_DB_PASSWORD", "123456");
        control = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url, user, password);
        try (Connection connection = control.getConnection(); Statement sql = connection.createStatement()) {
            sql.execute("CREATE DATABASE " + database + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        }
        int start = url.indexOf('/', "jdbc:mysql://".length());
        int query = url.indexOf('?', start);
        String privateUrl = url.substring(0, start + 1) + database + (query < 0 ? "" : url.substring(query));
        var source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", privateUrl, user, password);
        jdbc = new JdbcTemplate(source);
        try (Connection connection = source.getConnection()) {
            ScriptRunner runner = new ScriptRunner(connection);
            runner.setLogWriter(null);
            runner.setStopOnError(true);
            Path root = Files.isDirectory(Path.of("database")) ? Path.of("database") : Path.of("..", "database");
            for (String script : new String[] { "schema/001_account_billing.sql", "upgrade/003_channel_config.sql",
                    "upgrade/016_message_channel_secret.sql" }) {
                try (Reader reader = Files.newBufferedReader(root.resolve(script))) { runner.runScript(reader); }
            }
        }
        jdbc.update("INSERT INTO verification_policy VALUES (1,6,300,60,5,UTC_TIMESTAMP(3))");
        Configuration config = new Configuration(new Environment("channel-private-test", new SpringManagedTransactionFactory(), source));
        config.setMapUnderscoreToCamelCase(true);
        config.setArgNameBasedConstructorAutoMapping(true);
        config.addMapper(VerificationMapper.class);
        mapper = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config)).getMapper(VerificationMapper.class);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        VimixProperties props = new VimixProperties("local", directory.toString(), 24, 24, "t", "k", "p", "http://h", "http://s", "http://b", null, 0);
        vault = new MessageSecretVault(props);
        credentials = new MessageChannelCredentials(mapper, vault, new SecretResolver(props));
        audit = mock(AdminAuthService.class);
        messages = mock(MessageChannelService.class);
        service = new AdminOpsService(mapper, mock(AdminQueryMapper.class), mock(AdminMapper.class), mock(OrderMapper.class),
                mock(AgentHostClient.class), audit, props, clock, messages, json, credentials);
    }

    @BeforeEach void resetRows() {
        jdbc.update("DELETE FROM message_channel");
        jdbc.update("INSERT INTO message_channel(channel,provider,status,updated_at) VALUES ('EMAIL','NONE','UNCONFIGURED',UTC_TIMESTAMP(3)),('SMS','NONE','UNCONFIGURED',UTC_TIMESTAMP(3))");
        reset(audit, messages);
    }

    @AfterAll void cleanup() throws Exception {
        if (control != null && database.matches("vimix_channel_test_[a-f0-9]{32}")) {
            try (Connection connection = control.getConnection(); Statement sql = connection.createStatement()) {
                sql.execute("DROP DATABASE IF EXISTS " + database);
            }
        }
    }

    private AdminOpsService.AccessConfig save(ChannelInput input) {
        return transactions.execute(status -> service.setChannel(admin, "EMAIL", input));
    }

    private ChannelInput input(String secret, String reason) { return new ChannelInput("SMTP", "user@example.test", secret, smtp, reason); }

    @Test void newlySavedCredentialIsEncryptedAndPublicResponseAndAuditAreRedacted() {
        ChannelInput input = input("mail-private-key", "配置 mail-private-key");
        var response = save(input);
        ChannelRow row = mapper.channel("EMAIL");
        assertNull(row.secretEnv());
        assertTrue(row.secretCiphertext().startsWith("c1:"));
        assertEquals("mail-private-key", vault.decrypt("EMAIL", row.secretCiphertext()));
        assertEquals(1, row.configVersion());
        assertEquals("UNVERIFIED", row.status());
        String published = json.writeValueAsString(response);
        assertTrue(published.contains("\"hasSecret\":true"));
        assertFalse(published.contains("secretEnv"));
        assertFalse(published.contains("secretCiphertext"));
        assertFalse(published.contains("mail-private-key"));
        assertFalse(input.toString().contains("mail-private-key"));
        assertFalse(row.toString().contains(row.secretCiphertext()));
        verify(audit).audit(1L, "MESSAGE_CHANNEL", "channel", "EMAIL", "配置 [凭据已隐藏]", "SMTP");
    }

    @Test void blankInputPreservesCiphertextAndNewInputRotatesItAndClearsPreviousTest() {
        save(input("old-key", "首次配置"));
        ChannelRow first = mapper.channel("EMAIL");
        assertEquals(1, mapper.recordTest("EMAIL", "VERIFIED", "已受理", first.configVersion(), clock.instant()));
        save(input("", "只改配置"));
        ChannelRow kept = mapper.channel("EMAIL");
        assertEquals(first.secretCiphertext(), kept.secretCiphertext());
        assertNull(kept.lastTestAt());
        assertNull(kept.lastTestResult());
        assertEquals("UNVERIFIED", kept.status());
        save(input("next-key", "old-key 替换 next-key"));
        ChannelRow rotated = mapper.channel("EMAIL");
        assertNotEquals(kept.secretCiphertext(), rotated.secretCiphertext());
        assertEquals("next-key", credentials.resolve(rotated).orElseThrow());
        verify(audit).audit(1L, "MESSAGE_CHANNEL", "channel", "EMAIL", "[凭据已隐藏] 替换 [凭据已隐藏]", "SMTP");
    }

    @Test void oldEnvironmentCredentialMigratesOnBlankSaveAndIsNeverReadAfterwards() throws Exception {
        Files.createDirectories(directory.resolve("secrets"));
        Path file = directory.resolve("secrets/backend.env");
        Files.writeString(file, "MAIL_TEST_KEY=legacy-password\n");
        jdbc.update("UPDATE message_channel SET provider='SMTP', secret_env='MAIL_TEST_KEY' WHERE channel='EMAIL'");
        save(input(null, "保留原凭据"));
        ChannelRow migrated = mapper.channel("EMAIL");
        assertNull(migrated.secretEnv());
        Files.writeString(file, "MAIL_TEST_KEY=changed-outside\n");
        assertEquals("legacy-password", credentials.resolve(migrated).orElseThrow());
        jdbc.update("UPDATE message_channel SET secret_ciphertext='c1:broken', secret_env='MAIL_TEST_KEY' WHERE channel='EMAIL'");
        assertThrows(BusinessException.class, () -> credentials.resolve(mapper.channel("EMAIL")));
    }

    @Test void clearingProviderRemovesCredentialsAndRequiresFreshPasswordWhenReenabled() {
        for (String provider : new String[] { "NONE", "DEV_MAILBOX" }) {
            save(input("mail-private-key", "配置"));
            save(new ChannelInput(provider, null, null, null, "切换发送服务"));
            ChannelRow row = mapper.channel("EMAIL");
            assertNull(row.secretCiphertext());
            assertNull(row.secretEnv());
            assertNull(row.configJson());
            assertFalse(credentials.hasSecret(row));
            assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BusinessException.class, () -> save(input(null, "重新启用"))).code());
        }
    }

    @Test void failedAuditRollsBackConfigurationAndSecretTogether() {
        doThrow(new IllegalStateException("audit unavailable")).when(audit).audit(anyLong(), any(), any(), any(), any(), any());
        assertThrows(IllegalStateException.class, () -> save(input("temporary-key", "配置")));
        assertNull(mapper.channel("EMAIL").secretCiphertext());
        assertEquals(0, mapper.channel("EMAIL").configVersion());
    }

    @Test void staleTestCannotVerifyChangedCredential() {
        save(input("old-key", "首次"));
        when(messages.sendTest(any(), any())).thenAnswer(call -> {
            save(input("new-key", "发送测试期间修改"));
            return "SMTP";
        });
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> service.testChannel(admin, "EMAIL", "recipient@example.test")).code());
        assertEquals("UNVERIFIED", mapper.channel("EMAIL").status());
        assertNull(mapper.channel("EMAIL").lastTestResult());
    }

    @Test void smtpWithoutAuthenticationAndSmsWithoutSecretPlaceholderCanSaveWithoutCredential() {
        save(new ChannelInput("SMTP", "user@example.test", null, Map.of("host", "localhost", "port", 25), "本机中继"));
        assertFalse(credentials.hasSecret(mapper.channel("EMAIL")));
        transactions.executeWithoutResult(status -> service.setChannel(admin, "SMS", new ChannelInput("HTTP_SMS", "Vimix", null,
                Map.of("url", "http://127.0.0.1/sms", "body", "{phone}"), "本机短信服务")));
        assertFalse(credentials.hasSecret(mapper.channel("SMS")));
        assertThrows(BusinessException.class, () -> transactions.executeWithoutResult(status -> service.setChannel(admin, "SMS",
                new ChannelInput("HTTP_SMS", "Vimix", null, Map.of("url", "http://127.0.0.1/sms", "body", "{secret}"), "需要鉴权"))));
    }
}
