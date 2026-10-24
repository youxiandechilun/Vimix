package com.vimix.credit.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.vimix.agent.service.AgentUnitService;
import com.vimix.agent.service.AgentUnitService.StartRequest;
import com.vimix.account.service.SessionService;
import com.vimix.admin.service.AdminAuthService;
import com.vimix.analysis.controller.AnalysisController;
import com.vimix.analysis.service.RuleService;
import com.vimix.analysis.service.AnalysisService;
import com.vimix.analysis.service.AnalysisSubmissionService;
import com.vimix.analysis.service.AnalysisTaskRunner;
import com.vimix.analysis.service.AnalysisTaskService;
import com.vimix.common.web.BusinessException;
import com.vimix.common.web.ErrorCode;
import com.vimix.common.auth.AuthInterceptor;
import com.vimix.common.auth.CurrentUser;
import com.vimix.common.auth.PrincipalArgumentResolver;
import com.vimix.common.config.VimixProperties;
import com.vimix.common.config.WebConfig;
import com.vimix.common.web.GlobalExceptionHandler;
import com.vimix.creator.mapper.ReferenceMapper;
import com.vimix.creator.service.CreatorService;
import com.vimix.creator.service.ReferenceService;
import com.vimix.modelcfg.model.ModelRows.ModelRow;
import com.vimix.modelcfg.model.ModelRows.Kind;
import com.vimix.modelcfg.service.ModelCatalogService.Resolved;
import com.vimix.workbench.model.WorkbenchRows.TaskRow;
import com.vimix.workbench.service.UserTaskService;
import com.vimix.workbench.controller.UserTaskController;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.catalina.startup.Tomcat;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/** 隔离 MySQL 验证异步接收、事务、并发幂等、恢复和分页归属，不调用真实模型或数据源。 */
@EnabledIfEnvironmentVariable(named = "VIMIX_SDK_BILLING_TEST_JDBC_URL", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AnalysisBackgroundMysqlTest extends SdkBillingMysqlFixture {
    private final Clock clock = Clock.systemUTC();
    private final AtomicLong userIds = new AtomicLong(1_000_000);
    @TempDir Path serverRoot;

    private long reference() {
        long id = userIds.incrementAndGet();
        sql("INSERT INTO user_account(id,nickname,created_at,updated_at) VALUES ("
                + id + ",'隔离测试用户',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
        sql("INSERT INTO credit_account(user_id,balance_micro,reserved_micro,updated_at) VALUES ("
                + id + ",100000000,0,UTC_TIMESTAMP(3))");
        sql("INSERT INTO credit_batch(id,user_id,source_type,source_ref,total_micro,reserved_micro,credited_at) VALUES ("
                + id + "," + id + ",'GRANT','analysis-test-" + id + "',100000000,0,UTC_TIMESTAMP(3))");
        sql("INSERT INTO reference_video(id,user_id,platform,source_video_id,title,share_url,media_status,analysis_status,is_dev,created_at)"
                + " VALUES (" + id + "," + id + ",'DOUYIN','test-" + id + "','隔离视频','https://example.test/',"
                + "'NOT_FETCHED','NONE',1,UTC_TIMESTAMP(3))");
        return id;
    }

    private Resolved model() {
        ModelRow m = new ModelRow(99, "sdk-test", "测试", "TEXT", "openai-completions", "test", null, null,
                "test-model", true, null, 100, 10, "text,image", null, false, null, true, false, true, null, null);
        return new Resolved(m, SdkBillingPolicyTest.price(), "EXPLICIT");
    }

    private AnalysisSubmissionService submissions() {
        return new AnalysisSubmissionService(analysisSubmissions, references, tasks, billing, clock, manager, taskCreation());
    }

    private TaskRow accept(long id, String suffix) {
        return submissions().accept(id, "analysis:" + id + ":" + suffix, "ANALYSIS", id, model(), 1).task();
    }

    private StartRequest request(TaskRow t) {
        return new StartRequest(t.userId(), t, null, "ANALYSIS", t.referenceVideoId(), null, null, model().model(),
                null, "隔离测试", "隔离测试", List.of(), List.of(), List.of(), 1);
    }

    private void mediaReady(ReferenceService refs, long id) {
        when(refs.fetchMedia(id, id)).thenAnswer(ignored -> {
            sql("UPDATE reference_video SET media_object_id = 42, media_status = 'FETCHED' WHERE id = " + id);
            return references.find(id, id).orElseThrow();
        });
    }

    private AnalysisTaskRunner runner(ReferenceService refs, AnalysisService analyses, AgentUnitService units, Executor executor) {
        return new AnalysisTaskRunner(refs, references, analyses, billing, units, tasks, clock, executor, manager);
    }

    @Test
    void submissionReturnsQueuedWithoutDoingAnyMediaOrHostWorkAndProgressIsDurable() {
        long id = reference();
        var refs = mock(ReferenceService.class);
        var units = mock(AgentUnitService.class);
        var queue = new CopyOnWriteArrayList<Runnable>();
        var runner = runner(refs, mock(AnalysisService.class), units, queue::add);
        when(refs.get(id, id)).thenReturn(references.find(id, id).orElseThrow());
        mediaReady(refs, id);
        when(catalog.resolve(id, Kind.TEXT, 99L)).thenReturn(model());
        var service = new AnalysisTaskService(refs, references, mock(CreatorService.class), mock(AnalysisService.class),
                catalog, submissions(), runner, tasks, clock);
        TaskRow task = assertTimeout(Duration.ofSeconds(3), () -> service.startAnalysis(id, id, 99L, 1L, "first"));
        assertEquals("QUEUED", task.status());
        assertEquals(3, tasks.steps(task.id()).size());
        assertEquals(1, queue.size());
        verify(refs, never()).fetchMedia(anyLong(), anyLong());
        verifyNoInteractions(units);
        assertEquals(1_000_000L, credits.account(id).orElseThrow().reservedMicro());
        when(catalog.resolve(id, Kind.TEXT, 99L)).thenThrow(new BusinessException(ErrorCode.MODEL_UNAVAILABLE));
        assertEquals(task.id(), service.startAnalysis(id, id, 99L, 1L, "first").id());
        assertEquals(1, queue.size());
        queue.getFirst().run();
        verify(refs).fetchMedia(id, id);
        verify(units).start(any());
        assertEquals("RUNNING", tasks.find(task.id()).orElseThrow().status());
        assertEquals(List.of("SUCCEEDED", "SUCCEEDED", "RUNNING"),
                tasks.steps(task.id()).stream().map(s -> s.status()).toList());
        assertEquals(2, tasks.find(task.id()).orElseThrow().progressDone());
    }

    @Test
    void concurrentDifferentKeysForOneVideoCreateOnlyOneTaskAndOneReservation() throws Exception {
        long id = reference();
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> { start.await(); return tryAccept(id, "one"); });
            var second = workers.submit(() -> { start.await(); return tryAccept(id, "two"); });
            start.countDown();
            assertNotEquals(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS));
        }
        assertEquals(1, userTasks.count(id, null, "ANALYSIS"));
        assertEquals(1_000_000L, credits.account(id).orElseThrow().reservedMicro());
        assertNotEquals(authorizations.findByKey(id, "analysis:" + id + ":one").isPresent(),
                authorizations.findByKey(id, "analysis:" + id + ":two").isPresent());
    }

    private boolean tryAccept(long id, String key) {
        try { accept(id, key); return true; }
        catch (BusinessException ex) { assertEquals(ErrorCode.CONFLICT, ex.code()); return false; }
    }

    @Test
    void taskCreationFailureRollsBackAuthorizationStepsAndReservation() {
        long id = reference();
        var failingReferences = mock(ReferenceMapper.class);
        doThrow(new IllegalStateException("isolated failure")).when(failingReferences).updateAnalysisStatus(id, "RUNNING");
        var service = new AnalysisSubmissionService(analysisSubmissions, failingReferences, tasks, billing, clock, manager,
                taskCreation());
        assertThrows(IllegalStateException.class,
                () -> service.accept(id, "analysis:" + id + ":rollback", "ANALYSIS", id, model(), 1));
        assertEquals(0, userTasks.count(id, null, "ANALYSIS"));
        assertEquals(0, credits.account(id).orElseThrow().reservedMicro());
        assertTrue(authorizations.findByKey(id, "analysis:" + id + ":rollback").isEmpty());
    }

    @Test
    void replayAndActiveSubmissionCannotSilentlyChangeTheBudgetOrModel() {
        long id = reference();
        var task = accept(id, "same");
        assertEquals(task.id(), accept(id, "same").id());
        assertThrows(BusinessException.class, () -> accept(id, "different-key"));
        var replay = assertThrows(BusinessException.class, () -> submissions().accept(id,
                "analysis:" + id + ":same", "ANALYSIS", id, model(), 2));
        assertEquals(ErrorCode.AUTHORIZATION_CHANGED, replay.code());
        var active = assertThrows(BusinessException.class, () -> submissions().accept(id,
                "analysis:" + id + ":different-budget", "ANALYSIS", id, model(), 2));
        assertEquals(ErrorCode.CONFLICT, active.code());
        assertEquals(1_000_000L, credits.account(id).orElseThrow().reservedMicro());
    }

    @Test
    void distillReplayBindsTheSeriesAndSamplesWithoutExtendingTheSchema() {
        long id = reference();
        sql("INSERT INTO creator(id,user_id,platform,source_uid,nickname,home_url,sync_status,is_dev,created_at) VALUES ("
                + id + "," + id + ",'DOUYIN','creator-" + id + "','隔离博主','https://example.test/','IDLE',1,UTC_TIMESTAMP(3))");
        var accepted = submissions().acceptDistill(id, id, "same-client-key", "系列甲", List.of(1L, 2L), model(), 1);
        assertTrue(accepted.created());
        assertTrue(accepted.task().idempotencyKey().length() <= 100);
        assertEquals(accepted.task().id(), submissions().acceptDistill(id, id, "same-client-key", "系列甲",
                List.of(2L, 1L), model(), 1).task().id());
        assertThrows(BusinessException.class, () -> submissions().acceptDistill(id, id, "same-client-key", "系列乙",
                List.of(1L, 2L), model(), 1));
        assertThrows(BusinessException.class, () -> submissions().acceptDistill(id, id, "same-client-key", "系列甲",
                List.of(1L, 3L), model(), 1));
        assertEquals(1, userTasks.count(id, null, "DISTILL"));
    }

    @Test
    void hostDispatchExceptionKeepsTheRegisteredUnitAndBudgetForTheOriginalCallback() {
        long id = reference();
        var task = accept(id, "uncertain-start");
        var refs = mock(ReferenceService.class);
        when(refs.get(id, id)).thenReturn(references.find(id, id).orElseThrow());
        mediaReady(refs, id);
        var units = mock(AgentUnitService.class);
        when(units.start(any())).thenAnswer(ignored -> {
            tasks.link(task.id(), null, "uncertain-unit", null, null, clock.instant());
            throw new BusinessException(ErrorCode.AGENT_UNAVAILABLE);
        });
        runner(refs, mock(AnalysisService.class), units, Runnable::run).dispatch(task, request(task));
        var current = tasks.find(task.id()).orElseThrow();
        assertEquals("UNKNOWN", current.status());
        assertEquals("UNIT_STALE", current.errorCode());
        assertEquals("RESERVED", billing.authorization(task.authorizationId()).status());
        assertEquals(1_000_000L, credits.account(id).orElseThrow().reservedMicro());
        assertThrows(BusinessException.class, () -> accept(id, "do-not-replay"));
        verify(units, times(1)).start(any());
    }

    @Test
    void failedMediaPreparationReleasesTextBudgetAndPreservesExistingAnalysis() {
        long id = reference();
        var task = accept(id, "media-failed");
        var refs = mock(ReferenceService.class);
        when(refs.get(id, id)).thenReturn(references.find(id, id).orElseThrow());
        when(refs.fetchMedia(id, id)).thenThrow(new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,
                "private diagnostic https://private.example/video?token=secret"));
        var analyses = mock(AnalysisService.class);
        when(analyses.latest(id, id)).thenReturn(new AnalysisService.AnalysisView(null, null));
        var units = mock(AgentUnitService.class);
        runner(refs, analyses, units, Runnable::run).dispatch(task, request(task));
        assertEquals("FAILED", tasks.find(task.id()).orElseThrow().status());
        assertEquals("RELEASED", billing.authorization(task.authorizationId()).status());
        assertEquals(0L, credits.account(id).orElseThrow().reservedMicro());
        assertEquals("DONE", references.find(id, id).orElseThrow().analysisStatus());
        var view = new UserTaskService(userTasks).list(id, "FAILED", "ANALYSIS", 1, 20).list().getFirst();
        assertEquals("数据源服务不可用", view.errorMessage());
        assertFalse(view.errorMessage().contains("private"));
        verifyNoInteractions(units);
    }

    @Test
    void taskListKeepsAnActionableSourceFailureCategoryWithoutThePrivateDiagnostic() {
        long id = reference();
        var task = accept(id, "source-timeout");
        var refs = mock(ReferenceService.class);
        when(refs.get(id, id)).thenReturn(references.find(id, id).orElseThrow());
        when(refs.fetchMedia(id, id)).thenThrow(new BusinessException(ErrorCode.SOURCE_UNAVAILABLE,
                "作品媒体获取失败：连接抖音数据源超时 https://private.example/?token=secret"));
        runner(refs, mock(AnalysisService.class), mock(AgentUnitService.class), Runnable::run).dispatch(task, request(task));
        var view = new UserTaskService(userTasks).list(id, "FAILED", "ANALYSIS", 1, 20).list().getFirst();
        assertEquals("获取抖音视频超时，请稍后重试", view.errorMessage());
        assertEquals("SOURCE_REQUEST_TIMEOUT", tasks.find(task.id()).orElseThrow().errorCode());
        assertEquals("RELEASED", billing.authorization(task.authorizationId()).status());
    }

    @Test
    void rejectedExecutorAndRestartEndUnstartedTasksButNeverReleaseRegisteredUnits() {
        long id = reference();
        var rejected = accept(id, "rejected");
        var refs = mock(ReferenceService.class);
        var analyses = mock(AnalysisService.class);
        var units = mock(AgentUnitService.class);
        runner(refs, analyses, units, ignored -> { throw new RejectedExecutionException(); })
                .dispatch(rejected, request(rejected));
        assertEquals("FAILED", tasks.find(rejected.id()).orElseThrow().status());
        assertEquals("RELEASED", billing.authorization(rejected.authorizationId()).status());
        var interrupted = accept(id, "restart");
        sql("UPDATE business_task SET created_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE id = " + interrupted.id());
        runner(refs, analyses, units, Runnable::run).recoverInterruptedPreparation();
        assertEquals("FAILED", tasks.find(interrupted.id()).orElseThrow().status());
        assertEquals("RELEASED", billing.authorization(interrupted.authorizationId()).status());
        var registered = accept(id, "registered");
        tasks.link(registered.id(), null, "already-registered", null, null, clock.instant());
        sql("UPDATE business_task SET created_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE id = " + registered.id());
        runner(refs, analyses, units, Runnable::run).recoverInterruptedPreparation();
        assertEquals("QUEUED", tasks.find(registered.id()).orElseThrow().status());
        assertEquals("RESERVED", billing.authorization(registered.authorizationId()).status());
        verifyNoInteractions(units);
    }

    @Test
    void listAndCountShareTenantFiltersStablePagesAndClampedSizes() {
        long owner = reference();
        long other = reference();
        var ownTask = accept(owner, "own");
        accept(other, "other");
        var service = new UserTaskService(userTasks);
        var result = service.list(owner, "QUEUED", "ANALYSIS", 1, 500);
        assertEquals(1, result.total());
        assertEquals(100, result.pageSize());
        assertEquals(ownTask.id(), result.list().getFirst().id());
        assertEquals("隔离视频", result.list().getFirst().title());
        assertEquals("已接收，等待执行", result.list().getFirst().progressText());
        assertTrue(service.list(owner, "QUEUED", "ANALYSIS", 2, 1).list().isEmpty());
        assertEquals(0, service.list(other + 10000, null, null, 1, 20).total());
        assertThrows(BusinessException.class, () -> service.list(owner, "invalid", null, 1, 20));
        assertThrows(BusinessException.class, () -> submissions().accept(other, "unauthorized", "ANALYSIS", owner, model(), 1));
    }

    @Test
    void realHttpSubmissionReturnsAcceptedTaskAndListNeverCrossesTheAuthenticatedUser() throws Exception {
        long owner = reference();
        long other = reference();
        var refs = mock(ReferenceService.class);
        when(refs.get(owner, owner)).thenReturn(references.find(owner, owner).orElseThrow());
        when(refs.get(other, owner)).thenThrow(BusinessException.notFound());
        when(catalog.resolve(owner, Kind.TEXT, 99L)).thenReturn(model());
        var queue = new CopyOnWriteArrayList<Runnable>();
        var analyses = mock(AnalysisService.class);
        var service = new AnalysisTaskService(refs, references, mock(CreatorService.class), analyses, catalog,
                submissions(), runner(refs, analyses, mock(AgentUnitService.class), queue::add), tasks, clock);
        var sessions = mock(SessionService.class);
        when(sessions.authenticate("fixture-owner")).thenReturn(new CurrentUser(owner));
        when(sessions.authenticate("fixture-other")).thenReturn(new CurrentUser(other));
        try (var server = http(service, sessions)) {
            var client = HttpClient.newHttpClient();
            URI postUrl = server.base().resolve("/api/v1/references/" + owner + "/analysis");
            var post = HttpRequest.newBuilder(postUrl).timeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer fixture-owner").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"modelId\":99,\"maxPoints\":1,\"idempotencyKey\":\"http\"}")).build();
            var response = assertTimeout(Duration.ofSeconds(3), () -> client.send(post, HttpResponse.BodyHandlers.ofString()));
            assertEquals(200, response.statusCode());
            var json = JsonMapper.builder().build();
            assertEquals("QUEUED", json.readTree(response.body()).get("data").get("status").asString());
            assertEquals(1, queue.size());
            URI listUrl = server.base().resolve("/api/v1/tasks?type=ANALYSIS&status=QUEUED&page=1&pageSize=20");
            var own = client.send(HttpRequest.newBuilder(listUrl).header("Authorization", "Bearer fixture-owner").build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, own.statusCode());
            var data = json.readTree(own.body()).get("data");
            assertEquals(1, data.get("total").asInt());
            assertEquals("隔离视频", data.get("list").get(0).get("title").asString());
            assertTrue(data.get("list").get(0).get("createdAt").asString().endsWith("Z"));
            var foreign = client.send(HttpRequest.newBuilder(listUrl).header("Authorization", "Bearer fixture-other").build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(0, json.readTree(foreign.body()).get("data").get("total").asInt());
            assertEquals(401, client.send(HttpRequest.newBuilder(listUrl).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            verify(refs, never()).fetchMedia(anyLong(), anyLong());
        }
    }

    @EnableWebMvc
    @org.springframework.context.annotation.Configuration
    static class HttpConfiguration { }

    private HttpServer http(AnalysisTaskService service, SessionService sessions) throws Exception {
        var tomcat = new Tomcat();
        tomcat.setBaseDir(serverRoot.toString());
        tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var servletContext = tomcat.addContext("", serverRoot.toString());
        servletContext.setParentClassLoader(getClass().getClassLoader());
        var context = new GenericWebApplicationContext();
        new AnnotatedBeanDefinitionReader(context).register(HttpConfiguration.class);
        context.registerBean(AnalysisController.class,
                () -> new AnalysisController(mock(AnalysisService.class), service, mock(RuleService.class)));
        context.registerBean(UserTaskController.class, () -> new UserTaskController(new UserTaskService(userTasks)));
        context.registerBean(GlobalExceptionHandler.class);
        context.registerBean(WebConfig.class, () -> new WebConfig(new AuthInterceptor(sessions,
                mock(AdminAuthService.class), mock(VimixProperties.class)), new PrincipalArgumentResolver()));
        var servlet = Tomcat.addServlet(servletContext, "dispatcher", new DispatcherServlet(context));
        servlet.setLoadOnStartup(1);
        servletContext.addServletMappingDecoded("/", "dispatcher");
        try { tomcat.start(); }
        catch (Exception ex) { tomcat.destroy(); context.close(); throw ex; }
        return new HttpServer(tomcat, context, URI.create("http://127.0.0.1:" + tomcat.getConnector().getLocalPort()));
    }

    private record HttpServer(Tomcat tomcat, GenericWebApplicationContext context, URI base) implements AutoCloseable {
        @Override public void close() throws Exception {
            try { tomcat.stop(); }
            finally { tomcat.destroy(); context.close(); }
        }
    }
}
