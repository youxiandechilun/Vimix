package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.admin.mapper.AdminCatalogDeletionMapper;
import com.vimix.admin.service.AdminModelService;
import com.vimix.admin.service.AdminModelService.PriceInput;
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
import com.vimix.modelcfg.service.ModelCatalogImportService.ImportPrice;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionInput;
import java.io.Reader;
import java.math.BigDecimal;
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
        var connectionService = new ModelConnectionService(connections, vault, secrets, audit, Clock.systemUTC(), mock(AdminCatalogDeletionMapper.class));
        var adminModels = new AdminModelService(models, audit, Clock.systemUTC(), connectionService);
        service = new ModelCatalogImportService(connectionService, connections, session.getMapper(ModelCatalogImportMapper.class),
                models, adminModels, vault, secrets, Clock.systemUTC());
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

    @Test void selectedModelsAreSavedDisabledWithOneEncryptedConnectionAndNoInventedPrice() {
        ImportResult imported = save(0, List.of(model("provider/a", 8000), model("provider/b", 64000)));
        assertEquals(2, imported.createdCount()); assertEquals(2, imported.connection().modelCount());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM model_connection", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_price_version", Integer.class));
        var connection = connections.find(imported.connection().id()).orElseThrow();
        assertEquals("test-import-key", vault.decrypt(String.valueOf(connection.id()), connection.secretCiphertext()));
        assertFalse(JsonMapper.builder().build().writeValueAsString(imported).contains("test-import-key"));
        for (var view : imported.models()) {
            assertFalse(view.model().enabled()); assertFalse(view.model().isDefault()); assertFalse(view.model().isDev());
            assertEquals(connection.id(), view.model().connectionId()); assertTrue(view.prices().isEmpty());
        }
        assertEquals(8000, imported.models().getFirst().model().contextWindow());
        assertNotEquals(imported.models().getFirst().model().code(), imported.models().get(1).model().code());
    }

    @Test void repeatImportReusesIdentityAndOnlyEnablesSelectedModelsWithoutOverwritingCapabilities() {
        var first = save(0, List.of(model("provider/a", 8000), model("provider/b", 64000)),
                List.of(price("provider/a", "TEXT", "openai-completions", textPrice("0.5"))));
        long selected = first.models().getFirst().model().id(), unselected = first.models().get(1).model().id();
        jdbc.update("UPDATE model_config SET enabled=0 WHERE connection_id=?", first.connection().id());
        var second = save(first.connection().id(), List.of(enabled(model("provider/a", 128000), true)));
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

    @Test void importingModelsCannotChangeTheExistingSupplierCredentialsOrName() {
        var first = save(0, List.of(model("existing-text", 8000), transcriptionModel("existing-asr")));
        long connectionId = first.connection().id(), transcriptionId = first.models().get(1).model().id();
        Instant original = Instant.parse("2025-01-01T00:00:00Z");
        for (ConnectionInput changed : List.of(
                new ConnectionInput(connectionId, "测试服务", "https://service.example/v1", "rotated-test-key", null),
                new ConnectionInput(connectionId, "重命名服务", "https://service.example/v1", "", null))) {
            jdbc.update("UPDATE model_connection SET updated_at='2025-01-01 00:00:00' WHERE id=?", connectionId);
            jdbc.update("UPDATE model_config SET updated_at='2025-01-01 00:00:00' WHERE connection_id=?", connectionId);
            assertThrows(BusinessException.class, () -> transactions.execute(status -> service.importModels(admin,
                    new ImportInput(changed, List.of(model("existing-text", 8000)), "更新服务配置"))));
            assertEquals(original, connections.find(connectionId).orElseThrow().updatedAt());
            assertEquals(original, models.find(transcriptionId).orElseThrow().updatedAt());
        }
        assertEquals("test-import-key", vault.decrypt(String.valueOf(connectionId), connections.find(connectionId).orElseThrow().secretCiphertext()));
        assertEquals("测试服务", models.find(transcriptionId).orElseThrow().provider());
        var idOnly = transactions.execute(status -> service.importModels(admin, new ImportInput(
                new ConnectionInput(connectionId, null, null, null, null), List.of(model("id-only-added", 16000)), "新增模型")));
        assertEquals(1, idOnly.createdCount());
        assertEquals(original, idOnly.connection().updatedAt());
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

    @Test void twoYuanAiModelsShareAKeyAndKeepIndependentPricesAndEnabledStates() {
        ModelRow first = videoModel("grok-imagine-video-1.5-6s", true);
        ModelRow second = videoModel("grok-imagine-video-6s", false);
        var imported = save(0, List.of(first, second), List.of(
                price(first.modelId(), "VIDEO", "yuanai-video", mediaPrice("2.5")),
                price(second.modelId(), "VIDEO", "yuanai-video", mediaPrice("4.25"))));
        assertEquals(2, imported.createdCount()); assertEquals(1, imported.enabledCount());
        long connectionId = imported.connection().id(), firstId = imported.models().getFirst().model().id();
        long secondId = imported.models().get(1).model().id();
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM model_connection", Integer.class));
        assertTrue(models.find(firstId).orElseThrow().enabled());
        assertFalse(models.find(secondId).orElseThrow().enabled());
        assertEquals(2_500_000L, models.prices(firstId).getFirst().unitPriceMicro());
        assertEquals(4_250_000L, models.prices(secondId).getFirst().unitPriceMicro());
        var enabledSecond = save(connectionId, List.of(enabled(second, true)));
        assertEquals(1, enabledSecond.enabledCount()); assertEquals(1, enabledSecond.existingCount());
        assertTrue(models.find(firstId).orElseThrow().enabled());
        assertTrue(models.find(secondId).orElseThrow().enabled());
        save(connectionId, List.of(enabled(first, false)));
        assertFalse(models.find(firstId).orElseThrow().enabled());
        assertTrue(models.find(secondId).orElseThrow().enabled());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM model_price_version", Integer.class));
    }

    @Test void enablingWithoutPriceIsRejectedAndRollsBackNewConnection() {
        var failure = assertThrows(BusinessException.class,
                () -> save(0, List.of(enabled(model("unpriced", 8000), true))));
        assertTrue(failure.getMessage().contains("价格"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_connection", Integer.class));
    }

    @Test void missingPriceInALaterRowRollsBackEarlierPriceAndEnableChanges() {
        var original = save(0, List.of(model("existing", 8000)),
                List.of(price("existing", "TEXT", "openai-completions", textPrice("0.1"))));
        long connectionId = original.connection().id(), modelId = original.models().getFirst().model().id();
        assertThrows(BusinessException.class, () -> save(connectionId,
                List.of(enabled(model("existing", 8000), true), videoModel("unpriced-new", true)),
                List.of(price("existing", "TEXT", "openai-completions", textPrice("0.2")))));
        assertFalse(models.find(modelId).orElseThrow().enabled());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
        assertEquals(1, models.prices(modelId).size());
        assertEquals(0, new BigDecimal("0.1").compareTo(models.prices(modelId).getFirst().rateUncachedInput()));
    }

    @Test void repeatImportIsPriceIdempotentWithoutEvidenceAndChangedPricePublishesOneVersion() {
        var selected = List.of(enabled(model("priced-text", 8000), true));
        var first = save(0, selected,
                List.of(price("priced-text", "TEXT", "openai-completions", textPrice("0.5"))));
        long connectionId = first.connection().id(), modelId = first.models().getFirst().model().id();
        var repeated = save(connectionId, selected,
                List.of(price("priced-text", "TEXT", "openai-completions", textPrice("0.5000"))));
        assertEquals(0, repeated.createdCount()); assertEquals(0, repeated.enabledCount());
        assertEquals(1, models.prices(modelId).size());
        save(connectionId, selected);
        assertEquals(1, models.prices(modelId).size());
        jdbc.update("UPDATE model_price_version SET cost_evidence='历史成本记录' WHERE model_config_id=?", modelId);
        save(connectionId, selected,
                List.of(price("priced-text", "TEXT", "openai-completions", textPrice("0.5"))));
        assertEquals(1, models.prices(modelId).size(), "历史依据不参与新价格比较");
        assertEquals("历史成本记录", models.prices(modelId).getFirst().costEvidence());
        save(connectionId, selected,
                List.of(price("priced-text", "TEXT", "openai-completions", textPrice("0.7"))));
        assertEquals(2, models.prices(modelId).size());
        assertNull(models.prices(modelId).getFirst().costEvidence());
    }

    @Test void duplicateUnselectedAndMismatchedPriceIdentitiesAreRejectedAtomically() {
        var selected = List.of(videoModel("selected", false), videoModel("other", false));
        ImportPrice valid = price("selected", "VIDEO", "yuanai-video", mediaPrice("1"));
        for (var prices : List.of(List.of(valid, valid),
                List.of(price("unselected", "VIDEO", "yuanai-video", mediaPrice("1"))),
                List.of(price("selected", "IMAGE", "yuanai-video", mediaPrice("1"))),
                List.of(price("selected", "VIDEO", "openai-video", mediaPrice("1"))))) {
            assertThrows(BusinessException.class, () -> save(0, selected, prices));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_connection", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
        }
    }

    @Test void invalidPricesAreRejectedBeforeAnyModelOrPriceIsSaved() {
        var selected = List.of(videoModel("selected", false));
        for (String value : List.of("0", "-1", "0.0000001", "9223372036855")) {
            assertThrows(BusinessException.class, () -> save(0, selected,
                    List.of(price("selected", "VIDEO", "yuanai-video", mediaPrice(value)))));
        }
        assertThrows(BusinessException.class, () -> save(0, List.of(model("text", 8000)),
                List.of(price("text", "TEXT", "openai-completions", textPrice("-0.1")))));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_connection", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_price_version", Integer.class));
    }

    @Test void realHttpDeserializesTwoIndependentYuanAiPricesAndEnabledStates() throws Exception {
        var selected = List.of(videoModel("grok-imagine-video-1.5-6s", true), videoModel("grok-imagine-video-6s", false));
        String body = httpBody(selected, List.of(
                price(selected.getFirst().modelId(), "VIDEO", "yuanai-video", mediaPrice("2.5")),
                price(selected.get(1).modelId(), "VIDEO", "yuanai-video", mediaPrice("4.25"))));
        try (var server = ModelCatalogImportHttpServer.start(directory.resolve("http-prices"), service, transactions)) {
            var response = server.post(body, "models-admin");
            assertEquals(200, response.statusCode(), response.body());
            var data = JsonMapper.builder().build().readTree(response.body()).get("data");
            assertEquals(2, data.get("createdCount").asInt());
            assertEquals(1, data.get("enabledCount").asInt());
            assertFalse(response.body().contains("http-test-key"));
        }
        var actual = models.list("VIDEO", false);
        assertEquals(2, actual.size()); assertTrue(actual.getFirst().enabled()); assertFalse(actual.get(1).enabled());
        assertEquals(actual.getFirst().connectionId(), actual.get(1).connectionId());
        assertEquals(2_500_000L, models.prices(actual.getFirst().id()).getFirst().unitPriceMicro());
        assertEquals(4_250_000L, models.prices(actual.get(1).id()).getFirst().unitPriceMicro());
    }

    @Test void realHttpRollsBackEarlierRowsWhenLaterEnabledModelHasNoPrice() throws Exception {
        String body = httpBody(List.of(videoModel("priced-first", true), videoModel("unpriced-second", true)),
                List.of(price("priced-first", "VIDEO", "yuanai-video", mediaPrice("2.5"))));
        try (var server = ModelCatalogImportHttpServer.start(directory.resolve("http-rollback"), service, transactions)) {
            var response = server.post(body, "models-admin");
            assertEquals(400, response.statusCode(), response.body());
            assertTrue(response.body().contains("价格"));
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_connection", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_price_version", Integer.class));
    }

    @Test void realHttpRejectsMissingAuthenticationAndMissingModelPermissionWithoutWrites() throws Exception {
        String body = httpBody(List.of(videoModel("unauthorized", false)), List.of());
        try (var server = ModelCatalogImportHttpServer.start(directory.resolve("http-auth"), service, transactions)) {
            assertEquals(401, server.post(body, null).statusCode());
            assertEquals(403, server.post(body, "read-only-admin").statusCode());
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_connection", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
    }

    @Test void createOnlyHttpConflictPreservesExistingModelAndRollsBackEarlierNewRows() throws Exception {
        var first = save(0, List.of(enabled(model("existing", 8000), true)),
                List.of(price("existing", "TEXT", "openai-completions", textPrice("0.5"))));
        long connectionId = first.connection().id(), modelId = first.models().getFirst().model().id();
        var before = models.find(modelId).orElseThrow();
        var pricesBefore = models.prices(modelId);
        var input = new ImportInput(new ConnectionInput(connectionId, null, null, null, null),
                List.of(model("new-before-conflict", 16000), model("existing", 128000)), "配置新模型",
                List.of(price("existing", "TEXT", "openai-completions", textPrice("9"))), true);
        try (var server = ModelCatalogImportHttpServer.start(directory.resolve("http-create-only"), service, transactions)) {
            var response = server.post(JsonMapper.builder().build().writeValueAsString(input), "models-admin");
            assertEquals(409, response.statusCode(), response.body());
            assertTrue(response.body().contains("该模型已添加"));
        }
        assertEquals(before, models.find(modelId).orElseThrow());
        assertEquals(pricesBefore, models.prices(modelId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
    }

    @Test void concurrentCreateOnlyRequestsSaveOneModelAndRejectTheOtherWithoutUpdates() throws Exception {
        long connectionId = save(0, List.of(model("initial", 8000))).connection().id();
        CountDownLatch start = new CountDownLatch(1);
        var input = new ImportInput(new ConnectionInput(connectionId, null, null, null, null),
                List.of(model("new-single", 16000)), "配置新模型", List.of(), true);
        var attempt = (java.util.concurrent.Callable<Boolean>) () -> {
            start.await();
            try { transactions.execute(status -> service.importModels(admin, input)); return true; }
            catch (BusinessException error) {
                assertEquals(com.vimix.common.web.ErrorCode.CONFLICT, error.code());
                return false;
            }
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(attempt); var two = pool.submit(attempt);
            start.countDown();
            assertNotEquals(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS));
        }
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
        assertFalse(models.list("TEXT", false).stream().filter(row -> row.modelId().equals("new-single"))
                .findFirst().orElseThrow().enabled());
    }

    private String httpBody(List<ModelRow> selected, List<ImportPrice> prices) {
        return JsonMapper.builder().build().writeValueAsString(new ImportInput(
                new ConnectionInput(0, "HTTP测试服务", "https://service.example/v1", "http-test-key", null),
                selected, "HTTP导入测试", prices));
    }

    @Test void localSpeechCanBeImportedEnabledAtZeroButRemoteFreeImportRollsBack() {
        var speech = new ModelRow(0, null, "本机中文口播", "SPEECH", "openai-speech", null, null, null, "local-tts",
                false, null, null, null, "text", null, false, null, true, false, false, null, null);
        var pricing = List.of(price("local-tts", "SPEECH", "openai-speech", mediaPrice("0")));
        var local = new ImportInput(new ConnectionInput(0, "本机配音", "http://127.0.0.1:18999/v1", "fixture-local-key", null),
                List.of(speech), "接入本机免费配音", pricing);
        var result = transactions.execute(status -> service.importModels(admin, local));
        var stored = result.models().getFirst();
        assertTrue(stored.model().enabled()); assertEquals(0, stored.prices().getFirst().unitPriceMicro());
        assertEquals("http://127.0.0.1:18999/v1", stored.model().baseUrl());
        var remote = new ImportInput(new ConnectionInput(0, "云配音", "https://paid.example/v1", "fixture-remote-key", null),
                List.of(speech), "不能零价云配音", pricing);
        assertThrows(BusinessException.class, () -> transactions.execute(status -> service.importModels(admin, remote)));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM model_connection", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM model_config", Integer.class));
    }

    @Test void publishedPriceIsImmediatelyEffectiveEvenWhenDatabaseRoundsSubMillisecondTimestamps() {
        var imported = save(0, List.of(videoModel("price-precision-video", false)));
        long modelId = imported.models().getFirst().model().id();
        Instant publishedAt = Instant.parse("2026-10-26T10:00:00.123600Z");
        var fixedClock = Clock.fixed(publishedAt, java.time.ZoneOffset.UTC);
        var boundConnections = mock(ModelConnectionService.class);
        when(boundConnections.bind(any(ModelRow.class))).thenAnswer(invocation -> invocation.getArgument(0));
        var modelService = new AdminModelService(models, audit, fixedClock, boundConnections);
        transactions.execute(status -> {
            modelService.addPrice(admin, modelId, mediaPrice("2.5"));
            var effective = models.currentPrice(modelId, publishedAt);
            assertTrue(effective.isPresent(), "新价格应在发布时间立即生效，不能被 DATETIME(3) 舍入到未来");
            assertEquals(2_500_000L, effective.orElseThrow().unitPriceMicro());
            return null;
        });
    }

    private ImportResult save(long connectionId, List<ModelRow> selected) {
        return save(connectionId, selected, List.of());
    }

    private ImportResult save(long connectionId, List<ModelRow> selected, List<ImportPrice> prices) {
        var input = new ImportInput(new ConnectionInput(connectionId, "测试服务", "https://service.example/v1",
                connectionId == 0 ? "test-import-key" : "", null), selected, "导入勾选的模型", prices);
        return transactions.execute(status -> service.importModels(admin, input));
    }

    private static ImportPrice price(String id, String kind, String protocol, PriceInput input) {
        return new ImportPrice(id, kind, protocol, input);
    }

    private static PriceInput mediaPrice(String points) {
        return new PriceInput(null, null, null, null, null, new BigDecimal(points), "发布价格");
    }

    private static PriceInput textPrice(String input) {
        return new PriceInput(new BigDecimal(input), new BigDecimal("0.2"), BigDecimal.ZERO, BigDecimal.ZERO,
                null, null, "发布文字价格");
    }

    private static ModelRow enabled(ModelRow row, boolean enabled) {
        return new ModelRow(row.id(), row.code(), row.displayName(), row.kind(), row.protocol(), row.provider(),
                row.baseUrl(), row.apiKeyEnv(), row.modelId(), row.acceptsImages(), row.reasoningEfforts(),
                row.contextWindow(), row.maxOutputTokens(), row.inputTypes(), row.maxDurationSeconds(), row.supportsCancel(),
                row.usageMappingVersion(), enabled, row.isDefault(), row.isDev(), row.updatedAt(), row.connectionId());
    }

    private static ModelRow videoModel(String id, boolean enabled) {
        return new ModelRow(0, null, id, "VIDEO", "yuanai-video", null, null, null, id, false, null,
                null, null, "text,image", 6, false, null, enabled, false, false, null, null);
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
