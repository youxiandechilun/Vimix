package com.vimix.transcription.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import com.vimix.analysis.model.AnalysisModels.TranscriptSegment;
import com.vimix.analysis.service.TranscriptService.Transcript;
import com.vimix.common.config.SecretResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.web.BusinessException;
import com.vimix.credit.mapper.BillingMapper;
import com.vimix.credit.mapper.CreditMapper;
import com.vimix.credit.mapper.SdkBillingMapper;
import com.vimix.credit.service.BillingService;
import com.vimix.modelcfg.mapper.ModelMapper;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.transcription.mapper.TranscriptionMapper;
import java.io.Reader;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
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
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import tools.jackson.databind.json.JsonMapper;

/** 随机独立 MySQL 库，覆盖真实迁移、事务、幂等与 HTTP 协议。不连接日常业务库。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_TRANSCRIPTION_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TranscriptionLedgerMysqlTest {
    private final String database = "vimix_transcription_test_" + UUID.randomUUID().toString().replace("-", "");
    private final AtomicLong ids = new AtomicLong(100);
    private final JsonMapper json = JsonMapper.builder().build();
    private final Clock clock = Clock.systemUTC();
    private UnpooledDataSource control, source;
    private DataSourceTransactionManager transactions;
    private TranscriptionMapper requests;
    private CreditMapper credits;
    private ModelMapper models;
    private BillingService billing;
    private ModelCatalogService catalog;
    private TranscriptionLedger ledger;
    @TempDir static Path temporary;

    @BeforeAll void setup() throws Exception {
        String url = System.getenv("VIMIX_TRANSCRIPTION_TEST_JDBC_URL");
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:") || url.startsWith("jdbc:mysql://localhost:"));
        String user = System.getenv().getOrDefault("VIMIX_TRANSCRIPTION_TEST_DB_USER", "root");
        String password = System.getenv().getOrDefault("VIMIX_TRANSCRIPTION_TEST_DB_PASSWORD", "123456");
        control = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url, user, password);
        try (Connection c = control.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE " + database + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        }
        int schema = url.indexOf('/', "jdbc:mysql://".length()), query = url.indexOf('?', schema);
        source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url.substring(0, schema + 1) + database
                + (query < 0 ? "" : url.substring(query)), user, password);
        try (Connection c = source.getConnection()) {
            var runner = new ScriptRunner(c); runner.setLogWriter(null); runner.setStopOnError(true);
            Path root = Files.isDirectory(Path.of("database")) ? Path.of("database") : Path.of("..", "database");
            for (String file : List.of("schema/001_account_billing.sql", "schema/002_content_workbench.sql", "upgrade/024_audio_timeline_speech.sql", "upgrade/023_unified_creative_state.sql",
                    "upgrade/011_model_connections.sql", "upgrade/012_sdk_billing.sql", "upgrade/013_model_catalog_deletion.sql",
                    "upgrade/014_audio_transcription.sql")) {
                try (Reader reader = Files.newBufferedReader(root.resolve(file))) { runner.runScript(reader); }
            }
        }
        var configuration = new Configuration(new Environment("transcription-test", new SpringManagedTransactionFactory(), source));
        configuration.setMapUnderscoreToCamelCase(true); configuration.setArgNameBasedConstructorAutoMapping(true);
        for (Class<?> mapper : List.of(TranscriptionMapper.class, CreditMapper.class, ModelMapper.class, BillingMapper.class,
                SdkBillingMapper.class)) configuration.addMapper(mapper);
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(configuration));
        requests = session.getMapper(TranscriptionMapper.class); credits = session.getMapper(CreditMapper.class);
        models = session.getMapper(ModelMapper.class); transactions = new DataSourceTransactionManager(source);
        var properties = new VimixProperties("local", temporary.toString(), 1, 1, "test", "test", "test", "test", "test", "test", null, 0);
        catalog = proxy(new ModelCatalogService(models, properties, clock), ModelCatalogService.class);
        billing = proxy(new BillingService(credits, session.getMapper(BillingMapper.class), catalog,
                session.getMapper(SdkBillingMapper.class), clock), BillingService.class);
        ledger = proxy(new TranscriptionLedger(requests, billing, json, clock), TranscriptionLedger.class);
        sql("INSERT INTO model_config(id,code,display_name,kind,protocol,provider,base_url,model_id,enabled,is_default,max_duration_seconds,created_at,updated_at)"
                + " VALUES (99,'asr-test','转写测试','TRANSCRIPTION','openai-transcription','test','https://example.invalid/v1','asr-model',1,1,600,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO model_price_version(id,model_config_id,version_no,unit_price_micro,effective_at,created_at)"
                + " VALUES (99,99,1,100,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
    }

    @AfterAll void cleanup() throws Exception {
        if (control != null && database.matches("vimix_transcription_test_[a-f0-9]{32}")) {
            try (Connection c = control.getConnection(); Statement s = c.createStatement()) { s.execute("DROP DATABASE IF EXISTS " + database); }
        }
    }

    @Test void schemaStoresFullTranscriptionKindAndUserPreference() {
        long user = user(1000);
        models.upsertPreference(user, "TRANSCRIPTION", 99L, null, clock.instant());
        assertEquals("TRANSCRIPTION", models.find(99).orElseThrow().kind());
        assertEquals("TRANSCRIPTION", models.preferences(user).getFirst().kind());
        assertEquals(99, catalog.resolve(user, Kind.TRANSCRIPTION, null).model().id());
    }

    @Test void insufficientBalanceRollsBackRequestAndAuthorization() {
        long user = user(10); String key = key();
        assertThrows(BusinessException.class, () -> ledger.claim(user, 1, key, resolved(user)));
        assertTrue(requests.find(user, key).isEmpty());
        assertEquals(0, credits.account(user).orElseThrow().reservedMicro());
        assertEquals(0, credits.ledgerCount(user, null));
    }

    @Test void unknownRequestIsNotResentAndPendingFundsSurviveNewLedgerInstance() {
        long user = user(1000); String key = key();
        var first = ledger.claim(user, 1, key, resolved(user));
        var restarted = proxy(new TranscriptionLedger(requests, billing, json, clock), TranscriptionLedger.class);
        var repeated = restarted.claim(user, 1, key, resolved(user));
        assertTrue(first.send()); assertFalse(repeated.send());
        assertEquals(first.row().requestId(), repeated.row().requestId());
        assertEquals("RECONCILING", billing.authorization(first.row().authorizationId()).status());
        assertEquals(100, credits.account(user).orElseThrow().reservedMicro());
        assertEquals(1000, credits.account(user).orElseThrow().balanceMicro());
    }

    @Test void successIsStoredAndSettledExactlyOnce() {
        long user = user(1000); String key = key();
        var claim = ledger.claim(user, 1, key, resolved(user));
        var result = new Transcript(true, "zh", List.of(new TranscriptSegment(null, null, "你好", "ASR")), "已转写");
        ledger.complete(claim.row(), result); ledger.complete(claim.row(), result);
        assertFalse(ledger.claim(user, 1, key, resolved(user)).send());
        assertEquals("COMPLETED", requests.find(user, key).orElseThrow().status());
        assertEquals(result, json.readValue(requests.find(user, key).orElseThrow().resultJson(), Transcript.class));
        assertEquals(900, credits.account(user).orElseThrow().balanceMicro());
        assertEquals(0, credits.account(user).orElseThrow().reservedMicro());
        assertEquals(1, credits.ledgerCount(user, List.of("SETTLE")));
    }

    @Test void explicitRejectionReleasesAndLaterUserRequestGetsNewAuthorization() {
        long user = user(1000); String key = key();
        var first = ledger.claim(user, 1, key, resolved(user));
        ledger.rejected(first.row(), "服务拒绝");
        assertEquals(0, credits.account(user).orElseThrow().reservedMicro());
        var next = ledger.claim(user, 1, key, resolved(user));
        assertTrue(next.send()); assertNotEquals(first.row().requestId(), next.row().requestId());
    }

    @Test void administratorWaiverAllowsAnExplicitNewRequest() {
        long user = user(1000); String key = key();
        var first = ledger.claim(user, 1, key, resolved(user));
        billing.waivePending(first.row().authorizationId());
        assertTrue(ledger.retryAllowed(first.row()));
        var next = ledger.claim(user, 1, key, resolved(user));
        assertTrue(next.send()); assertNotEquals(first.row().authorizationId(), next.row().authorizationId());
        assertEquals(100, credits.account(user).orElseThrow().reservedMicro());
    }

    @Test void concurrentSameMediaAuthorizesOnlyOneProviderRequest() throws Exception {
        long user = user(1000); String key = key(); Resolved model = resolved(user);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> { assertTrue(start.await(5, TimeUnit.SECONDS)); return ledger.claim(user, 1, key, model); });
            var two = executor.submit(() -> { assertTrue(start.await(5, TimeUnit.SECONDS)); return ledger.claim(user, 1, key, model); });
            start.countDown();
            assertNotEquals(one.get(10, TimeUnit.SECONDS).send(), two.get(10, TimeUnit.SECONDS).send());
            assertEquals(100, credits.account(user).orElseThrow().reservedMicro());
        } finally { start.countDown(); }
    }

    @Test void actualHttpUnknownThenWaiverAndExplicitRetryCompletesAndCaches() throws Exception {
        long user = user(1000); var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/audio/transcriptions", exchange -> {
            int count = calls.incrementAndGet(); exchange.getRequestBody().readAllBytes();
            if (count == 1) {
                try { Thread.sleep(300); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                exchange.close(); return;
            }
            byte[] response = "{\"text\":\"云转写正文\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length); exchange.getResponseBody().write(response); exchange.close();
        });
        server.start();
        try {
            var secrets = mock(SecretResolver.class);
            when(secrets.forModel(any())).thenReturn(new SecretResolver.ModelCredentials(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "test-only-key"));
            var audio = mock(AudioPreparationService.class);
            when(audio.extract(any())).thenAnswer(ignored -> {
                Path wav = Files.createTempFile(temporary, "audio-", ".wav"); Files.writeString(wav, "audio"); return wav;
            });
            var client = new OpenAiTranscriptionClient(json, HttpClient.newHttpClient(), Duration.ofMillis(150));
            var cloud = new CloudTranscriptionService(catalog, requests, ledger, secrets, audio, client, json);
            var quote = cloud.quote(user);
            assertFalse(cloud.transcribe(user, 101, temporary.resolve("input"), 1000L, quote).available());
            assertFalse(cloud.transcribe(user, 101, temporary.resolve("input"), 1000L, quote).available());
            assertEquals(1, calls.get());
            var unknown = requests.latest(user, 101).orElseThrow(); billing.waivePending(unknown.authorizationId());
            Thread.sleep(350);
            var result = cloud.transcribe(user, 101, temporary.resolve("input"), 1000L, quote);
            assertTrue(result.available()); assertEquals("云转写正文", result.segments().getFirst().text());
            assertEquals(result, cloud.transcribe(user, 101, temporary.resolve("input"), 1000L, quote));
            assertEquals(2, calls.get()); assertEquals(900, credits.account(user).orElseThrow().balanceMicro());
            assertEquals(0, credits.account(user).orElseThrow().reservedMicro());
        } finally { server.stop(0); }
    }

    private Resolved resolved(long userId) { return catalog.resolve(userId, Kind.TRANSCRIPTION, null); }
    private static String key() { return UUID.randomUUID().toString().replace("-", "").repeat(2); }
    private long user(long balance) {
        long id = ids.incrementAndGet();
        sql("INSERT INTO user_account(id,nickname,created_at,updated_at) VALUES (" + id + ",'测试',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO credit_account(user_id,balance_micro,reserved_micro,updated_at) VALUES (" + id + "," + balance + ",0,UTC_TIMESTAMP(3))");
        sql("INSERT INTO credit_batch(id,user_id,source_type,source_ref,total_micro,credited_at) VALUES (" + id + "," + id
                + ",'GRANT','test-" + id + "'," + balance + ",UTC_TIMESTAMP(3))");
        models.upsertPreference(id, "TRANSCRIPTION", 99L, null, clock.instant());
        return id;
    }
    private <T> T proxy(T target, Class<T> type) {
        var factory = new ProxyFactory(target); factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        return type.cast(factory.getProxy());
    }
    private void sql(String statement) {
        try (Connection c = source.getConnection(); Statement s = c.createStatement()) { s.execute(statement); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
    }
}
