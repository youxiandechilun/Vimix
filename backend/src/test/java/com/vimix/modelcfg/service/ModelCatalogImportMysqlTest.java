package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.admin.service.AdminModelService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.modelcfg.mapper.ModelCatalogImportMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelCatalogImportService.ImportInput;
import com.vimix.modelcfg.service.ModelCatalogImportService.ImportResult;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionInput;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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

/** 使用真实 MyBatis、加密存储和 MySQL 事务；仅创建并清理随机命名的私有测试库。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_MODEL_IMPORT_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ModelCatalogImportMysqlTest {
    private final String database = "vimix_model_import_test_" + UUID.randomUUID().toString().replace("-", "");
    private final AdminPrincipal admin = new AdminPrincipal(1, "测试管理员", Set.of("models"));
    @TempDir static Path directory;
    private UnpooledDataSource control;
    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private ModelCatalogImportService service;
    private ModelConnectionMapper connections;
    private ModelMapper models;
    private ModelSecretVault vault;
    private AdminAuthService audit;

    @BeforeAll void fixture() throws Exception {
        String url = System.getenv("VIMIX_MODEL_IMPORT_TEST_JDBC_URL");
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:") || url.startsWith("jdbc:mysql://localhost:"));
        String user = System.getenv().getOrDefault("VIMIX_MODEL_IMPORT_TEST_DB_USER", "root");
        String password = System.getenv().getOrDefault("VIMIX_MODEL_IMPORT_TEST_DB_PASSWORD", "123456");
        control = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url, user, password);
        try (Connection connection = control.getConnection(); Statement sql = connection.createStatement()) {
            sql.execute("CREATE DATABASE " + database + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        }
        int start = url.indexOf('/', "jdbc:mysql://".length()), query = url.indexOf('?', start);
        var source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url.substring(0, start + 1) + database
                + (query < 0 ? "" : url.substring(query)), user, password);
        jdbc = new JdbcTemplate(source);
        try (Connection connection = source.getConnection()) {
            ScriptRunner runner = new ScriptRunner(connection); runner.setLogWriter(null); runner.setStopOnError(true);
            Path root = Files.isDirectory(Path.of("database")) ? Path.of("database") : Path.of("..", "database");
            for (String script : new String[] { "schema/001_account_billing.sql", "upgrade/011_model_connections.sql",
                    "upgrade/014_audio_transcription.sql" }) {
                try (Reader reader = Files.newBufferedReader(root.resolve(script))) { runner.runScript(reader); }
            }
        }
        Configuration config = new Configuration(new Environment("model-import-private-test", new SpringManagedTransactionFactory(), source));
        config.setMapUnderscoreToCamelCase(true); config.setArgNameBasedConstructorAutoMapping(true);
        config.addMapper(ModelMapper.class); config.addMapper(ModelConnectionMapper.class); config.addMapper(ModelCatalogImportMapper.class);
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        models = session.getMapper(ModelMapper.class); connections = session.getMapper(ModelConnectionMapper.class);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        var properties = new VimixProperties("local", directory.toString(), 24, 24, "t", "k", "p", "http://h", "http://s", "http://b", null, 0);
        vault = new ModelSecretVault(properties); audit = mock(AdminAuthService.class);
        var secrets = new SecretResolver(properties);
        var connectionService = new ModelConnectionService(connections, vault, secrets, audit, Clock.systemUTC());
        var adminModels = new AdminModelService(models, audit, Clock.systemUTC(), connectionService);
        service = new ModelCatalogImportService(connectionService, connections, session.getMapper(ModelCatalogImportMapper.class),
                models, adminModels, vault, secrets);
    }

    @BeforeEach void resetRows() {
        jdbc.update("DELETE FROM model_price_version"); jdbc.update("DELETE FROM model_config"); jdbc.update("DELETE FROM model_connection");
        reset(audit);
    }

    @AfterAll void cleanup() throws Exception {
        if (control != null && database.matches("vimix_model_import_test_[a-f0-9]{32}")) {
            try (Connection connection = control.getConnection(); Statement sql = connection.createStatement()) {
                sql.execute("DROP DATABASE IF EXISTS " + database);
            }
        }
    }

    @Test void selectedModelsAreEnabledWithOneEncryptedConnectionAndNoInventedPrice() {
        ImportResult imported = save(0, List.of(model("provider/a", 8000), model("provider/b", 64000)));
        assertEquals(2, imported.createdCount()); assertEquals(2, imported.connection().modelCount());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM model_connection", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_price_version", Integer.class));
        var connection = connections.find(imported.connection().id()).orElseThrow();
        assertEquals("test-import-key", vault.decrypt(String.valueOf(connection.id()), connection.secretCiphertext()));
        assertFalse(JsonMapper.builder().build().writeValueAsString(imported).contains("test-import-key"));
        for (var view : imported.models()) {
            assertTrue(view.model().enabled()); assertFalse(view.model().isDefault()); assertFalse(view.model().isDev());
            assertEquals(connection.id(), view.model().connectionId()); assertTrue(view.prices().isEmpty());
        }
        assertEquals(8000, imported.models().getFirst().model().contextWindow());
        assertNotEquals(imported.models().getFirst().model().code(), imported.models().get(1).model().code());
    }

    @Test void repeatImportReusesIdentityAndOnlyEnablesSelectedModelsWithoutOverwritingCapabilities() {
        var first = save(0, List.of(model("provider/a", 8000), model("provider/b", 64000)));
        long selected = first.models().getFirst().model().id(), unselected = first.models().get(1).model().id();
        jdbc.update("UPDATE model_config SET enabled=0 WHERE connection_id=?", first.connection().id());
        var second = save(first.connection().id(), List.of(model("provider/a", 128000)));
        assertEquals(0, second.createdCount()); assertEquals(1, second.enabledCount()); assertEquals(1, second.existingCount());
        assertEquals(selected, second.models().getFirst().model().id());
        assertEquals(8000, second.models().getFirst().model().contextWindow());
        assertFalse(models.find(unselected).orElseThrow().enabled());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
    }

    @Test void invalidLaterRowRollsBackConnectionAndAllEarlierModels() {
        assertThrows(BusinessException.class, () -> save(0, List.of(model("valid", 8000), model("invalid", 10))));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_connection", Integer.class));
    }

    @Test void failingAuditRollsBackEntireImport() {
        doThrow(new IllegalStateException("audit test failure")).when(audit)
                .audit(anyLong(), eq("MODEL_SAVE"), any(), any(), any(), any());
        assertThrows(IllegalStateException.class, () -> save(0, List.of(model("first", 8000))));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_connection", Integer.class));
    }

    @Test void concurrentImportsOfExistingConnectionCreateOnlyOneModelPerIdentity() throws Exception {
        long connectionId = save(0, List.of(model("initial", 8000))).connection().id();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> { start.await(); return save(connectionId, List.of(model("same", 8000))); });
            var two = pool.submit(() -> { start.await(); return save(connectionId, List.of(model("same", 8000))); });
            start.countDown(); var a = one.get(15, TimeUnit.SECONDS); var b = two.get(15, TimeUnit.SECONDS);
            assertEquals(1, a.createdCount() + b.createdCount());
            assertEquals(a.models().getFirst().model().id(), b.models().getFirst().model().id());
        }
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
    }

    @Test void modelIdsRemainCaseSensitiveAndDuplicateRowsAreRejectedBeforeWriting() {
        var result = save(0, List.of(model("Model-X", 8000), model("model-x", 8000)));
        assertEquals(2, result.createdCount());
        assertThrows(BusinessException.class, () -> save(result.connection().id(), List.of(model("duplicate", 8000), model("duplicate", 16000))));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
    }

    @Test void repeatAndUnrelatedImportsKeepConnectionAndUnselectedTranscriptionVersionsUnchanged() {
        var first = save(0, List.of(model("existing-text", 8000), transcriptionModel("existing-asr")));
        long connectionId = first.connection().id(), textId = first.models().getFirst().model().id();
        long transcriptionId = first.models().get(1).model().id();
        Instant original = Instant.parse("2025-01-01T00:00:00Z");
        jdbc.update("UPDATE model_connection SET updated_at='2025-01-01 00:00:00' WHERE id=?", connectionId);
        jdbc.update("UPDATE model_config SET updated_at='2025-01-01 00:00:00' WHERE connection_id=?", connectionId);
        String ciphertext = connections.find(connectionId).orElseThrow().secretCiphertext();
        clearInvocations(audit);

        var repeated = save(connectionId, List.of(model("existing-text", 16000)));
        assertEquals(0, repeated.createdCount());
        assertEquals(original, repeated.connection().updatedAt());
        assertEquals(original, models.find(textId).orElseThrow().updatedAt());
        assertEquals(original, models.find(transcriptionId).orElseThrow().updatedAt());

        // 即使把相同 Key 重新填入，凭据语义未变，也不能使未选 ASR 的成功缓存失效。
        var unrelated = transactions.execute(status -> service.importModels(admin, new ImportInput(
                new ConnectionInput(connectionId, " 测试服务 ", "https://service.example/v1/", "test-import-key", null),
                List.of(model("new-unrelated-text", 8000)), "增加文字模型")));
        assertEquals(1, unrelated.createdCount());
        assertEquals(original, unrelated.connection().updatedAt());
        assertEquals(original, connections.find(connectionId).orElseThrow().updatedAt());
        assertEquals(ciphertext, connections.find(connectionId).orElseThrow().secretCiphertext());
        assertEquals(original, models.find(textId).orElseThrow().updatedAt());
        assertEquals(original, models.find(transcriptionId).orElseThrow().updatedAt());
        verify(audit, never()).audit(anyLong(), eq("MODEL_CONNECTION_SAVE"), any(), any(), any(), any());
    }

    @Test void explicitKeyAndNameChangesStillRefreshBoundModelVersions() {
        var first = save(0, List.of(model("existing-text", 8000), transcriptionModel("existing-asr")));
        long connectionId = first.connection().id(), transcriptionId = first.models().get(1).model().id();
        Instant original = Instant.parse("2025-01-01T00:00:00Z");
        for (ConnectionInput changed : List.of(
                new ConnectionInput(connectionId, "测试服务", "https://service.example/v1", "rotated-test-key", null),
                new ConnectionInput(connectionId, "重命名服务", "https://service.example/v1", "", null))) {
            jdbc.update("UPDATE model_connection SET updated_at='2025-01-01 00:00:00' WHERE id=?", connectionId);
            jdbc.update("UPDATE model_config SET updated_at='2025-01-01 00:00:00' WHERE connection_id=?", connectionId);
            var imported = transactions.execute(status -> service.importModels(admin,
                    new ImportInput(changed, List.of(model("existing-text", 8000)), "更新服务配置")));
            assertNotEquals(original, imported.connection().updatedAt());
            assertNotEquals(original, models.find(transcriptionId).orElseThrow().updatedAt());
        }
        assertEquals("rotated-test-key", vault.decrypt(String.valueOf(connectionId), connections.find(connectionId).orElseThrow().secretCiphertext()));
        assertEquals("重命名服务", models.find(transcriptionId).orElseThrow().provider());
    }

    @Test void repeatedHostLegacyKeyKeepsConnectionAndUnselectedModelVersion() throws Exception {
        var first = save(0, List.of(model("existing-text", 8000), transcriptionModel("existing-asr")));
        long connectionId = first.connection().id(), transcriptionId = first.models().get(1).model().id();
        Instant original = Instant.parse("2025-01-01T00:00:00Z");
        Files.createDirectories(directory.resolve("secrets"));
        Files.writeString(directory.resolve("secrets/host.env"), "VIMIX_TEST_IMPORT_HOST_KEY=host-import-test-key\n");
        jdbc.update("UPDATE model_connection SET secret_ciphertext=NULL, api_key_env='VIMIX_TEST_IMPORT_HOST_KEY', updated_at='2025-01-01 00:00:00' WHERE id=?", connectionId);
        jdbc.update("UPDATE model_config SET updated_at='2025-01-01 00:00:00' WHERE connection_id=?", connectionId);
        var result = transactions.execute(status -> service.importModels(admin, new ImportInput(
                new ConnectionInput(connectionId, "测试服务", "https://service.example/v1", "host-import-test-key", null),
                List.of(model("new-text", 8000)), "新增模型")));
        assertTrue(result.connection().hasApiKey());
        assertEquals(original, result.connection().updatedAt());
        assertEquals(original, models.find(transcriptionId).orElseThrow().updatedAt());
        assertEquals("VIMIX_TEST_IMPORT_HOST_KEY", connections.find(connectionId).orElseThrow().apiKeyEnv());
        assertNull(connections.find(connectionId).orElseThrow().secretCiphertext());
    }

    private ImportResult save(long connectionId, List<ModelRow> selected) {
        var input = new ImportInput(new ConnectionInput(connectionId, "测试服务", "https://service.example/v1",
                connectionId == 0 ? "test-import-key" : "", null), selected, "导入勾选的模型");
        return transactions.execute(status -> service.importModels(admin, input));
    }

    private static ModelRow model(String id, int context) {
        return new ModelRow(999, null, id, "TEXT", "openai-completions", null, null, null, id, false, null,
                context, 1024, "text", null, false, null, false, true, true, null, 999L);
    }

    private static ModelRow transcriptionModel(String id) {
        return new ModelRow(0, null, id, "TRANSCRIPTION", "openai-transcription", null, null, null, id, false, null,
                null, null, "audio", 600, false, null, false, false, false, null, null);
    }
}
