package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.mapper.AdminCatalogDeletionMapper;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.admin.service.AdminModelService;
import com.vimix.admin.service.AdminModelService.PriceInput;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.modelcfg.mapper.ModelCatalogImportMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionInput;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionView;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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

/** 真正的供应商、模型、运行保护与 HTTP 契约，仅操作随机私有 MySQL 库。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_MODEL_IMPORT_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ModelProviderMysqlTest {
    private final String database = "vimix_provider_test_" + UUID.randomUUID().toString().replace("-", "");
    private final AdminPrincipal admin = new AdminPrincipal(1, "测试管理员", Set.of("models"));
    private final JsonMapper json = JsonMapper.builder().build();
    @TempDir static Path directory;
    private UnpooledDataSource control;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private ModelConnectionMapper connections;
    private ModelMapper models;
    private ModelConnectionService providers;
    private AdminModelService modelService;
    private ModelCatalogImportService imports;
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
            for (String script : new String[] { "schema/001_account_billing.sql", "schema/002_content_workbench.sql", "upgrade/024_audio_timeline_speech.sql", "upgrade/023_unified_creative_state.sql",
                    "upgrade/011_model_connections.sql", "upgrade/012_sdk_billing.sql",
                    "upgrade/013_model_catalog_deletion.sql", "upgrade/014_audio_transcription.sql" }) {
                try (Reader reader = Files.newBufferedReader(root.resolve(script))) { runner.runScript(reader); }
            }
        }
        Configuration config = new Configuration(new Environment("provider-private-test", new SpringManagedTransactionFactory(), source));
        config.setMapUnderscoreToCamelCase(true); config.setArgNameBasedConstructorAutoMapping(true);
        config.addMapper(ModelMapper.class); config.addMapper(ModelConnectionMapper.class);
        config.addMapper(ModelCatalogImportMapper.class); config.addMapper(AdminCatalogDeletionMapper.class);
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        models = session.getMapper(ModelMapper.class); connections = session.getMapper(ModelConnectionMapper.class);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var properties = new VimixProperties("local", directory.toString(), 24, 24, "t", "k", "p", "http://h", "http://s", "http://b", null, 0);
        vault = new ModelSecretVault(properties); audit = mock(AdminAuthService.class);
        var secrets = new SecretResolver(properties);
        providers = new ModelConnectionService(connections, vault, secrets, audit, Clock.systemUTC(), session.getMapper(AdminCatalogDeletionMapper.class));
        modelService = new AdminModelService(models, audit, Clock.systemUTC(), providers);
        imports = new ModelCatalogImportService(providers, connections, session.getMapper(ModelCatalogImportMapper.class),
                models, modelService, vault, secrets, Clock.systemUTC());
    }

    @BeforeEach void resetRows() {
        for (String table : List.of("media_delivery_unit", "task_authorization", "task_step", "business_task",
                "billing_authorization", "model_price_version", "model_config", "model_connection", "user_account")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("INSERT INTO user_account(id,nickname,created_at,updated_at) VALUES(1,'隔离用户',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        reset(audit);
    }

    @AfterAll void cleanup() throws Exception {
        if (control != null && database.matches("vimix_provider_test_[a-f0-9]{32}")) {
            try (Connection connection = control.getConnection(); Statement sql = connection.createStatement()) {
                sql.execute("DROP DATABASE IF EXISTS " + database);
            }
        }
    }

    @Test void supplierCanExistBeforeModelsAndItsListNeverReturnsCredentials() {
        var provider = supplier("空供应商");
        assertEquals(0, provider.modelCount()); assertTrue(provider.hasApiKey());
        String response = json.writeValueAsString(providers.list(admin));
        assertFalse(response.contains("fixture-provider-key")); assertFalse(response.contains("secretCiphertext"));
        assertEquals("fixture-provider-key", storedKey(provider.id()));
        tx.executeWithoutResult(s -> providers.delete(admin, provider.id(), "删除空供应商"));
        assertTrue(connections.find(provider.id()).isEmpty());
    }

    @Test void realHttpPublishesFourKindsWithoutCostEvidenceAndPreservesHistoricalEvidence() throws Exception {
        var provider = supplier("价格配置供应商");
        try (var server = ModelCatalogImportHttpServer.start(directory.resolve("http-price-no-evidence"),
                imports, providers, modelService, tx)) {
            for (String kind : List.of("TEXT", "IMAGE", "VIDEO", "TRANSCRIPTION")) {
                var model = add(provider.id(), kind, "price-" + kind.toLowerCase());
                tx.executeWithoutResult(s -> modelService.addPrice(admin, model.id(), price(kind)));
                jdbc.update("UPDATE model_price_version SET cost_evidence='历史依据' WHERE model_config_id=?", model.id());
                String body = json.writeValueAsString(price(kind));
                assertFalse(body.contains("costEvidence"));
                var response = server.send("POST", "/api/admin/models/" + model.id() + "/prices", body, "models-admin");
                assertEquals(200, response.statusCode(), response.body());
                var actual = models.prices(model.id());
                assertEquals(2, actual.size());
                assertNull(actual.getFirst().costEvidence());
                assertEquals("历史依据", actual.get(1).costEvidence());
                assertTrue(json.readTree(response.body()).get("data").get("prices").get(0).get("costEvidence").isNull());
            }
        }
    }

    @Test void fourKindsShareOneSupplierAndKeepIndependentProtocolsPricesAndSwitches() {
        var provider = supplier("四类供应商");
        var text = add(provider.id(), "TEXT", "text-one");
        var image = add(provider.id(), "IMAGE", "image-one");
        var video = add(provider.id(), "VIDEO", "video-one");
        var speech = add(provider.id(), "TRANSCRIPTION", "speech-one");
        for (var model : List.of(text, image, video, speech)) {
            tx.executeWithoutResult(s -> modelService.addPrice(admin, model.id(), price(model.kind())));
        }
        tx.executeWithoutResult(s -> modelService.setEnabled(admin, image.id(), true, "启用图片"));
        tx.executeWithoutResult(s -> modelService.setEnabled(admin, speech.id(), true, "启用转写"));
        tx.executeWithoutResult(s -> modelService.save(admin, copy(text, provider.id(), "TEXT", false,
                "anthropic-messages", "独立文本配置"), "修改单个模型"));
        assertEquals(4, providers.list(admin).getFirst().modelCount());
        assertEquals("anthropic-messages", models.find(text.id()).orElseThrow().protocol());
        assertEquals("openai-image", models.find(image.id()).orElseThrow().protocol());
        assertEquals("yuanai-video", models.find(video.id()).orElseThrow().protocol());
        assertEquals("openai-transcription", models.find(speech.id()).orElseThrow().protocol());
        assertFalse(models.find(text.id()).orElseThrow().enabled()); assertTrue(models.find(image.id()).orElseThrow().enabled());
        assertFalse(models.find(video.id()).orElseThrow().enabled()); assertTrue(models.find(speech.id()).orElseThrow().enabled());
        assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM model_price_version", Integer.class));
        assertThrows(BusinessException.class, () -> tx.executeWithoutResult(s -> providers.delete(admin, provider.id(), "仍有关联")));
    }

    @Test void singleModelCannotChangeSupplierKindDevelopmentStateOrInlineCredentials() {
        var first = supplier("第一供应商"); var second = supplier("第二供应商");
        var model = add(first.id(), "IMAGE", "owned-model");
        for (ModelRow invalid : List.of(copy(model, second.id(), "IMAGE", false, "openai-image", "换所属"),
                copy(model, first.id(), "VIDEO", false, "openai-video", "换类型"),
                copy(model, first.id(), "IMAGE", true, "dev-image", "换开发状态"))) {
            assertThrows(BusinessException.class, () -> tx.executeWithoutResult(s -> modelService.save(admin, invalid, "禁止越权编辑")));
        }
        assertThrows(BusinessException.class, () -> tx.executeWithoutResult(s -> modelService.save(admin, model, "改密钥",
                new ConnectionInput(first.id(), "偷偷改名", first.baseUrl(), "different-key", null))));
        assertEquals(first.id(), models.find(model.id()).orElseThrow().connectionId());
        assertEquals("IMAGE", models.find(model.id()).orElseThrow().kind()); assertFalse(models.find(model.id()).orElseThrow().isDev());
        assertEquals("第一供应商", connections.find(first.id()).orElseThrow().displayName());
        assertEquals("fixture-provider-key", storedKey(first.id()));
    }

    @Test void supplierChangesRefreshOnlyItsModelsWithoutChangingModelConfiguration() {
        var first = supplier("第一供应商"); var second = supplier("第二供应商");
        var text = add(first.id(), "TEXT", "first-text"); var video = add(first.id(), "VIDEO", "first-video");
        var other = add(second.id(), "IMAGE", "other-image");
        tx.executeWithoutResult(s -> modelService.addPrice(admin, text.id(), price("TEXT")));
        tx.executeWithoutResult(s -> modelService.setEnabled(admin, text.id(), true, "启用文本"));
        var previousOther = models.find(other.id()).orElseThrow();
        tx.executeWithoutResult(s -> providers.save(admin,
                new ConnectionInput(first.id(), "新供应商名", "https://changed.example/v1", "changed-fixture-key", "更新供应商")));
        assertEquals("changed-fixture-key", storedKey(first.id()));
        for (var original : List.of(text, video)) {
            var now = models.find(original.id()).orElseThrow();
            assertEquals("新供应商名", now.provider()); assertEquals("https://changed.example/v1", now.baseUrl());
            assertEquals(original.protocol(), now.protocol()); assertEquals(original.modelId(), now.modelId());
            assertEquals(original.contextWindow(), now.contextWindow()); assertEquals(original.maxDurationSeconds(), now.maxDurationSeconds());
        }
        assertTrue(models.find(text.id()).orElseThrow().enabled()); assertFalse(models.find(video.id()).orElseThrow().enabled());
        assertEquals(1, models.prices(text.id()).size()); assertEquals(previousOther, models.find(other.id()).orElseThrow());
        assertEquals("fixture-provider-key", storedKey(second.id()));
    }

    @Test void activeAuthorizationBlocksRealCredentialChangesButAllowsSameKeyAndNameOnly() {
        var provider = supplier("活动供应商"); var model = add(provider.id(), "VIDEO", "active-video");
        authorization(model.id(), "RESERVED", "active");
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class, () -> tx.executeWithoutResult(s ->
                providers.save(admin, new ConnectionInput(provider.id(), provider.displayName(), provider.baseUrl(), "rotated-key", "换Key")))).code());
        assertThrows(BusinessException.class, () -> tx.executeWithoutResult(s -> providers.save(admin,
                new ConnectionInput(provider.id(), provider.displayName(), "https://new.example/v1", "explicit-new-key", "换URL"))));
        var original = connections.find(provider.id()).orElseThrow();
        tx.executeWithoutResult(s -> providers.save(admin,
                new ConnectionInput(provider.id(), provider.displayName(), provider.baseUrl(), "fixture-provider-key", "相同Key")));
        assertEquals(original, connections.find(provider.id()).orElseThrow());
        tx.executeWithoutResult(s -> providers.save(admin,
                new ConnectionInput(provider.id(), "只改名称", provider.baseUrl(), "", "改名")));
        assertEquals("只改名称", models.find(model.id()).orElseThrow().provider());
        assertEquals("fixture-provider-key", storedKey(provider.id()));
    }

    @Test void unknownMediaBlocksSupplierMutationUntilSettledHistoryAllowsIt() {
        var provider = supplier("待核供应商"); var model = add(provider.id(), "VIDEO", "unknown-video");
        long authorization = authorization(model.id(), "RECONCILING", "unknown");
        long step = unknownTask(model.id(), authorization, "original-task");
        jdbc.update("INSERT INTO media_delivery_unit(authorization_id,unit_key,task_step_id,model_code,unit_price_micro,status,created_at,updated_at)"
                + " VALUES(?,?,?,?,1000000,'UNKNOWN',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))", authorization, "unknown-unit", step, model.code());
        var error = assertThrows(BusinessException.class, () -> tx.executeWithoutResult(s -> providers.save(admin,
                new ConnectionInput(provider.id(), provider.displayName(), provider.baseUrl(), "rotated-key", "换Key"))));
        assertTrue(error.getMessage().contains("原任务号"));
        assertFalse(error.getMessage().contains("正在执行"));
        jdbc.update("UPDATE media_delivery_unit SET status='DELIVERED' WHERE authorization_id=?", authorization);
        jdbc.update("UPDATE billing_authorization SET status='SETTLED' WHERE id=?", authorization);
        tx.executeWithoutResult(s -> providers.save(admin,
                new ConnectionInput(provider.id(), provider.displayName(), provider.baseUrl(), "rotated-key", "结算后改Key")));
        assertEquals("rotated-key", storedKey(provider.id()));
    }

    @Test void transcriptionAwaitingReconciliationNeedsNoOldProviderCredential() {
        var provider = supplier("转写待核供应商"); var model = add(provider.id(), "TRANSCRIPTION", "unknown-transcription");
        long authorization = authorization(model.id(), "RECONCILING", "transcription-awaiting");
        tx.executeWithoutResult(s -> providers.save(admin,
                new ConnectionInput(provider.id(), provider.displayName(), provider.baseUrl(), "rotated-key", "更换Key")));
        assertEquals("rotated-key", storedKey(provider.id()));
        assertEquals("RECONCILING", jdbc.queryForObject("SELECT status FROM billing_authorization WHERE id=?", String.class, authorization));
    }

    @Test void unknownMediaWithNoOriginalTaskIdAllowsCredentialCorrectionAndRetainsPendingBilling() {
        var provider = supplier("历史待核供应商"); var model = add(provider.id(), "VIDEO", "unknown-no-id-video");
        long authorization = authorization(model.id(), "RECONCILING", "unknown-no-id");
        long step = unknownTask(model.id(), authorization, null);
        jdbc.update("INSERT INTO media_delivery_unit(authorization_id,unit_key,task_step_id,model_code,unit_price_micro,status,created_at,updated_at)"
                + " VALUES(?,?,?,?,1000000,'UNKNOWN',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))", authorization, "no-id-unit", step, model.code());
        tx.executeWithoutResult(s -> providers.save(admin,
                new ConnectionInput(provider.id(), provider.displayName(), provider.baseUrl(), "corrected-key", "修正凭据")));
        assertEquals("corrected-key", storedKey(provider.id()));
        assertEquals("RECONCILING", jdbc.queryForObject("SELECT status FROM billing_authorization WHERE id=?", String.class, authorization));
        assertEquals("UNKNOWN", jdbc.queryForObject("SELECT status FROM media_delivery_unit WHERE authorization_id=?", String.class, authorization));
        assertEquals("UNKNOWN", jdbc.queryForObject("SELECT status FROM task_step WHERE id=?", String.class, step));
    }

    @Test void agentTimeoutProtectsCredentialsWithoutClaimingTheOriginalUnitIsStillRunning() {
        var provider = supplier("单元待核供应商"); var model = add(provider.id(), "TEXT", "stale-text");
        long authorization = authorization(model.id(), "RECONCILING", "stale-agent");
        jdbc.update("INSERT INTO business_task(user_id,task_type,status,error_code,idempotency_key,model_config_id,authorization_id,created_at,updated_at)"
                + " VALUES(1,'ANALYSIS','UNKNOWN','UNIT_STALE','stale-agent-task',?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))", model.id(), authorization);
        var error = assertThrows(BusinessException.class, () -> tx.executeWithoutResult(s -> providers.save(admin,
                new ConnectionInput(provider.id(), provider.displayName(), provider.baseUrl(), "rotated-key", "更换Key"))));
        assertTrue(error.getMessage().contains("原 Agent 单元超时后尚未确认结束"));
        assertEquals("fixture-provider-key", storedKey(provider.id()));
    }

    @Test void auditFailureRollsBackSupplierAndAllMirroredModelFields() {
        var provider = supplier("回滚供应商"); var model = add(provider.id(), "IMAGE", "rollback-image");
        var before = connections.find(provider.id()).orElseThrow();
        doThrow(new IllegalStateException("fixture-audit-failure")).when(audit).audit(anyLong(), eq("MODEL_CONNECTION_SAVE"), any(), any(), any(), any());
        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(s -> providers.save(admin,
                new ConnectionInput(provider.id(), "不应保存", "https://new.example/v1", "rotated-key", "验证事务"))));
        assertEquals(before, connections.find(provider.id()).orElseThrow()); assertEquals(model, models.find(model.id()).orElseThrow());
    }

    @Test void supplierMutationWaitsForModelAuthorizationLockAndThenSeesCommittedWork() throws Exception {
        var provider = supplier("并发供应商"); var model = add(provider.id(), "VIDEO", "concurrent-video");
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1); var updating = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var claim = pool.submit(() -> tx.executeWithoutResult(s -> {
                models.lock(model.id()).orElseThrow(); locked.countDown();
                try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
                authorization(model.id(), "RESERVED", "concurrent");
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var update = pool.submit(() -> { updating.countDown(); return assertThrows(BusinessException.class,
                    () -> tx.executeWithoutResult(s -> providers.save(admin,
                            new ConnectionInput(provider.id(), provider.displayName(), provider.baseUrl(), "rotated-key", "并发换Key")))); });
            try {
                assertTrue(updating.await(5, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> update.get(200, TimeUnit.MILLISECONDS));
            } finally { release.countDown(); }
            claim.get(10, TimeUnit.SECONDS); assertEquals(ErrorCode.CONFLICT, update.get(10, TimeUnit.SECONDS).code());
        }
        assertEquals("fixture-provider-key", storedKey(provider.id()));
    }

    @Test void realHttpCreatesListsAndEditsOneSupplierThenImportsByIdWithoutLeakingKeys() throws Exception {
        try (var server = ModelCatalogImportHttpServer.start(directory.resolve("provider-http"), imports, providers, modelService, tx)) {
            var created = server.send("POST", "/api/admin/model-connections", json.writeValueAsString(
                    new ConnectionInput(0, "HTTP供应商", "https://fixture.example/v1", "fixture-provider-key", "创建供应商")), "models-admin");
            assertEquals(200, created.statusCode()); assertFalse(created.body().contains("fixture-provider-key"));
            long id = json.readTree(created.body()).path("data").path("id").asLong(); assertTrue(id > 0);
            var imported = server.post(json.writeValueAsString(new ModelCatalogImportService.ImportInput(
                    new ConnectionInput(id, null, null, null, null), List.of(draft(id, "TEXT", "http-text"), draft(id, "IMAGE", "http-image")), "导入两种模型")), "models-admin");
            assertEquals(200, imported.statusCode()); assertEquals(2, connections.modelCount(id));
            var listed = server.send("GET", "/api/admin/model-connections", null, "models-admin");
            assertEquals(200, listed.statusCode()); assertFalse(listed.body().contains("secretCiphertext"));
            var renamed = server.send("POST", "/api/admin/model-connections", json.writeValueAsString(
                    new ConnectionInput(id, "HTTP改名", "https://fixture.example/v1", "", "修改名称")), "models-admin");
            assertEquals(200, renamed.statusCode());
            assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM model_config WHERE provider='HTTP改名'", Integer.class));
        }
    }

    @Test void realHttpRejectsInlineSupplierReassignmentAndMissingPermissionsWithoutWrites() throws Exception {
        var first = supplier("HTTP原供应商"); var second = supplier("HTTP另一供应商"); var model = add(first.id(), "IMAGE", "http-owned");
        try (var server = ModelCatalogImportHttpServer.start(directory.resolve("provider-http-errors"), imports, providers, modelService, tx)) {
            String providerBody = json.writeValueAsString(new ConnectionInput(first.id(), "越权更新", first.baseUrl(), "changed-key", "修改"));
            assertEquals(401, server.send("POST", "/api/admin/model-connections", providerBody, null).statusCode());
            assertEquals(403, server.send("POST", "/api/admin/model-connections", providerBody, "read-only-admin").statusCode());
            String body = "{\"model\":" + json.writeValueAsString(copy(model, second.id(), "IMAGE", false, "openai-image", "转移")) + ",\"reason\":\"转移模型\"}";
            assertEquals(400, server.send("POST", "/api/admin/models", body, "models-admin").statusCode());
            body = "{\"model\":" + json.writeValueAsString(model) + ",\"reason\":\"内联更新\",\"connection\":" + providerBody + "}";
            assertEquals(400, server.send("POST", "/api/admin/models", body, "models-admin").statusCode());
            assertEquals(400, server.send("POST", "/api/admin/model-connections", json.writeValueAsString(
                    new ConnectionInput(first.id(), first.displayName(), "https://other.example/v1", "", "换地址")), "models-admin").statusCode());
            assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM model_connection", Integer.class));
            assertEquals(model, models.find(model.id()).orElseThrow()); assertEquals("fixture-provider-key", storedKey(first.id()));
        }
    }

    private ConnectionView supplier(String name) {
        return tx.execute(s -> providers.save(admin, new ConnectionInput(0, name, "https://fixture.example/v1", "fixture-provider-key", "新增测试供应商")));
    }

    private String storedKey(long id) { return vault.decrypt(String.valueOf(id), connections.find(id).orElseThrow().secretCiphertext()); }

    private ModelRow add(long supplier, String kind, String code) {
        return tx.execute(s -> modelService.save(admin, draft(supplier, kind, code), "添加供应商模型").model());
    }

    private static ModelRow draft(long supplier, String kind, String code) {
        String protocol = switch (kind) { case "TEXT" -> "openai-completions"; case "IMAGE" -> "openai-image";
            case "VIDEO" -> "yuanai-video"; default -> "openai-transcription"; };
        Integer maxDuration = switch (kind) { case "VIDEO" -> Integer.valueOf(6);
            case "TRANSCRIPTION" -> Integer.valueOf(600); default -> null; };
        return new ModelRow(0, code, code, kind, protocol, null, null, null, code, false, null,
                "TEXT".equals(kind) ? 32000 : null, "TEXT".equals(kind) ? 4096 : null,
                "TRANSCRIPTION".equals(kind) ? "audio" : "text,image", maxDuration,
                false, null, false, false, false, null, supplier);
    }

    private static ModelRow copy(ModelRow m, Long supplier, String kind, boolean dev, String protocol, String name) {
        return new ModelRow(m.id(), m.code(), name, kind, protocol, m.provider(), m.baseUrl(), m.apiKeyEnv(), m.modelId(),
                m.acceptsImages(), m.reasoningEfforts(), m.contextWindow(), m.maxOutputTokens(), m.inputTypes(), m.maxDurationSeconds(),
                m.supportsCancel(), m.usageMappingVersion(), m.enabled(), false, dev, m.updatedAt(), supplier);
    }

    private static PriceInput price(String kind) {
        return new PriceInput(BigDecimal.ONE, BigDecimal.valueOf(2), BigDecimal.ZERO, BigDecimal.ZERO, null,
                "TEXT".equals(kind) ? null : BigDecimal.valueOf(3), "配置价格");
    }

    private long authorization(long model, String status, String key) {
        jdbc.update("INSERT INTO billing_authorization(user_id,idempotency_key,purpose,model_config_id,price_version_id,max_micro,status,created_at,updated_at)"
                + " VALUES(1,?,'GENERATE',?,0,1000000,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))", key, model, status);
        return jdbc.queryForObject("SELECT id FROM billing_authorization WHERE idempotency_key=?", Long.class, key);
    }

    private long unknownTask(long model, long authorization, String providerTaskId) {
        String key = "task-" + authorization;
        jdbc.update("INSERT INTO business_task(user_id,task_type,status,idempotency_key,model_config_id,created_at,updated_at)"
                + " VALUES(1,'GENERATE','UNKNOWN',?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))", key, model);
        long task = jdbc.queryForObject("SELECT id FROM business_task WHERE idempotency_key=?", Long.class, key);
        jdbc.update("INSERT INTO task_authorization(task_id,media_kind,authorization_id) VALUES(?,'VIDEO',?)", task, authorization);
        jdbc.update("INSERT INTO task_step(task_id,step_no,step_type,status,provider_code,provider_task_id) VALUES(?,1,'VIDEO','UNKNOWN',?,?)",
                task, "model:" + model, providerTaskId);
        return jdbc.queryForObject("SELECT id FROM task_step WHERE task_id=?", Long.class, task);
    }
}
