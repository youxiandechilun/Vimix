package com.vimix.modelcfg.service;

import static org.junit.jupiter.api.Assertions.*;

import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.Kind;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.util.UUID;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.jdbc.ScriptRunner;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 在私有随机库验证旧偏好迁移、真实 Mapper 映射与用户选择隔离。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_CATALOG_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ModelPreferenceMysqlTest {
    private final String database = "vimix_preferences_test_" + UUID.randomUUID().toString().replace("-", "");
    private UnpooledDataSource control;
    private UnpooledDataSource source;
    private ModelMapper mapper;
    private ModelCatalogService catalog;
    private ModelPreferenceService preferences;
    private TransactionTemplate transactions;

    @BeforeAll void setup() throws Exception {
        String url = System.getenv("VIMIX_CATALOG_TEST_JDBC_URL");
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:") || url.startsWith("jdbc:mysql://localhost:"));
        String user = System.getenv().getOrDefault("VIMIX_CATALOG_TEST_DB_USER", "root");
        String password = System.getenv().getOrDefault("VIMIX_CATALOG_TEST_DB_PASSWORD", "123456");
        control = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url, user, password);
        try (Connection connection = control.getConnection(); Statement sql = connection.createStatement()) {
            sql.execute("CREATE DATABASE " + database + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        }
        int start = url.indexOf('/', "jdbc:mysql://".length()), query = url.indexOf('?', start);
        source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url.substring(0, start + 1) + database
                + (query < 0 ? "" : url.substring(query)), user, password);
        var jdbc = new JdbcTemplate(source);
        script("schema/001_account_billing.sql");
        script("upgrade/011_model_connections.sql");
        script("upgrade/014_audio_transcription.sql");
        for (int id = 1; id <= 5; id++) jdbc.update("INSERT INTO user_account(id,nickname,created_at,updated_at) VALUES (?, '偏好测试', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))", id);
        jdbc.update("INSERT INTO model_config(id,code,display_name,kind,protocol,provider,base_url,model_id,enabled,is_default,created_at,updated_at)"
                + " VALUES (9,'image-test','测试图片模型','IMAGE','openai-image','test','https://example.invalid/v1','image',1,1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        jdbc.update("INSERT INTO model_price_version(model_config_id,version_no,unit_price_micro,effective_at,created_at) VALUES (9,1,100,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        jdbc.update("INSERT INTO user_model_preference(user_id,kind,model_config_id,updated_at) VALUES (1,'TRANSCRIPTION',NULL,UTC_TIMESTAMP(3)),(2,'IMAGE',9,UTC_TIMESTAMP(3))");
        script("upgrade/018_user_model_defaults.sql");
        var configuration = new Configuration(new Environment("preference-test", new SpringManagedTransactionFactory(), source));
        configuration.setMapUnderscoreToCamelCase(true); configuration.setArgNameBasedConstructorAutoMapping(true);
        configuration.addMapper(ModelMapper.class);
        mapper = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(configuration)).getMapper(ModelMapper.class);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
        var properties = new VimixProperties("local", "data", 1, 1, "test", "test", "test", "test", "test", "test", null, 0);
        catalog = new ModelCatalogService(mapper, properties, Clock.systemUTC());
        preferences = new ModelPreferenceService(mapper, catalog, Clock.systemUTC());
    }

    @AfterAll void cleanup() throws Exception {
        if (control != null && database.matches("vimix_preferences_test_[a-f0-9]{32}")) {
            try (Connection connection = control.getConnection(); Statement sql = connection.createStatement()) {
                sql.execute("DROP DATABASE IF EXISTS " + database);
            }
        }
    }

    @Test void migrationClearsAdminFlagsAndDoesNotConvertOldDefaultIntoLocalWhisper() {
        assertFalse(mapper.find(9).orElseThrow().isDefault());
        assertEquals("UNSELECTED", preferences.preference(1, Kind.TRANSCRIPTION).status());
        assertEquals(9L, preferences.preference(2, Kind.IMAGE).selectedModelId());
        assertEquals("PREFERENCE", catalog.resolve(2, Kind.IMAGE, null).source());
    }

    @Test void explicitLocalIsDurableAndDoesNotAffectAnotherUser() {
        transactions.execute(status -> preferences.update(3, Kind.TRANSCRIPTION, null, null));
        assertEquals("LOCAL", preferences.preference(3, Kind.TRANSCRIPTION).status());
        assertEquals("UNSELECTED", preferences.preference(4, Kind.TRANSCRIPTION).status());
        assertNull(mapper.preferences(3).getFirst().modelConfigId());
    }

    @Test void savedMediaSelectionCanBeClearedWithoutChoosingAnyEnabledModel() {
        transactions.execute(status -> preferences.update(5, Kind.IMAGE, 9L, null));
        assertEquals(9, catalog.resolve(5, Kind.IMAGE, null).model().id());
        transactions.execute(status -> preferences.update(5, Kind.IMAGE, null, null));
        assertTrue(mapper.preferences(5).isEmpty());
        assertEquals("UNSELECTED", preferences.preference(5, Kind.IMAGE).status());
        assertThrows(BusinessException.class, () -> catalog.resolve(5, Kind.IMAGE, null));
    }

    @Test void conditionalLocalInitializationCannotOverwriteAnExplicitSelectionAndCanFillAnEmptySpeechRow() {
        var jdbc=new JdbcTemplate(source);var now=Clock.systemUTC().instant();
        for(long id: new long[]{6,7,8})jdbc.update("INSERT INTO user_account(id,nickname,created_at,updated_at) VALUES (?,'本机默认隔离测试',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",id);
        jdbc.update("INSERT INTO model_config(id,code,display_name,kind,protocol,provider,base_url,model_id,enabled,created_at,updated_at) VALUES"
                +" (10,'cloud-voice-default-proof','用户选择的云端配音','SPEECH','openai-speech','cloud','https://cloud.invalid/v1','voice',1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)),"
                +" (12,'local-voice-default-proof','本机配音','SPEECH','openai-speech','local','http://127.0.0.1:18091/v1','qwen3-tts-1.7b-local',1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        assertEquals(1,mapper.initializePreference(6,"TRANSCRIPTION",null,now));
        assertNull(mapper.preferences(6).getFirst().modelConfigId());
        mapper.upsertPreference(7,"SPEECH",10L,null,now);
        assertEquals(0,mapper.initializeEmptySpeechPreference(7,12,now));
        assertEquals(0,mapper.initializePreference(7,"SPEECH",12L,now));
        assertEquals(10L,mapper.preferences(7).getFirst().modelConfigId());
        mapper.upsertPreference(8,"SPEECH",null,null,now);
        assertEquals(1,mapper.initializeEmptySpeechPreference(8,12,now));
        assertEquals(12L,mapper.preferences(8).getFirst().modelConfigId());
        assertEquals(0,mapper.initializePreference(8,"SPEECH",10L,now));
        assertEquals(12L,mapper.preferences(8).getFirst().modelConfigId());
    }

    private void script(String file) throws Exception {
        Path root = Files.isDirectory(Path.of("database")) ? Path.of("database") : Path.of("..", "database");
        try (Connection connection = source.getConnection(); Reader reader = Files.newBufferedReader(root.resolve(file))) {
            var runner = new ScriptRunner(connection); runner.setLogWriter(null); runner.setStopOnError(true); runner.runScript(reader);
        }
    }
}
