package com.vimix.admin.mapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.admin.service.AdminAuthService;
import com.vimix.admin.service.AdminCatalogDeletionService;
import com.vimix.admin.service.AdminModelService;
import com.vimix.common.auth.AdminPrincipal;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.web.BusinessException;
import com.vimix.credit.mapper.OrderMapper;
import com.vimix.credit.mapper.BillingMapper;
import com.vimix.membership.mapper.MembershipMapper;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.mapper.ModelConnectionMapper;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.service.ModelConnectionService;
import com.vimix.modelcfg.service.ModelConnectionService.ConnectionInput;
import com.vimix.modelcfg.service.ModelSecretVault;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 显式启用本机 MySQL；创建随机私有测试库，不触碰日常开发表，结束后删除测试库。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_CATALOG_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AdminCatalogDeletionMysqlTest {
    private final String database = "vimix_catalog_delete_test_" + UUID.randomUUID().toString().replace("-", "");
    private final AdminPrincipal admin = new AdminPrincipal(1, "测试管理员", Set.of("plans", "models"));
    private UnpooledDataSource control;
    private UnpooledDataSource source;
    private SqlSessionFactory factory;
    private TransactionTemplate transactions;
    private AdminCatalogDeletionMapper mapper;

    @BeforeAll
    void fixture() throws Exception {
        String url = System.getenv("VIMIX_CATALOG_TEST_JDBC_URL");
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:") || url.startsWith("jdbc:mysql://localhost:"));
        String user = System.getenv().getOrDefault("VIMIX_CATALOG_TEST_DB_USER", "root");
        String password = System.getenv().getOrDefault("VIMIX_CATALOG_TEST_DB_PASSWORD", "123456");
        control = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url, user, password);
        try (Connection connection = control.getConnection(); Statement sql = connection.createStatement()) {
            sql.execute("CREATE DATABASE " + database + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        }
        int schemaStart = url.indexOf('/', "jdbc:mysql://".length());
        int queryStart = url.indexOf('?', schemaStart);
        String privateUrl = url.substring(0, schemaStart + 1) + database + (queryStart < 0 ? "" : url.substring(queryStart));
        source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", privateUrl, user, password);
        try (Connection connection = source.getConnection()) {
            ScriptRunner runner = new ScriptRunner(connection);
            runner.setLogWriter(null);
            runner.setStopOnError(true);
            Path root = Files.isDirectory(Path.of("database")) ? Path.of("database") : Path.of("..", "database");
            for (String script : new String[] { "schema/001_account_billing.sql", "schema/002_content_workbench.sql", "upgrade/024_audio_timeline_speech.sql", "upgrade/023_unified_creative_state.sql",
                    "seed/001_required_seed.sql", "upgrade/011_model_connections.sql", "upgrade/012_sdk_billing.sql",
                    "upgrade/013_model_catalog_deletion.sql" }) {
                try (Reader reader = Files.newBufferedReader(root.resolve(script))) { runner.runScript(reader); }
            }
        }
        Configuration config = new Configuration(new Environment("catalog-delete-private-test",
                new SpringManagedTransactionFactory(), source));
        config.setMapUnderscoreToCamelCase(true);
        config.setArgNameBasedConstructorAutoMapping(true);
        config.addMapper(AdminCatalogDeletionMapper.class);
        config.addMapper(ModelMapper.class);
        config.addMapper(ModelConnectionMapper.class);
        config.addMapper(OrderMapper.class);
        config.addMapper(MembershipMapper.class);
        config.addMapper(AdminUsageMapper.class);
        config.addMapper(AdminQueryMapper.class);
        config.addMapper(BillingMapper.class);
        factory = new SqlSessionFactoryBuilder().build(config);
        mapper = new SqlSessionTemplate(factory).getMapper(AdminCatalogDeletionMapper.class);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    @AfterAll
    void cleanup() throws Exception {
        if (control != null && database.matches("vimix_catalog_delete_test_[a-f0-9]{32}")) {
            try (Connection connection = control.getConnection(); Statement sql = connection.createStatement()) {
                sql.execute("DROP DATABASE IF EXISTS " + database);
            }
        }
    }

    private void sql(String statement) {
        Connection connection = org.springframework.jdbc.datasource.DataSourceUtils.getConnection(source);
        try (Statement sql = connection.createStatement()) {
            sql.execute(statement);
            // 测试夹具直接使用 JDBC 写入，不会触发 Mapper 写方法自动清理一级缓存。
            if (factory != null) new SqlSessionTemplate(factory).clearCache();
        } catch (Exception ex) { throw new IllegalStateException(ex); }
        finally { org.springframework.jdbc.datasource.DataSourceUtils.releaseConnection(connection, source); }
    }

    private long scalar(String statement) {
        Connection connection = org.springframework.jdbc.datasource.DataSourceUtils.getConnection(source);
        try (Statement sql = connection.createStatement(); var rows = sql.executeQuery(statement)) {
            assertTrue(rows.next()); return rows.getLong(1);
        } catch (Exception ex) { throw new IllegalStateException(ex); }
        finally { org.springframework.jdbc.datasource.DataSourceUtils.releaseConnection(connection, source); }
    }

    private void model(long id) {
        sql("INSERT INTO model_config (id,code,display_name,kind,protocol,provider,model_id,enabled,created_at,updated_at)"
                + " VALUES (" + id + ",'model-" + id + "','测试模型','IMAGE','test','test','test',1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO model_price_version (id,model_config_id,version_no,unit_price_micro,effective_at,created_at) VALUES ("
                + id + "," + id + ",1,1000000,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
    }

    private void rollback(Runnable action) {
        transactions.executeWithoutResult(status -> {
            try { action.run(); } finally { status.setRollbackOnly(); }
        });
    }

    private AdminModelService modelService() {
        var session = new SqlSessionTemplate(factory);
        var audit = mock(AdminAuthService.class);
        var vault = mock(ModelSecretVault.class);
        when(vault.encrypt(anyString(), anyString(), anyBoolean())).thenReturn("encrypted-fixture");
        var connections = new ModelConnectionService(session.getMapper(ModelConnectionMapper.class), vault,
                mock(SecretResolver.class), audit, Clock.systemUTC(), mapper);
        return new AdminModelService(session.getMapper(ModelMapper.class), audit, Clock.systemUTC(), connections);
    }

    private ModelRow directModel(String code, int context) {
        return new ModelRow(0, code, "直接配置模型", "TEXT", "openai-completions", "", null, null, "unknown-model",
                false, null, context, 4096, "text", null, false, null, false, false, false, null, null);
    }

    @Test
    void modelConfigurationCannotCreateAnInlineSupplier() {
        rollback(() -> {
            var connections = new SqlSessionTemplate(factory).getMapper(ModelConnectionMapper.class);
            int count = connections.list().size();
            assertThrows(BusinessException.class, () -> modelService().save(admin, directModel("inline-model", 32000), "直接添加模型",
                    new ConnectionInput(0, "模型接口", "http://127.0.0.1:19999/v1", "test-key", null)));
            assertEquals(count, connections.list().size());
            assertTrue(new SqlSessionTemplate(factory).getMapper(ModelMapper.class).findByCode("inline-model").isEmpty());
        });
    }

    @Test
    void invalidModelRollsBackItsInlineConnectionInsteadOfLeavingAnUnusedKey() {
        var connections = new SqlSessionTemplate(factory).getMapper(ModelConnectionMapper.class);
        int count = connections.list().size();
        assertThrows(BusinessException.class, () -> transactions.execute(status -> modelService().save(admin,
                directModel("inline-invalid-model", 0), "验证回滚",
                new ConnectionInput(0, "无效模型接口", "http://127.0.0.1:19999/v1", "test-key", null))));
        assertEquals(count, connections.list().size());
        assertTrue(new SqlSessionTemplate(factory).getMapper(ModelMapper.class).findByCode("inline-invalid-model").isEmpty());
    }

    @Test
    void selectedPackageVersionIsRemovedWhileSiblingAndParentRemain() {
        rollback(() -> {
            sql("INSERT INTO credit_package (id,code,name,created_at) VALUES (11,'delete-test','测试积分包',UTC_TIMESTAMP(3))");
            sql("INSERT INTO credit_package_version (id,package_id,version_no,price_minor,currency,credit_micro,created_at)"
                    + " VALUES (11,11,1,100,'CNY',1000000,UTC_TIMESTAMP(3)),(12,11,2,200,'CNY',2000000,UTC_TIMESTAMP(3))");
            var audit = mock(AdminAuthService.class);
            new AdminCatalogDeletionService(mapper, audit).deletePackageVersion(admin, 12, "误建版本");
            assertTrue(mapper.lockPackage(12).isEmpty());
            assertEquals(1, mapper.lockPackage(11).orElseThrow().versionNo());
            verify(audit).audit(1L, "PACKAGE_DELETE", "package_version", "12", "误建版本", "测试积分包 v2");
        });
    }

    @Test
    void orderTypesPreventCrossBlockingAndClosedOrdersStillBlockTheirOwnSku() {
        rollback(() -> {
            sql("INSERT INTO user_account (id,nickname,created_at,updated_at) VALUES (21,'测试',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO purchase_order (order_no,user_id,order_type,sku_version_id,sku_name,amount_minor,currency,channel,status,expires_at,created_at,updated_at)"
                    + " VALUES ('closed-package',21,'CREDIT_PACKAGE',1,'积分包',100,'CNY','NONE','CLOSED',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            assertTrue(mapper.packageHasOrders(1));
            assertFalse(mapper.planReferences(1).orders());
            sql("INSERT INTO purchase_order (order_no,user_id,order_type,sku_version_id,sku_name,amount_minor,currency,channel,status,expires_at,created_at,updated_at)"
                    + " VALUES ('closed-membership',21,'MEMBERSHIP',1,'套餐',100,'CNY','NONE','CLOSED',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            assertTrue(mapper.planReferences(1).orders());
        });
    }

    @Test
    void modelConfigurationIsPhysicallyRemovedWhilePriceAndExplicitPreferenceRemain() {
        rollback(() -> {
            model(31);
            sql("INSERT INTO user_account (id,nickname,created_at,updated_at) VALUES (31,'测试',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO user_model_preference (user_id,kind,model_config_id,updated_at) VALUES (31,'IMAGE',31,UTC_TIMESTAMP(3))");
            new AdminCatalogDeletionService(mapper, mock(AdminAuthService.class)).deleteModel(admin, 31, "误建模型");
            assertTrue(mapper.lockModel(31).isEmpty());
            var models = new SqlSessionTemplate(factory).getMapper(ModelMapper.class);
            assertTrue(models.price(31).isPresent());
            assertEquals(31L, models.preferences(31).getFirst().modelConfigId());
            assertTrue(models.list(null, false).stream().noneMatch(m -> m.id() == 31));
            assertEquals("model-31", new SqlSessionTemplate(factory).getMapper(BillingMapper.class).modelCode(31).orElseThrow());
        });
    }

    @Test
    void completedTaskAndPriceReferencesDoNotBlockPhysicalDeletion() {
        rollback(() -> {
            model(41);
            sql("INSERT INTO user_account (id,nickname,created_at,updated_at) VALUES (41,'测试',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO business_task (id,user_id,task_type,status,idempotency_key,price_version_id,created_at,updated_at)"
                    + " VALUES (41,41,'GENERATE','FAILED','task-test',41,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO task_step (task_id,step_no,step_type,status,provider_code) VALUES (41,1,'IMAGE','FAILED','model:41')");
            sql("UPDATE business_task SET status = 'RUNNING' WHERE id = 41");
            assertTrue(mapper.modelHasActiveWork(41));
            sql("UPDATE business_task SET status = 'UNKNOWN' WHERE id = 41");
            assertFalse(mapper.modelHasActiveWork(41));
            new AdminCatalogDeletionService(mapper, mock(AdminAuthService.class)).deleteModel(admin, 41, "删除历史模型配置");
            assertTrue(mapper.lockModel(41).isEmpty());
            assertTrue(new SqlSessionTemplate(factory).getMapper(ModelMapper.class).price(41).isPresent());
        });
    }

    @Test
    void projectSelectionStaysExplicitlyUnavailableAndAutomaticGenerationIsDisabled() {
        rollback(() -> {
            model(42);
            sql("INSERT INTO user_account (id,nickname,created_at,updated_at) VALUES (42,'测试',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO project (id,user_id,mode,title,status,text_model_id,created_at,updated_at)"
                    + " VALUES (42,42,'REFERENCE','测试项目','DRAFT',42,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO plan_version (id,project_id,version_no,status,title,script_text,author,created_at)"
                    + " VALUES (42,42,1,'DRAFT','测试方案','测试','USER',UTC_TIMESTAMP(3))");
            sql("INSERT INTO repeat_config (project_id,enabled,plan_version_id,image_model_id,max_micro,updated_at)"
                    + " VALUES (42,1,42,42,1000000,UTC_TIMESTAMP(3))");
            sql("INSERT INTO reference_video (id,user_id,platform,source_video_id,title,share_url,media_status,analysis_status,created_at)"
                    + " VALUES (42,42,'DOUYIN','delete-test-video','测试视频','https://example.test','NONE','NONE',UTC_TIMESTAMP(3))");
            sql("INSERT INTO video_analysis (reference_video_id,user_id,version_no,status,model_code,created_at)"
                    + " VALUES (42,42,1,'SUCCEEDED','model-42',UTC_TIMESTAMP(3))");
            sql("INSERT INTO final_work (user_id,work_type,title,source_group_key,source_group_name,saved_at,permanent,grace_days,"
                    + "retention_plan_version_id,status) VALUES (42,'TEXT','测试作品','test','测试',UTC_TIMESTAMP(3),0,30,1,'ACTIVE')");
            new AdminCatalogDeletionService(mapper, mock(AdminAuthService.class)).deleteModel(admin, 42, "删除配置");
            assertTrue(mapper.lockModel(42).isEmpty());
            assertEquals(42L, scalar("SELECT text_model_id FROM project WHERE id = 42"));
            assertEquals(0L, scalar("SELECT enabled FROM repeat_config WHERE project_id = 42"));
            assertEquals(42L, scalar("SELECT image_model_id FROM repeat_config WHERE project_id = 42"));
            assertEquals(1L, scalar("SELECT COUNT(*) FROM video_analysis WHERE model_code = 'model-42'"));
            assertTrue(mapper.planReferences(1).works());
        });
    }

    @Test
    void lateAuditFailureRollsBackModelAndDependentDeletes() {
        transactions.executeWithoutResult(status -> model(51));
        var audit = mock(AdminAuthService.class);
        doThrow(new IllegalStateException("审计写入失败")).when(audit).audit(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString());
        assertThrows(IllegalStateException.class, () -> transactions.executeWithoutResult(status ->
                new AdminCatalogDeletionService(mapper, audit).deleteModel(admin, 51, "验证回滚")));
        rollback(() -> {
            assertTrue(mapper.lockModel(51).isPresent());
            assertTrue(new SqlSessionTemplate(factory).getMapper(ModelMapper.class).price(51).isPresent());
            assertEquals(0L, scalar("SELECT COUNT(*) FROM model_billing_identity WHERE model_config_id = 51"));
        });
    }

    @Test
    void historicalBillsRemainReadableByOriginalIdWhenTheSameCodeIsCreatedAgain() {
        rollback(() -> {
            model(52);
            sql("UPDATE model_config SET is_default = 1 WHERE id = 52");
            sql("INSERT INTO user_account (id,nickname,created_at,updated_at) VALUES (52,'账单测试',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO billing_authorization (id,user_id,idempotency_key,purpose,model_config_id,price_version_id,max_micro,status,created_at,updated_at)"
                    + " VALUES (52,52,'history','GENERATION',52,52,1000000,'RECONCILING',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO usage_call (authorization_id,business_request_id,model_code,protocol,mapping_version,price_version_id,integrity,created_at)"
                    + " VALUES (52,'historical-usage','model-52','test','test',52,'MISSING',UTC_TIMESTAMP(3))");
            sql("INSERT INTO business_task (user_id,task_type,status,idempotency_key,authorization_id,model_config_id,created_at,updated_at)"
                    + " VALUES (52,'ANALYSIS','UNKNOWN','unknown-text',52,52,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            new AdminCatalogDeletionService(mapper, mock(AdminAuthService.class)).deleteModel(admin, 52, "保留待核账务");
            model(53);
            sql("UPDATE model_config SET code = 'model-52', display_name = '全新配置' WHERE id = 53");
            var session = new SqlSessionTemplate(factory);
            var usage = session.getMapper(AdminUsageMapper.class);
            assertEquals("测试模型", usage.find(52).modelName());
            assertEquals("IMAGE", usage.find(52).contentType());
            assertEquals("model-52", usage.find(52).modelCode());
            assertEquals(1, usage.calls(52).size());
            assertEquals(1L, usage.count("IMAGE", null, "RECONCILING"));
            assertEquals("model-52", session.getMapper(AdminQueryMapper.class).costs(100, 0).stream()
                    .filter(row -> row.authorizationId() == 52).findFirst().orElseThrow().modelCode());
            assertEquals("model-52", session.getMapper(BillingMapper.class).modelCode(52).orElseThrow());
            assertEquals(1L, scalar("SELECT COUNT(*) FROM model_price_version WHERE id = 52"));
            assertEquals(0L, scalar("SELECT COUNT(*) FROM model_config WHERE id = 52"));
            assertFalse(mapper.modelHasActiveWork(53));
        });
    }

    @Test
    void unknownMediaResultBlocksOnlyUntilItsOutcomeHasBeenConfirmed() {
        rollback(() -> {
            model(54);
            sql("INSERT INTO user_account (id,nickname,created_at,updated_at) VALUES (54,'待核测试',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO billing_authorization (id,user_id,idempotency_key,purpose,model_config_id,price_version_id,max_micro,status,created_at,updated_at)"
                    + " VALUES (54,54,'unknown','GENERATION',54,54,1000000,'RECONCILING',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO media_delivery_unit (authorization_id,unit_key,model_code,unit_price_micro,status,created_at,updated_at)"
                    + " VALUES (54,'unknown-media','model-54',1000000,'UNKNOWN',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO business_task (id,user_id,task_type,status,idempotency_key,created_at,updated_at)"
                    + " VALUES (54,54,'GENERATE','UNKNOWN','waived-task',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO task_authorization (task_id,media_kind,authorization_id) VALUES (54,'IMAGE',54)");
            sql("INSERT INTO task_step (id,task_id,step_no,step_type,status,provider_code,provider_task_id)"
                    + " VALUES (54,54,1,'IMAGE','UNKNOWN','model:54','original-provider-task')");
            sql("UPDATE media_delivery_unit SET task_step_id = 54 WHERE authorization_id = 54");
            var deletion = new AdminCatalogDeletionService(mapper, mock(AdminAuthService.class));
            assertFalse(mapper.modelHasActiveWork(54));
            assertTrue(mapper.modelHasRecoverableUnknownWork(54));
            var error = assertThrows(BusinessException.class, () -> deletion.deleteModel(admin, 54, null));
            assertTrue(error.getMessage().contains("供应商任务号"));
            assertFalse(error.getMessage().contains("正在执行"));
            sql("DELETE FROM task_authorization WHERE task_id = 54");
            assertTrue(mapper.modelHasRecoverableUnknownWork(54)); // 媒体交付账本也保护可查询的原任务。
            sql("UPDATE media_delivery_unit SET status = 'WAIVED' WHERE authorization_id = 54");
            sql("UPDATE billing_authorization SET status = 'RELEASED' WHERE id = 54");
            deletion.deleteModel(admin, 54, "已确认结果");
            assertTrue(mapper.lockModel(54).isEmpty());
        });
    }

    @Test
    void unknownMediaWithoutProviderTaskIdCanBeDeletedWithoutChangingItsUnsettledBills() {
        rollback(() -> {
            model(55);
            sql("INSERT INTO user_account (id,nickname,created_at,updated_at) VALUES (55,'无任务号待核',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO billing_authorization (id,user_id,idempotency_key,purpose,model_config_id,price_version_id,max_micro,status,created_at,updated_at)"
                    + " VALUES (55,55,'unknown-no-id','GENERATION',55,55,1000000,'RECONCILING',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO business_task (id,user_id,task_type,status,idempotency_key,created_at,updated_at)"
                    + " VALUES (55,55,'GENERATE','UNKNOWN','no-id-task',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO task_authorization (task_id,media_kind,authorization_id) VALUES (55,'IMAGE',55)");
            sql("INSERT INTO task_step (id,task_id,step_no,step_type,status,provider_code) VALUES (55,55,1,'IMAGE','UNKNOWN','model:55')");
            sql("INSERT INTO media_delivery_unit (authorization_id,unit_key,task_step_id,model_code,unit_price_micro,status,created_at,updated_at)"
                    + " VALUES (55,'no-id-media',55,'model-55',1000000,'UNKNOWN',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)),"
                    + " (55,'unlinked-media',NULL,'model-55',1000000,'UNKNOWN',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            assertFalse(mapper.modelHasActiveWork(55));
            assertFalse(mapper.modelHasRecoverableUnknownWork(55));
            sql("UPDATE task_step SET provider_task_id = '   ' WHERE id = 55");
            assertFalse(mapper.modelHasRecoverableUnknownWork(55));
            new AdminCatalogDeletionService(mapper, mock(AdminAuthService.class)).deleteModel(admin, 55, null);
            assertTrue(mapper.lockModel(55).isEmpty());
            assertEquals(1L, scalar("SELECT COUNT(*) FROM billing_authorization WHERE id = 55 AND status = 'RECONCILING'"
                    + " AND settled_text_micro = 0 AND settled_media_micro = 0 AND max_micro = 1000000"));
            assertEquals(2L, scalar("SELECT COUNT(*) FROM media_delivery_unit WHERE authorization_id = 55 AND status = 'UNKNOWN'"));
            assertEquals(1L, scalar("SELECT COUNT(*) FROM task_step WHERE id = 55 AND status = 'UNKNOWN'"));
            assertEquals(1L, scalar("SELECT COUNT(*) FROM model_price_version WHERE model_config_id = 55"));
            assertEquals("model-55", new SqlSessionTemplate(factory).getMapper(BillingMapper.class).modelCode(55).orElseThrow());
        });
    }

    @Test
    void agentTimeoutIsDistinctFromAnOrdinaryHistoricalUnknownResult() {
        rollback(() -> {
            model(56);
            sql("INSERT INTO user_account (id,nickname,created_at,updated_at) VALUES (56,'单元待核',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            sql("INSERT INTO business_task (id,user_id,task_type,status,error_code,idempotency_key,model_config_id,created_at,updated_at)"
                    + " VALUES (56,56,'ANALYSIS','UNKNOWN','UNIT_STALE','stale-agent',56,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            assertFalse(mapper.modelHasActiveWork(56));
            assertTrue(mapper.modelHasUnconfirmedAgentWork(56));
            var deletion = new AdminCatalogDeletionService(mapper, mock(AdminAuthService.class));
            var error = assertThrows(BusinessException.class, () -> deletion.deleteModel(admin, 56, null));
            assertTrue(error.getMessage().contains("原 Agent 单元"));
            assertTrue(mapper.lockModel(56).isPresent());
            sql("UPDATE business_task SET status = 'FAILED', error_code = 'UNIT_FAILED' WHERE id = 56");
            deletion.deleteModel(admin, 56, null);
            assertTrue(mapper.lockModel(56).isEmpty());
        });
    }

    @Test
    void sharedModelLockKeepsConcurrentDeleteWaitingUntilReferenceCommits() throws Exception {
        transactions.executeWithoutResult(status -> {
            model(61);
            sql("INSERT INTO user_account (id,nickname,created_at,updated_at) VALUES (61,'测试',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        });
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var deleting = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var writer = executor.submit(() -> transactions.executeWithoutResult(status -> {
                new SqlSessionTemplate(factory).getMapper(ModelMapper.class).lock(61).orElseThrow();
                locked.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { throw new IllegalStateException(ex); }
                sql("INSERT INTO user_model_preference (user_id,kind,model_config_id,updated_at) VALUES (61,'IMAGE',61,UTC_TIMESTAMP(3))");
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var deletion = executor.submit(() -> transactions.executeWithoutResult(status -> {
                deleting.countDown();
                new AdminCatalogDeletionService(mapper, mock(AdminAuthService.class)).deleteModel(admin, 61, "并发测试");
            }));
            assertTrue(deleting.await(5, TimeUnit.SECONDS));
            try {
                assertThrows(java.util.concurrent.TimeoutException.class, () -> deletion.get(150, TimeUnit.MILLISECONDS));
            } finally { release.countDown(); }
            writer.get(5, TimeUnit.SECONDS);
            deletion.get(5, TimeUnit.SECONDS);
        } finally { release.countDown(); }
        rollback(() -> {
            assertTrue(mapper.lockModel(61).isEmpty());
            assertEquals(61L, new SqlSessionTemplate(factory).getMapper(ModelMapper.class).preferences(61).getFirst().modelConfigId());
        });
    }

    @Test
    void concurrentBillingReferenceCommitsBeforeDeleteAndPreventsRemoval() throws Exception {
        transactions.executeWithoutResult(status -> {
            model(71);
            sql("INSERT INTO user_account (id,nickname,created_at,updated_at) VALUES (71,'测试',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        });
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var writer = executor.submit(() -> transactions.executeWithoutResult(status -> {
                new SqlSessionTemplate(factory).getMapper(ModelMapper.class).lock(71).orElseThrow();
                locked.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { throw new IllegalStateException(ex); }
                sql("INSERT INTO billing_authorization (user_id,idempotency_key,purpose,model_config_id,price_version_id,max_micro,"
                        + "status,created_at,updated_at) VALUES (71,'concurrent','GENERATION',71,71,1000000,'RESERVED',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var deletion = executor.submit(() -> transactions.executeWithoutResult(status ->
                    new AdminCatalogDeletionService(mapper, mock(AdminAuthService.class)).deleteModel(admin, 71, "并发测试")));
            try {
                assertThrows(java.util.concurrent.TimeoutException.class, () -> deletion.get(150, TimeUnit.MILLISECONDS));
            } finally { release.countDown(); }
            writer.get(5, TimeUnit.SECONDS);
            var failure = assertThrows(java.util.concurrent.ExecutionException.class, () -> deletion.get(5, TimeUnit.SECONDS));
            assertInstanceOf(BusinessException.class, failure.getCause());
            assertTrue(failure.getCause().getMessage().contains("正在执行"));
        } finally { release.countDown(); }
        rollback(() -> assertTrue(mapper.lockModel(71).isPresent()));
    }

    @Test
    void concurrentBaseVersionDeletesAcrossDifferentFamiliesLeaveOneEnabledVersion() throws Exception {
        transactions.executeWithoutResult(status -> {
            sql("UPDATE membership_plan_version SET enabled = 0 WHERE id = 1");
            sql("INSERT INTO membership_plan (id,code,name,level_rank,is_base,created_at) VALUES"
                    + " (81,'base-delete-a','基础套餐甲',0,1,UTC_TIMESTAMP(3)),(82,'base-delete-b','基础套餐乙',0,1,UTC_TIMESTAMP(3))");
            for (int id : new int[] { 81, 82 }) {
                sql("INSERT INTO membership_plan_version (id,plan_id,version_no,price_minor,currency,period_days,creator_limit,"
                        + "asset_image_limit,asset_video_limit,asset_audio_limit,asset_text_limit,max_image_bytes,max_video_bytes,"
                        + "max_audio_bytes,max_video_seconds,max_audio_seconds,storage_bytes,work_retention_days,work_permanent,"
                        + "recovery_days,cycle_grant_micro,purchasable,enabled,created_at) SELECT " + id + "," + id
                        + ",1,price_minor,currency,period_days,creator_limit,asset_image_limit,asset_video_limit,asset_audio_limit,"
                        + "asset_text_limit,max_image_bytes,max_video_bytes,max_audio_bytes,max_video_seconds,max_audio_seconds,"
                        + "storage_bytes,work_retention_days,work_permanent,recovery_days,cycle_grant_micro,0,1,UTC_TIMESTAMP(3)"
                        + " FROM membership_plan_version WHERE id = 1");
            }
        });
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> deleteA = () -> attemptBaseDeletion(81, ready, start);
            java.util.concurrent.Callable<Boolean> deleteB = () -> attemptBaseDeletion(82, ready, start);
            var first = executor.submit(deleteA);
            var second = executor.submit(deleteB);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertNotEquals(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS));
            assertEquals(1, mapper.otherEnabledBaseVersions(-1));
        } finally {
            start.countDown();
            transactions.executeWithoutResult(status -> {
                sql("UPDATE membership_plan_version SET enabled = 1 WHERE id = 1");
                sql("DELETE FROM membership_plan_version WHERE plan_id IN (81,82)");
                sql("DELETE FROM membership_plan WHERE id IN (81,82)");
            });
        }
    }

    private boolean attemptBaseDeletion(long id, CountDownLatch ready, CountDownLatch start) throws InterruptedException {
        ready.countDown();
        assertTrue(start.await(5, TimeUnit.SECONDS));
        try {
            transactions.executeWithoutResult(status -> new AdminCatalogDeletionService(mapper, mock(AdminAuthService.class))
                    .deletePlanVersion(admin, id, "验证并发基础套餐删除"));
            return true;
        } catch (BusinessException ex) {
            assertTrue(ex.getMessage().contains("基础套餐"));
            return false;
        }
    }
}
