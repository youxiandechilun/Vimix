package com.vimix.admin.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.vimix.account.mapper.SessionMapper;
import com.vimix.account.mapper.UserMapper;
import com.vimix.account.mapper.VerificationMapper;
import com.vimix.account.service.AuthService;
import com.vimix.account.service.MessageChannelService;
import com.vimix.account.service.SessionService;
import com.vimix.account.service.VerificationService;
import com.vimix.admin.controller.AdminUserPasswordController;
import com.vimix.admin.mapper.AdminMapper;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.auth.Tokens;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.config.WebConfig;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.credit.service.CreditAccountService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.catalina.startup.Tomcat;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

/** 显式启用的真实 MySQL/HTTP 验证；每例使用随机独立数据库，不修改日常账号。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_USAGE_TEST_JDBC_URL", matches = ".+")
class AdminUserPasswordMysqlTest {
    private static final Instant NOW = Instant.parse("2026-10-24T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(4);
    private final AdminPrincipal admin = new AdminPrincipal(1, "隔离测试管理员", Set.of("users"));
    @TempDir Path serverRoot;
    private Connection control;
    private String database;
    private boolean databaseCreated;
    private JdbcTemplate jdbc;
    private UserMapper users;
    private SessionMapper sessions;
    private AdminAuthService audit;
    private AdminUserPasswordService service;
    private TransactionTemplate transactions;
    private DataSourceTransactionManager manager;
    private VimixProperties properties;
    private String originalHash;

    @BeforeEach
    void fixture() throws Exception {
        String original = System.getenv("VIMIX_USAGE_TEST_JDBC_URL");
        assertTrue(original.startsWith("jdbc:mysql://127.0.0.1:") || original.startsWith("jdbc:mysql://localhost:"));
        String username = System.getenv().getOrDefault("VIMIX_USAGE_TEST_DB_USER", "root");
        String password = System.getenv().getOrDefault("VIMIX_USAGE_TEST_DB_PASSWORD", "123456");
        control = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", original, username, password).getConnection();
        database = "vimix_user_password_test_" + UUID.randomUUID().toString().replace("-", "");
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
            ScriptUtils.executeSqlScript(connection, new EncodedResource(
                    new FileSystemResource(root.resolve("schema/001_account_billing.sql")), StandardCharsets.UTF_8));
        }
        var config = new Configuration(new Environment("isolated-user-password-test",
                new SpringManagedTransactionFactory(), source));
        config.setMapUnderscoreToCamelCase(true);
        config.setArgNameBasedConstructorAutoMapping(true);
        config.addMapper(UserMapper.class);
        config.addMapper(SessionMapper.class);
        config.addMapper(AdminMapper.class);
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        users = session.getMapper(UserMapper.class);
        sessions = session.getMapper(SessionMapper.class);
        audit = new AdminAuthService(session.getMapper(AdminMapper.class), passwords, CLOCK);
        manager = new DataSourceTransactionManager(source);
        transactions = new TransactionTemplate(manager);
        service = new AdminUserPasswordService(users, sessions, passwords, audit, CLOCK, transactions);
        properties = mock(VimixProperties.class);
        when(properties.sessionTtlHours()).thenReturn(24);
        jdbc = new JdbcTemplate(source);
        originalHash = passwords.encode("Original123");
        jdbc.update("INSERT INTO user_account (id,account_name,password_hash,nickname,created_at,updated_at)"
                + " VALUES (7,'password-test',?,'密码测试用户',?,?),(8,'unrelated-user',?,'其他用户',?,?)",
                originalHash, NOW, NOW, originalHash, NOW, NOW);
        sessions.insert(Tokens.sha256("first-test-session"), 7, NOW, NOW.plusSeconds(3600));
        sessions.insert(Tokens.sha256("second-test-session"), 7, NOW, NOW.plusSeconds(3600));
        sessions.insert(Tokens.sha256("unrelated-test-session"), 8, NOW, NOW.plusSeconds(3600));
    }

    @AfterEach
    void cleanup() throws Exception {
        if (control == null) return;
        try (Connection connection = control) {
            if (databaseCreated) {
                assertTrue(database.matches("vimix_user_password_test_[0-9a-f]{32}"));
                try (Statement statement = connection.createStatement()) {
                    statement.execute("DROP DATABASE `" + database + "`");
                }
            }
        }
    }

    @Test
    void actualHashSessionDeletionAndAuditCommitTogetherWithoutChangingOtherUsers() {
        service.resetPassword(admin, 7, "Changed123", " 协助找回账号 Changed123 ");
        String hash = users.findById(7).orElseThrow().passwordHash();
        assertNotEquals(originalHash, hash);
        assertTrue(passwords.matches("Changed123", hash));
        assertFalse(passwords.matches("Original123", hash));
        assertEquals(0L, countSessions(7));
        assertEquals(1L, countSessions(8));
        assertEquals(originalHash, users.findById(8).orElseThrow().passwordHash());
        assertEquals("协助找回账号 [密码已隐藏]", jdbc.queryForObject(
                "SELECT reason FROM audit_log WHERE action='USER_PASSWORD_RESET'", String.class));
        assertEquals("7", jdbc.queryForObject("SELECT target_id FROM audit_log", String.class));
        assertFalse(jdbc.queryForObject("SELECT detail FROM audit_log", String.class).contains(hash));
        assertTrue(sessions.findActiveUser(Tokens.sha256("first-test-session"), NOW).isEmpty());
        assertEquals(ErrorCode.LOGIN_FAILED, assertThrows(BusinessException.class,
                () -> loginService(users).loginPassword("password-test", "Original123")).code());
        assertEquals(7, loginService(users).loginPassword("password-test", "Changed123").userId());
        assertEquals(1L, countSessions(7));
    }

    @Test
    void disabledUserCanBeResetWithoutReactivatingTheAccount() {
        jdbc.update("UPDATE user_account SET status='DISABLED' WHERE id=7");
        service.resetPassword(admin, 7, "Changed123", "协助找回账号");
        assertEquals("DISABLED", users.findById(7).orElseThrow().status());
        assertEquals(0L, countSessions(7));
        assertThrows(BusinessException.class, () -> loginService(users).loginPassword("password-test", "Changed123"));
        assertEquals(0L, countSessions(7));
    }

    @Test
    void failureAfterAuditInsertRollsBackActualPasswordSessionsAndAudit() {
        var failingAudit = spy(audit);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("测试审计后事务失败");
        }).when(failingAudit).audit(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString());
        var failingService = new AdminUserPasswordService(users, sessions, passwords, failingAudit, CLOCK, transactions);
        assertThrows(IllegalStateException.class,
                () -> failingService.resetPassword(admin, 7, "Changed123", "协助找回账号"));
        assertEquals(originalHash, users.findById(7).orElseThrow().passwordHash());
        assertEquals(2L, countSessions(7));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log", Long.class));
    }

    @Test
    void oldPasswordLoginWaitingForResetUsesLatestLockedHashAndCannotCreateASession() throws Exception {
        CountDownLatch awaitingUserLock = new CountDownLatch(1);
        var loginUsers = mock(UserMapper.class, org.mockito.AdditionalAnswers.delegatesTo(users));
        doAnswer(invocation -> {
            awaitingUserLock.countDown();
            return users.findByIdForUpdate(7);
        }).when(loginUsers).findByIdForUpdate(7);
        var auth = loginService(loginUsers);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var pending = transactions.execute(status -> {
                service.resetPassword(admin, 7, "Changed123", "并发重置测试");
                var login = executor.submit(() -> assertThrows(BusinessException.class,
                        () -> auth.loginPassword("password-test", "Original123")));
                assertTrue(assertDoesNotThrow(() -> awaitingUserLock.await(5, TimeUnit.SECONDS)));
                assertThrows(TimeoutException.class, () -> login.get(150, TimeUnit.MILLISECONDS));
                return login;
            });
            assertNotNull(pending);
            assertEquals(ErrorCode.LOGIN_FAILED, pending.get(5, TimeUnit.SECONDS).code());
        }
        assertEquals(0L, countSessions(7));
        assertEquals(1L, countSessions(8));
    }

    @Test
    void realHttpEnforcesAuthenticationPermissionInputAndReturnsOnlyStandardEmptyData() throws Exception {
        jdbc.update("INSERT INTO admin_user (id,username,password_hash,display_name,permissions,created_at)"
                + " VALUES (1,'password-admin',?,'测试管理员','users',?),(2,'readonly-admin',?,'只读管理员','models',?)",
                originalHash, NOW, originalHash, NOW);
        jdbc.update("INSERT INTO admin_session (token_hash,admin_id,created_at,expires_at) VALUES (?,1,?,?),(?,2,?,?)",
                Tokens.sha256("users-admin-test"), NOW, NOW.plusSeconds(3600),
                Tokens.sha256("readonly-admin-test"), NOW, NOW.plusSeconds(3600));
        try (var http = startHttp()) {
            assertEquals(401, post(http.url(), null, "{}").statusCode());
            assertEquals(403, post(http.url(), "readonly-admin-test", validJson()).statusCode());
            assertEquals(400, post(http.url(), "users-admin-test", "{\"newPassword\":\"short\",\"reason\":\"协助找回\"}")
                    .statusCode());
            assertEquals(400, post(http.url(), "users-admin-test", "{").statusCode());
            assertEquals(404, post(http.url().resolve("/api/admin/users/999/password"), "users-admin-test", validJson())
                    .statusCode());
            assertEquals(originalHash, users.findById(7).orElseThrow().passwordHash());
            var response = post(http.url(), "users-admin-test", validJson());
            assertEquals(200, response.statusCode());
            var envelope = JsonMapper.builder().build().readTree(response.body());
            assertEquals("OK", envelope.get("code").asString());
            assertTrue(envelope.get("data").isNull());
            assertFalse(response.body().contains("Changed123"));
            assertFalse(response.body().contains("passwordHash"));
            assertEquals(0L, countSessions(7));
            assertTrue(passwords.matches("Changed123", users.findById(7).orElseThrow().passwordHash()));
        }
    }

    private AuthService loginService(UserMapper loginUsers) {
        var target = new AuthService(loginUsers, mock(VerificationMapper.class), mock(VerificationService.class),
                mock(MessageChannelService.class), new SessionService(sessions, properties, CLOCK),
                mock(CreditAccountService.class), passwords, CLOCK);
        var proxy = new ProxyFactory(target);
        proxy.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        return (AuthService) proxy.getProxy();
    }

    private long countSessions(long userId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM user_session WHERE user_id=?", Long.class, userId);
    }

    @EnableWebMvc
    @org.springframework.context.annotation.Configuration
    static class HttpConfiguration {
    }

    private HttpServer startHttp() throws Exception {
        var tomcat = new Tomcat();
        tomcat.setBaseDir(serverRoot.toString());
        tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var servletContext = tomcat.addContext("", serverRoot.toString());
        servletContext.setParentClassLoader(getClass().getClassLoader());
        var context = new GenericWebApplicationContext();
        new AnnotatedBeanDefinitionReader(context).register(HttpConfiguration.class);
        context.registerBean(AdminUserPasswordController.class, () -> new AdminUserPasswordController(service));
        context.registerBean(GlobalExceptionHandler.class);
        context.registerBean(WebConfig.class, () -> new WebConfig(new AuthInterceptor(
                new SessionService(sessions, properties, CLOCK), audit, properties), new PrincipalArgumentResolver()));
        var servlet = Tomcat.addServlet(servletContext, "dispatcher", new DispatcherServlet(context));
        servlet.setLoadOnStartup(1);
        servletContext.addServletMappingDecoded("/", "dispatcher");
        try {
            tomcat.start();
        } catch (Exception ex) {
            tomcat.destroy();
            context.close();
            throw ex;
        }
        return new HttpServer(tomcat, context,
                URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort() + "/api/admin/users/7/password"));
    }

    private record HttpServer(Tomcat tomcat, GenericWebApplicationContext context, URI url) implements AutoCloseable {
        @Override public void close() throws Exception {
            try {
                tomcat.stop();
            } finally {
                tomcat.destroy();
                context.close();
            }
        }
    }

    private static String validJson() {
        return "{\"newPassword\":\"Changed123\",\"reason\":\"协助找回账号\"}";
    }

    private static HttpResponse<String> post(URI url, String token, String body) throws Exception {
        var request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json");
        if (token != null) request.header("Authorization", "Bearer " + token);
        return HttpClient.newHttpClient().send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
