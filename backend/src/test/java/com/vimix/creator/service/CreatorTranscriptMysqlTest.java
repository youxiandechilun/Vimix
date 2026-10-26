package com.vimix.creator.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.account.service.SessionService;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.analysis.mapper.AnalysisMapper;
import com.vimix.analysis.model.AnalysisModels.TranscriptSegment;
import com.vimix.analysis.model.AnalysisModels.TranscriptionCoverage;
import com.vimix.analysis.model.AnalysisModels.VideoAnalysisReport;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.asset.service.CapacityService;
import com.vimix.asset.service.StorageService;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.config.WebConfig;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.creator.controller.CreatorTranscriptController;
import com.vimix.creator.mapper.CreatorMapper;
import com.vimix.creator.mapper.ReferenceMapper;
import java.io.Reader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.catalina.startup.Tomcat;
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
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 真实HTTP与MySQL，只建立随机私库；不会读取日常数据或调用ASR/模型。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CreatorTranscriptMysqlTest {
    @TempDir Path serverRoot;
    private final String database = "vimix_transcript_test_" + UUID.randomUUID().toString().replace("-", "");
    private final AtomicLong sequence = new AtomicLong(1000);
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private UnpooledDataSource control;
    private JdbcTemplate jdbc;
    private AnalysisService analyses;
    private CreatorTranscriptService service;

    @BeforeAll void fixture() throws Exception {
        String url = System.getenv("VIMIX_SDK_BILLING_TEST_JDBC_URL");
        assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:") || url.startsWith("jdbc:mysql://localhost:"));
        String user = System.getenv().getOrDefault("VIMIX_SDK_BILLING_TEST_DB_USER", "root");
        String password = System.getenv().getOrDefault("VIMIX_SDK_BILLING_TEST_DB_PASSWORD", "123456");
        control = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url, user, password);
        try (Connection c = control.getConnection(); Statement statement = c.createStatement()) {
            statement.execute("CREATE DATABASE " + database + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        }
        int start = url.indexOf('/', "jdbc:mysql://".length()), query = url.indexOf('?', start);
        var source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url.substring(0, start + 1) + database
                + (query < 0 ? "" : url.substring(query)), user, password);
        jdbc = new JdbcTemplate(source);
        try (Connection c = source.getConnection()) {
            var runner = new ScriptRunner(c); runner.setLogWriter(null); runner.setStopOnError(true);
            Path root = Files.isDirectory(Path.of("database")) ? Path.of("database") : Path.of("..", "database");
            for (String script : List.of("schema/001_account_billing.sql", "schema/002_content_workbench.sql", "upgrade/024_audio_timeline_speech.sql", "upgrade/023_unified_creative_state.sql", "upgrade/025_analysis_deletion.sql")) {
                try (Reader reader = Files.newBufferedReader(root.resolve(script))) { runner.runScript(reader); }
            }
        }
        var config = new Configuration(new Environment("private-transcript-test", new SpringManagedTransactionFactory(), source));
        config.setMapUnderscoreToCamelCase(true); config.setArgNameBasedConstructorAutoMapping(true);
        for (Class<?> mapper : List.of(CreatorMapper.class, AnalysisMapper.class, ReferenceMapper.class)) config.addMapper(mapper);
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        var referenceRows = session.getMapper(ReferenceMapper.class);
        var creators = new CreatorService(session.getMapper(CreatorMapper.class), referenceRows, mock(SourceClient.class),
                mock(SourceConnectionService.class), mock(SourceMediaService.class), mock(CapacityService.class),
                mock(CreatorSyncService.class), new TransactionTemplate(new DataSourceTransactionManager(source)),
                Clock.systemUTC(), mock(StorageService.class));
        var analysisRows = session.getMapper(AnalysisMapper.class);
        analyses = new AnalysisService(analysisRows, referenceRows, mock(ReferenceService.class), json, Clock.systemUTC());
        service = new CreatorTranscriptService(creators, analysisRows, analyses);
    }

    @AfterAll void cleanup() throws Exception {
        if (control != null && database.matches("vimix_transcript_test_[a-f0-9]{32}")) {
            try (Connection c = control.getConnection(); Statement statement = c.createStatement()) {
                statement.execute("DROP DATABASE IF EXISTS " + database);
            }
        }
    }

    @Test void latestSavedVersionSuppliesRealWordsAndMissingLatestEvidenceNeverFallsBack() {
        long owner = user(), creator = creator(owner), first = reference(owner, creator, "发布标题 #话题");
        analysis(owner, first, 1, report(true, "ASR", "旧文案"));
        long latest = analysis(owner, first, 2, report(true, "ASR", "视频里实际说的话"));
        long noTranscript = reference(owner, creator, "另一个发布标题");
        analysis(owner, noTranscript, 1, report(true, "ASR", "旧版本曾有转写"));
        analysis(owner, noTranscript, 2, report(false, "ASR", "未取得实际转写证据"));
        analysis(owner, reference(owner, creator, "推断"), 1, report(true, "INFERRED", "模型推断"));
        analysis(owner, reference(owner, creator, "小写来源"), 1, report(true, "asr", "不是受控来源"));
        analysis(owner, reference(owner, creator, "空白"), 1, report(true, "ASR", " \n\t "));
        long invalid = analysis(owner, reference(owner, creator, "无效旧报告"), 1, report(true, "ASR", "原始内容"));
        jdbc.update("UPDATE video_analysis SET report_json='invalid-json' WHERE id=?", invalid);
        long failed = analysis(owner, reference(owner, creator, "已失效的报告"), 1, report(true, "ASR", "失效内容"));
        jdbc.update("UPDATE video_analysis SET status='FAILED' WHERE id=?", failed);
        long stringFlag = analysis(owner, reference(owner, creator, "字符串不是真实布尔覆盖证据"), 1,
                report(true, "ASR", "不接受字符串true作为成功标记"));
        jdbc.update("UPDATE video_analysis SET report_json=? WHERE id=?", json.writeValueAsString(
                report(true, "ASR", "不接受字符串true作为成功标记")).replace("\"available\":true", "\"available\":\"true\""), stringFlag);
        long other = creator(owner);
        analysis(owner, reference(owner, other, "其他博主"), 1, report(true, "ASR", "其他博主台词"));
        var result = service.list(owner, creator);
        assertEquals(1, result.size()); var value = result.getFirst();
        assertEquals(first, value.referenceVideoId()); assertEquals(latest, value.analysisId()); assertEquals(2, value.versionNo());
        assertEquals("发布标题 #话题", value.title()); assertEquals("视频里实际说的话", value.text()); assertFalse(value.truncated());
    }

    @Test void directoryIsBoundedAndLongTranscriptAdvertisesTruncation() {
        long owner = user(), creator = creator(owner), last = 0;
        for (int i = 0; i < 32; i++) last = analysis(owner, reference(owner, creator, "标题" + i), 1,
                report(true, "ASR", "文".repeat(12_001)));
        var result = service.list(owner, creator);
        assertEquals(30, result.size()); assertEquals(last, result.getFirst().analysisId());
        assertTrue(result.stream().allMatch(item -> item.text().length() == 12_000 && item.truncated()));
        assertTrue(result.getFirst().analysisId() > result.getLast().analysisId());
    }

    @Test void recentBatchesWithoutTranscriptionDoNotHideLaterActualWords() {
        long owner = user(), creator = creator(owner);
        long actual = analysis(owner, reference(owner, creator, "稍早的真实文案"), 1, report(true, "ASR", "后续批次的实际台词"));
        for (int i = 0; i < CreatorTranscriptService.BATCH_SIZE * 2; i++) {
            analysis(owner, reference(owner, creator, "只有发布标题" + i), 1, report(false, "ASR", "没有转写"));
        }
        var result = service.list(owner, creator);
        assertEquals(1, result.size()); assertEquals(actual, result.getFirst().analysisId());
        assertEquals("后续批次的实际台词", result.getFirst().text());
    }

    @Test void selectedAnalysisIdsKeepExactOldVersionAndRejectUnknownOrAnotherOwnersRows() {
        long owner = user(), creator = creator(owner), reference = reference(owner, creator, "标题");
        long old = analysis(owner, reference, 1, report(true, "ASR", "精确选择旧版本"));
        analysis(owner, reference, 2, report(true, "ASR", "新版本"));
        var row = analyses.selectedTranscripts(owner, List.of(old)).getFirst();
        assertEquals(old, row.analysisId()); assertEquals(1, row.versionNo());
        assertEquals("精确选择旧版本", analyses.parse(row.reportJson()).transcript().getFirst().text());
        long other = user(), otherCreator = creator(other);
        long foreign = analysis(other, reference(other, otherCreator, "别人的视频"), 1, report(true, "ASR", "私人内容"));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> analyses.selectedTranscripts(owner, List.of(old, foreign))).code());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> analyses.selectedTranscripts(owner, List.of(Long.MAX_VALUE))).code());
        assertTrue(analyses.selectedTranscripts(owner, List.of()).isEmpty());
    }

    @Test void httpRequiresAuthenticationAndCreatorOwnershipAndExposesTypedTranscriptOnly() throws Exception {
        long owner = user(), other = user(), creator = creator(owner);
        long video = reference(owner, creator, "仅用于识别视频的标题");
        long analysis = analysis(owner, video, 1, report(true, "ASR", "音频中的真实正文"));
        try (var server = server(owner, other)) {
            assertEquals(401, request(server, creator, null).statusCode());
            assertEquals(404, request(server, creator, "other").statusCode());
            assertEquals(404, request(server, Long.MAX_VALUE, "owner").statusCode());
            var response = request(server, creator, "owner"); assertEquals(200, response.statusCode(), response.body());
            JsonNode item = json.readTree(response.body()).path("data").get(0);
            assertEquals(video, item.path("referenceVideoId").asLong()); assertEquals(analysis, item.path("analysisId").asLong());
            assertEquals(1, item.path("versionNo").asInt()); assertEquals("音频中的真实正文", item.path("text").asString());
            assertFalse(item.path("truncated").asBoolean()); assertEquals(6, item.size());
        }
    }

    private long user() {
        long id = sequence.incrementAndGet();
        jdbc.update("INSERT INTO user_account(id,nickname,created_at,updated_at) VALUES (?, '私库文案测试',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))", id);
        return id;
    }
    private long creator(long userId) {
        long id = sequence.incrementAndGet();
        jdbc.update("INSERT INTO creator(id,user_id,platform,source_uid,nickname,home_url,sync_status,created_at)"
                + " VALUES (?,?,'DOUYIN',?,'私库博主','https://example.invalid/creator','DONE',UTC_TIMESTAMP(3))", id, userId, "uid-" + id);
        return id;
    }
    private long reference(long owner, long creator, String title) {
        long id = sequence.incrementAndGet();
        jdbc.update("INSERT INTO reference_video(id,user_id,creator_id,platform,source_video_id,title,description,share_url,"
                + "media_status,analysis_status,created_at) VALUES (?,?,?,'DOUYIN',?,?,?,'https://example.invalid/video',"
                + "'READY','DONE',UTC_TIMESTAMP(3))", id, owner, creator, "video-" + id, title, title);
        return id;
    }
    private long analysis(long owner, long reference, int version, VideoAnalysisReport report) {
        long id = sequence.incrementAndGet();
        jdbc.update("INSERT INTO video_analysis(id,user_id,reference_video_id,version_no,status,summary,report_json,edited_by_user,is_dev,created_at)"
                + " VALUES (?,?,?,?,'COMPLETE','摘要不等于文案',?,0,0,UTC_TIMESTAMP(3))", id, owner, reference, version, json.writeValueAsString(report));
        return id;
    }
    private static VideoAnalysisReport report(boolean available, String source, String text) {
        return new VideoAnalysisReport("视频覆盖说明", List.of(new TranscriptSegment(null, null, text, source)), null,
                null, "改写模板不是原文", null, null, null, new TranscriptionCoverage(available, "实际转写状态"));
    }
    private HttpResponse<String> request(Server server, long creator, String token) throws Exception {
        var request = HttpRequest.newBuilder(server.base().resolve("/api/v1/creators/" + creator + "/transcripts"))
                .timeout(Duration.ofSeconds(10));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }
    @EnableWebMvc @org.springframework.context.annotation.Configuration static class HttpConfiguration { }
    private Server server(long owner, long other) throws Exception {
        var sessions = mock(SessionService.class);
        when(sessions.authenticate("owner")).thenReturn(new CurrentUser(owner));
        when(sessions.authenticate("other")).thenReturn(new CurrentUser(other));
        var properties = mock(VimixProperties.class); when(properties.internalToken()).thenReturn("transcript-test-internal");
        var tomcat = new Tomcat(); tomcat.setBaseDir(serverRoot.toString()); tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var servletContext = tomcat.addContext("", serverRoot.toString()); servletContext.setParentClassLoader(getClass().getClassLoader());
        var context = new GenericWebApplicationContext(); new AnnotatedBeanDefinitionReader(context).register(HttpConfiguration.class);
        context.registerBean(CreatorTranscriptController.class, () -> new CreatorTranscriptController(service));
        context.registerBean(GlobalExceptionHandler.class);
        context.registerBean(WebConfig.class, () -> new WebConfig(new AuthInterceptor(sessions, mock(AdminAuthService.class), properties),
                new PrincipalArgumentResolver()));
        var servlet = Tomcat.addServlet(servletContext, "dispatcher", new DispatcherServlet(context));
        servlet.setLoadOnStartup(1); servletContext.addServletMappingDecoded("/", "dispatcher");
        try { tomcat.start(); } catch (Exception ex) { tomcat.destroy(); context.close(); throw ex; }
        return new Server(tomcat, context, URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort()));
    }
    private record Server(Tomcat tomcat, GenericWebApplicationContext context, URI base) implements AutoCloseable {
        @Override public void close() throws Exception { try { tomcat.stop(); } finally { tomcat.destroy(); context.close(); } }
    }
}
